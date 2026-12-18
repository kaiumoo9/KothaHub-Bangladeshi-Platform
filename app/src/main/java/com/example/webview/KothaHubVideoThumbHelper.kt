package com.example.webview

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Build
import android.util.LruCache
import android.webkit.CookieManager
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore

/**
 * Extracts and caches lightweight first-frame JPEG thumbnails for KothaHub Reels and feed videos
 * on-device with low-RAM tuning so 2 GB RAM devices stay smooth and cool.
 */
class KothaHubVideoThumbHelper(
    context: Context,
    private val userAgent: String
) {

    private val isLowRamDevice: Boolean = runCatching {
        val am = context.applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        if (am == null) {
            true
        } else {
            val memInfo = ActivityManager.MemoryInfo()
            am.getMemoryInfo(memInfo)
            am.isLowRamDevice || memInfo.totalMem <= LOW_RAM_THRESHOLD_BYTES
        }
    }.getOrDefault(true)

    private val targetMaxWidth = if (isLowRamDevice) 320 else 360
    private val targetMaxHeight = if (isLowRamDevice) 480 else 540
    private val jpegQuality = if (isLowRamDevice) 72 else 76
    private val maxDiskThumbs = if (isLowRamDevice) 36 else 52
    private val memoryCacheBytes = if (isLowRamDevice) 2 * 1024 * 1024 else 3 * 1024 * 1024

    private val thumbDir = File(context.applicationContext.cacheDir, "vthumbs").apply { mkdirs() }
    private val memoryCache = object : LruCache<String, ByteArray>(memoryCacheBytes) {
        override fun sizeOf(key: String, value: ByteArray): Int = value.size
    }
    private val extractionSemaphore = Semaphore(if (isLowRamDevice) 1 else 2)
    private val inFlightLocks = ConcurrentHashMap<String, Any>()

    fun trimMemory() {
        runCatching { memoryCache.evictAll() }
    }

    fun interceptThumbnailRequest(videoUrl: String?): WebResourceResponse {
        val safeVideoUrl = sanitizeMediaUrl(videoUrl) ?: return notFoundResponse()
        val cacheKey = sha256Hex(safeVideoUrl)

        memoryCache.get(cacheKey)?.let { cachedBytes ->
            return jpegResponse(cachedBytes)
        }

        val diskFile = File(thumbDir, "$cacheKey.jpg")
        if (diskFile.isFile && diskFile.length() > 0L) {
            val diskBytes = runCatching { diskFile.readBytes() }.getOrNull()
            if (diskBytes != null && diskBytes.isNotEmpty()) {
                memoryCache.put(cacheKey, diskBytes)
                return jpegResponse(diskBytes)
            }
        }

        val lock = inFlightLocks.computeIfAbsent(cacheKey) { Any() }
        val extractedBytes = synchronized(lock) {
            memoryCache.get(cacheKey)?.let { return@synchronized it }
            if (diskFile.isFile && diskFile.length() > 0L) {
                val diskBytes = runCatching { diskFile.readBytes() }.getOrNull()
                if (diskBytes != null && diskBytes.isNotEmpty()) {
                    memoryCache.put(cacheKey, diskBytes)
                    return@synchronized diskBytes
                }
            }

            extractAndCache(safeVideoUrl, cacheKey, diskFile)
        }
        inFlightLocks.remove(cacheKey, lock)

        return if (extractedBytes != null && extractedBytes.isNotEmpty()) {
            jpegResponse(extractedBytes)
        } else {
            notFoundResponse()
        }
    }

    private fun extractAndCache(
        videoUrl: String,
        cacheKey: String,
        diskFile: File
    ): ByteArray? {
        extractionSemaphore.acquire()
        val retriever = MediaMetadataRetriever()
        return try {
            val headers = HashMap<String, String>(4).apply {
                put("User-Agent", userAgent)
                put("Referer", KothaHubWebConfig.ENTRY_ENDPOINT)
                val cookie = runCatching {
                    CookieManager.getInstance().getCookie(videoUrl)
                        ?: CookieManager.getInstance().getCookie(KothaHubWebConfig.ENTRY_ENDPOINT)
                }.getOrNull()
                if (!cookie.isNullOrBlank()) {
                    put("Cookie", cookie)
                }
            }

            retriever.setDataSource(videoUrl, headers)

            val rawFrame = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                retriever.getScaledFrameAtTime(
                    FRAME_TIME_US,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    targetMaxWidth,
                    targetMaxHeight
                ) ?: retriever.getScaledFrameAtTime(
                    0L,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    targetMaxWidth,
                    targetMaxHeight
                ) ?: retriever.frameAtTime
            } else {
                retriever.getFrameAtTime(FRAME_TIME_US, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: retriever.frameAtTime
            } ?: return null

            val scaled = scaleDownIfNeeded(rawFrame)
            val baos = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, jpegQuality, baos)
            if (scaled !== rawFrame) {
                scaled.recycle()
            }
            rawFrame.recycle()

            val bytes = baos.toByteArray()
            if (bytes.isEmpty()) return null

            memoryCache.put(cacheKey, bytes)
            runCatching {
                val tmp = File(thumbDir, "$cacheKey.tmp")
                tmp.writeBytes(bytes)
                tmp.renameTo(diskFile)
                pruneDiskCacheIfNeeded()
            }
            bytes
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { retriever.release() }
            extractionSemaphore.release()
        }
    }

    private fun scaleDownIfNeeded(bitmap: Bitmap): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= targetMaxWidth && h <= targetMaxHeight) return bitmap
        val ratio = minOf(
            targetMaxWidth.toFloat() / w.coerceAtLeast(1),
            targetMaxHeight.toFloat() / h.coerceAtLeast(1)
        )
        val outW = (w * ratio).toInt().coerceAtLeast(1)
        val outH = (h * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, outW, outH, true)
    }

    private fun pruneDiskCacheIfNeeded() {
        val files = thumbDir.listFiles()?.filter { it.isFile && it.name.endsWith(".jpg") } ?: return
        if (files.size <= maxDiskThumbs) return
        files.sortedBy { it.lastModified() }
            .take(files.size - maxDiskThumbs)
            .forEach { runCatching { it.delete() } }
    }

    private fun sanitizeMediaUrl(rawUrl: String?): String? {
        if (rawUrl.isNullOrBlank()) return null
        val trimmed = rawUrl.trim()
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "https" && scheme != "http") return null
        val host = uri.host?.lowercase() ?: return null
        if (host == "localhost" || host == "127.0.0.1" || host == "::1") return null
        val resolvedAddr = runCatching { InetAddress.getByName(host) }.getOrNull()
        if (resolvedAddr != null && (resolvedAddr.isLoopbackAddress || resolvedAddr.isSiteLocalAddress || resolvedAddr.isLinkLocalAddress)) {
            return null
        }
        return if (KothaHubWebConfig.isInternalUrl(trimmed) && scheme == "http") {
            trimmed.replaceFirst("http://", "https://", ignoreCase = true)
        } else {
            trimmed
        }
    }

    private fun jpegResponse(bytes: ByteArray): WebResourceResponse {
        val headers = mapOf(
            "Cache-Control" to "public, max-age=86400",
            "Access-Control-Allow-Origin" to "*"
        )
        return WebResourceResponse(
            "image/jpeg",
            "UTF-8",
            200,
            "OK",
            headers,
            ByteArrayInputStream(bytes)
        )
    }

    private fun notFoundResponse(): WebResourceResponse {
        return WebResourceResponse(
            "text/plain",
            "UTF-8",
            404,
            "Not Found",
            emptyMap(),
            ByteArrayInputStream(ByteArray(0))
        )
    }

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }
    }

    companion object {
        const val VIRTUAL_THUMB_PATH = "/__kh_vthumb"
        private const val FRAME_TIME_US = 150_000L
        private const val LOW_RAM_THRESHOLD_BYTES = 2_600_000_000L
    }
}
