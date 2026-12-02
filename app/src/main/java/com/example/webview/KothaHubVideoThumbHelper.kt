package com.example.webview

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
 * Extracts and caches crisp first-frame JPEG thumbnails for KothaHub Reels and feed videos
 * on-device (in-memory LRU + disk cache) so video cards render instantaneously without staying
 * black in Android WebView.
 */
class KothaHubVideoThumbHelper(
    context: Context,
    private val userAgent: String
) {

    private val thumbDir = File(context.applicationContext.cacheDir, "vthumbs").apply { mkdirs() }
    private val memoryCache = object : LruCache<String, ByteArray>(6 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ByteArray): Int = value.size
    }
    private val extractionSemaphore = Semaphore(4)
    private val inFlightLocks = ConcurrentHashMap<String, Any>()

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
                    TARGET_MAX_WIDTH,
                    TARGET_MAX_HEIGHT
                ) ?: retriever.getScaledFrameAtTime(
                    0L,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    TARGET_MAX_WIDTH,
                    TARGET_MAX_HEIGHT
                ) ?: retriever.frameAtTime
            } else {
                retriever.getFrameAtTime(FRAME_TIME_US, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: retriever.frameAtTime
            } ?: return null

            val scaled = scaleDownIfNeeded(rawFrame)
            val baos = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, baos)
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
        if (w <= TARGET_MAX_WIDTH && h <= TARGET_MAX_HEIGHT) return bitmap
        val ratio = minOf(
            TARGET_MAX_WIDTH.toFloat() / w.coerceAtLeast(1),
            TARGET_MAX_HEIGHT.toFloat() / h.coerceAtLeast(1)
        )
        val outW = (w * ratio).toInt().coerceAtLeast(1)
        val outH = (h * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, outW, outH, true)
    }

    private fun pruneDiskCacheIfNeeded() {
        val files = thumbDir.listFiles()?.filter { it.isFile && it.name.endsWith(".jpg") } ?: return
        if (files.size <= MAX_DISK_THUMBS) return
        files.sortedBy { it.lastModified() }
            .take(files.size - MAX_DISK_THUMBS)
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
        private const val TARGET_MAX_WIDTH = 420
        private const val TARGET_MAX_HEIGHT = 720
        private const val JPEG_QUALITY = 82
        private const val MAX_DISK_THUMBS = 80
    }
}
