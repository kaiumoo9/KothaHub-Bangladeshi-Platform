package com.example.notifications

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.webkit.CookieManager
import android.webkit.WebSettings
import com.example.R
import com.example.network.NetworkMonitor
import com.example.webview.KothaHubWebConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Background JobScheduler service that periodically checks KothaHub using the active
 * WebView session cookies so heads-up notifications with sound and lock-screen visibility
 * still arrive when the app is closed or the screen is locked.
 */
@SuppressLint("SpecifyJobSchedulerIdRange")
class KothaHubNotificationSyncJobService : JobService() {

    private val jobScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onStartJob(params: JobParameters?): Boolean {
        if (params == null) return false

        val notificationManager = KothaHubNotificationManager(applicationContext)
        if (!notificationManager.hasNotificationPermission()) {
            jobFinished(params, false)
            return false
        }

        jobScope.launch {
            var needsReschedule = false
            try {
                needsReschedule = performSync(notificationManager)
            } finally {
                jobFinished(params, needsReschedule)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        return true
    }

    override fun onDestroy() {
        super.onDestroy()
        jobScope.cancel()
    }

    private fun performSync(notificationManager: KothaHubNotificationManager): Boolean {
        val monitor = NetworkMonitor(applicationContext)
        val online = monitor.isCurrentlyOnline()
        monitor.dispose()
        if (!online) {
            scheduleOnNextNetworkAvailable(applicationContext)
            return false
        }

        val cookies = runCatching {
            CookieManager.getInstance().getCookie(KothaHubWebConfig.ENTRY_ENDPOINT)
        }.getOrNull()
        if (cookies.isNullOrBlank()) return false

        val stateStore = KothaHubNotificationStateStore(applicationContext)
        val notifTargets = buildList {
            stateStore.getDiscoveredApiEndpoint()?.let { add(it) }
            stateStore.getNotificationsPageUrl()?.let { add(it) }
            add(KothaHubWebConfig.ENTRY_ENDPOINT)
        }.distinct()

        var anyNetworkResponse = false
        for (targetUrl in notifTargets) {
            val body = fetchWithSessionCookies(targetUrl, cookies) ?: continue
            anyNetworkResponse = true
            val trimmed = body.trim()
            if (trimmed.isEmpty()) continue

            val handled = if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
                handleJsonResponse(trimmed, targetUrl, stateStore, notificationManager)
            } else {
                handleHtmlResponse(trimmed, targetUrl, stateStore, notificationManager)
            }
            if (handled) break
        }

        val friendEndpoint = stateStore.getDiscoveredFriendApiEndpoint()
        if (!friendEndpoint.isNullOrBlank() && !notifTargets.contains(friendEndpoint)) {
            val friendBody = fetchWithSessionCookies(friendEndpoint, cookies)?.trim().orEmpty()
            if (friendBody.isNotEmpty()) {
                anyNetworkResponse = true
                if (friendBody.startsWith("{") || friendBody.startsWith("[")) {
                    handleJsonResponse(
                        jsonText = friendBody,
                        sourceUrl = friendEndpoint,
                        stateStore = stateStore,
                        notificationManager = notificationManager,
                        isFriendSource = true
                    )
                } else {
                    handleHtmlResponse(friendBody, friendEndpoint, stateStore, notificationManager)
                }
            }
        }

        // If device claimed online but socket/DNS wasn't ready yet during reconnect handoff, retry briefly
        return !anyNetworkResponse
    }

    private fun fetchWithSessionCookies(targetUrl: String, cookies: String): String? {
        if (!KothaHubWebConfig.isInternalUrl(targetUrl)) return null
        var connection: HttpURLConnection? = null
        return runCatching {
            val safeUrl = KothaHubWebConfig.sanitizeToSafeLoadUrl(targetUrl)
            val userAgent = runCatching {
                WebSettings.getDefaultUserAgent(applicationContext)
                    .replace(Regex(";\\s*wv\\b", RegexOption.IGNORE_CASE), "")
            }.getOrDefault("Mozilla/5.0 (Linux; Android) AppleWebKit/537.36 Chrome/128.0.0.0 Mobile Safari/537.36")

            connection = (URL(safeUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8_000
                readTimeout = 8_000
                instanceFollowRedirects = true
                setRequestProperty("Cookie", cookies)
                setRequestProperty("User-Agent", userAgent)
                setRequestProperty("Accept", "application/json, text/html, */*")
                setRequestProperty("X-Requested-With", "XMLHttpRequest")
            }

            val status = connection!!.responseCode
            if (status !in 200..299) return null

            connection!!.inputStream.bufferedReader().use { reader ->
                val buffer = CharArray(4096)
                val sb = StringBuilder()
                var read: Int
                while (reader.read(buffer).also { read = it } != -1 && sb.length < MAX_RESPONSE_CHARS) {
                    sb.append(buffer, 0, read)
                }
                sb.toString()
            }
        }.getOrNull().also {
            connection?.disconnect()
        }
    }

    private fun handleJsonResponse(
        jsonText: String,
        sourceUrl: String,
        stateStore: KothaHubNotificationStateStore,
        notificationManager: KothaHubNotificationManager,
        isFriendSource: Boolean = false
    ): Boolean {
        val rootObj = runCatching {
            if (jsonText.startsWith("[")) {
                JSONObject().put("items", JSONArray(jsonText))
            } else {
                JSONObject(jsonText)
            }
        }.getOrNull() ?: return false

        val itemsArray = extractNotificationArray(rootObj)
        val explicitUnreadCount = extractUnreadCount(rootObj)
        val previousBaseline = if (isFriendSource) {
            stateStore.getLastFriendRequestCount()
        } else {
            stateStore.getLastUnreadCount()
        }
        val isInitialBaseline = previousBaseline < 0

        if (itemsArray != null && itemsArray.length() > 0) {
            val newKeys = mutableListOf<String>()
            var unreadInList = 0
            var shownCount = 0

            for (i in 0 until itemsArray.length()) {
                val item = itemsArray.optJSONObject(i) ?: continue
                val alreadyRead = item.optBoolean("is_read", false) ||
                    item.optBoolean("read", false) ||
                    item.optBoolean("seen", false) ||
                    item.optInt("is_read", 0) == 1 ||
                    item.optInt("seen", 0) == 1
                if (alreadyRead) continue

                unreadInList++
                val body = firstNonBlank(
                    item.optString("message"),
                    item.optString("body"),
                    item.optString("text"),
                    item.optString("description"),
                    item.optString("content"),
                    item.optString("title"),
                    item.optString("sender_name"),
                    item.optString("user_name"),
                    item.optString("name")
                )
                if (body.isBlank()) continue

                val title = firstNonBlank(
                    item.optString("title"),
                    item.optString("sender_name"),
                    item.optString("actor_name"),
                    item.optString("user_name"),
                    item.optString("name")
                )
                val hint = firstNonBlank(
                    item.optString("type"),
                    item.optString("category"),
                    item.optString("event")
                ).ifBlank { if (isFriendSource) "friend request" else "" }
                val itemId = firstNonBlank(
                    item.optString("id"),
                    item.optString("notification_id"),
                    item.optString("request_id")
                )
                val key = itemId.ifBlank { "${title.trim()}|${body.trim()}" }
                newKeys.add(key)

                if (!isInitialBaseline && !stateStore.hasSeenNotificationKey(key) && shownCount < MAX_ALERTS_PER_SYNC) {
                    val itemUrl = firstNonBlank(
                        item.optString("url"),
                        item.optString("link"),
                        item.optString("target_url"),
                        sourceUrl
                    )
                    notificationManager.showHeadsUpNotification(
                        rawTitle = title,
                        rawBody = body,
                        categoryHint = hint,
                        targetUrl = itemUrl
                    )
                    shownCount++
                }
            }

            stateStore.markNotificationKeysSeen(newKeys)
            val resolvedCount = explicitUnreadCount ?: unreadInList
            if (isFriendSource) {
                stateStore.setLastFriendRequestCount(resolvedCount)
            } else {
                stateStore.setLastUnreadCount(resolvedCount)
            }
            return true
        }

        if (explicitUnreadCount != null) {
            if (previousBaseline >= 0 && explicitUnreadCount > previousBaseline) {
                val delta = (explicitUnreadCount - previousBaseline).coerceAtLeast(1)
                if (isFriendSource) {
                    notificationManager.showHeadsUpNotification(
                        rawTitle = applicationContext.getString(R.string.notif_title_friend_request),
                        rawBody = applicationContext.getString(R.string.notif_new_friend_request_body, delta),
                        categoryHint = "friend request",
                        targetUrl = sourceUrl
                    )
                } else {
                    notificationManager.showHeadsUpNotification(
                        rawTitle = applicationContext.getString(R.string.notif_title_general),
                        rawBody = applicationContext.getString(R.string.notif_new_activity_body, delta),
                        categoryHint = "social",
                        targetUrl = stateStore.getNotificationsPageUrl() ?: KothaHubWebConfig.ENTRY_ENDPOINT
                    )
                }
            }
            if (isFriendSource) {
                stateStore.setLastFriendRequestCount(explicitUnreadCount)
            } else {
                stateStore.setLastUnreadCount(explicitUnreadCount)
            }
            return true
        }

        return false
    }

    private fun handleHtmlResponse(
        html: String,
        sourceUrl: String,
        stateStore: KothaHubNotificationStateStore,
        notificationManager: KothaHubNotificationManager
    ): Boolean {
        var handled = false
        val detectedCount = extractHtmlUnreadCount(html)
        if (detectedCount != null) {
            val previous = stateStore.getLastUnreadCount()
            if (previous >= 0 && detectedCount > previous) {
                val delta = (detectedCount - previous).coerceAtLeast(1)
                notificationManager.showHeadsUpNotification(
                    rawTitle = applicationContext.getString(R.string.notif_title_general),
                    rawBody = applicationContext.getString(R.string.notif_new_activity_body, delta),
                    categoryHint = "social",
                    targetUrl = stateStore.getNotificationsPageUrl() ?: sourceUrl
                )
            }
            stateStore.setLastUnreadCount(detectedCount)
            handled = true
        }

        val detectedFriendCount = extractHtmlFriendRequestCount(html)
        if (detectedFriendCount != null) {
            val prevFriend = stateStore.getLastFriendRequestCount()
            if (prevFriend >= 0 && detectedFriendCount > prevFriend) {
                val delta = (detectedFriendCount - prevFriend).coerceAtLeast(1)
                notificationManager.showHeadsUpNotification(
                    rawTitle = applicationContext.getString(R.string.notif_title_friend_request),
                    rawBody = applicationContext.getString(R.string.notif_new_friend_request_body, delta),
                    categoryHint = "friend request",
                    targetUrl = stateStore.getDiscoveredFriendApiEndpoint() ?: sourceUrl
                )
            }
            stateStore.setLastFriendRequestCount(detectedFriendCount)
            handled = true
        }

        return handled
    }

    private fun extractNotificationArray(root: JSONObject): JSONArray? {
        val keys = listOf(
            "notifications",
            "alerts",
            "friend_requests",
            "requests",
            "items",
            "data"
        )
        for (key in keys) {
            val arr = root.optJSONArray(key)
            if (arr != null) return arr
        }
        val dataObj = root.optJSONObject("data")
        if (dataObj != null) {
            for (key in keys) {
                val arr = dataObj.optJSONArray(key)
                if (arr != null) return arr
            }
        }
        return null
    }

    private fun extractUnreadCount(root: JSONObject): Int? {
        val keys = listOf(
            "unread_count",
            "unread",
            "notification_count",
            "notif_count",
            "count",
            "total_unread"
        )
        for (key in keys) {
            if (root.has(key) && !root.isNull(key)) {
                val value = root.optInt(key, -1)
                if (value >= 0) return value
            }
        }
        val dataObj = root.optJSONObject("data")
        if (dataObj != null) {
            for (key in keys) {
                if (dataObj.has(key) && !dataObj.isNull(key)) {
                    val value = dataObj.optInt(key, -1)
                    if (value >= 0) return value
                }
            }
        }
        return null
    }

    private fun extractHtmlUnreadCount(html: String): Int? {
        TITLE_COUNT_REGEX.find(html)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }
        INLINE_UNREAD_JSON_REGEX.find(html)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }
        ATTR_NOTIF_COUNT_REGEX.find(html)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }
        BADGE_COUNT_REGEX.find(html)?.groupValues?.getOrNull(2)?.toIntOrNull()?.let { return it }
        return null
    }

    private fun extractHtmlFriendRequestCount(html: String): Int? {
        INLINE_FRIEND_JSON_REGEX.find(html)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }
        ATTR_FRIEND_COUNT_REGEX.find(html)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }
        FRIEND_BADGE_COUNT_REGEX.find(html)?.groupValues?.getOrNull(2)?.toIntOrNull()?.let { return it }
        return null
    }

    private fun firstNonBlank(vararg values: String?): String {
        return values.firstOrNull { !it.isNullOrBlank() && it != "null" }?.trim().orEmpty()
    }

    companion object {
        private const val PERIODIC_JOB_ID = 4101
        private const val IMMEDIATE_JOB_ID = 4102
        private const val RECONNECT_JOB_ID = 4103
        private const val RECONNECT_PENDING_INTENT_CODE = 4104
        private const val PERIODIC_INTERVAL_MS = 15 * 60 * 1000L
        private const val MAX_RESPONSE_CHARS = 256 * 1024
        private const val MAX_ALERTS_PER_SYNC = 5

        private val TITLE_COUNT_REGEX = Regex(
            "<title[^>]*>\\s*\\((\\d+)\\)",
            RegexOption.IGNORE_CASE
        )
        private val INLINE_UNREAD_JSON_REGEX = Regex(
            "\"(?:unread_count|unread_notifications|notif_count|notification_count|notifications_count)\"\\s*:\\s*(\\d{1,3})",
            RegexOption.IGNORE_CASE
        )
        private val ATTR_NOTIF_COUNT_REGEX = Regex(
            "(?:notif|alert)[^>]*(?:data-count|data-unread|data-badge)\\s*=\\s*[\"'](\\d{1,3})[\"']",
            RegexOption.IGNORE_CASE
        )
        private val BADGE_COUNT_REGEX = Regex(
            "(notif|alert)[^>]{0,160}>\\s*(?:<[^>]+>\\s*)*(\\d{1,3})\\s*<",
            RegexOption.IGNORE_CASE
        )
        private val INLINE_FRIEND_JSON_REGEX = Regex(
            "\"(?:friend_requests_count|friend_request_count|pending_requests|requests_count)\"\\s*:\\s*(\\d{1,3})",
            RegexOption.IGNORE_CASE
        )
        private val ATTR_FRIEND_COUNT_REGEX = Regex(
            "(?:friend|request)[^>]*(?:data-count|data-unread|data-badge)\\s*=\\s*[\"'](\\d{1,3})[\"']",
            RegexOption.IGNORE_CASE
        )
        private val FRIEND_BADGE_COUNT_REGEX = Regex(
            "(friend|request)[^>]{0,160}>\\s*(?:<[^>]+>\\s*)*(\\d{1,3})\\s*<",
            RegexOption.IGNORE_CASE
        )

        fun schedulePeriodicSync(context: Context) {
            val appContext = context.applicationContext
            val scheduler = appContext.getSystemService(JobScheduler::class.java) ?: return
            val alreadyScheduled = scheduler.allPendingJobs.any { it.id == PERIODIC_JOB_ID }
            if (alreadyScheduled) return

            val component = ComponentName(appContext, KothaHubNotificationSyncJobService::class.java)
            val jobInfo = JobInfo.Builder(PERIODIC_JOB_ID, component)
                .setPeriodic(PERIODIC_INTERVAL_MS)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
                .build()
            runCatching { scheduler.schedule(jobInfo) }
        }

        fun scheduleImmediateCheck(context: Context, minimumLatencyMs: Long = 5_000L) {
            val appContext = context.applicationContext
            val scheduler = appContext.getSystemService(JobScheduler::class.java) ?: return
            val component = ComponentName(appContext, KothaHubNotificationSyncJobService::class.java)
            val latency = minimumLatencyMs.coerceAtLeast(0L)
            val builder = JobInfo.Builder(IMMEDIATE_JOB_ID, component)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setOverrideDeadline(latency + 30_000L)
            if (latency > 0L) {
                builder.setMinimumLatency(latency)
            }
            runCatching { scheduler.schedule(builder.build()) }
        }

        fun scheduleOnNextNetworkAvailable(context: Context) {
            val appContext = context.applicationContext
            val scheduler = appContext.getSystemService(JobScheduler::class.java) ?: return
            val component = ComponentName(appContext, KothaHubNotificationSyncJobService::class.java)
            // No overrideDeadline: waits strictly until internet connectivity returns, even while closed
            val jobInfo = JobInfo.Builder(RECONNECT_JOB_ID, component)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
                .build()
            runCatching { scheduler.schedule(jobInfo) }
        }

        fun registerNetworkReconnectTrigger(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
                scheduleOnNextNetworkAvailable(context)
                return
            }
            val appContext = context.applicationContext
            val connectivityManager =
                appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                    ?: return
            val intent = Intent(appContext, KothaHubSystemReceiver::class.java).apply {
                action = KothaHubSystemReceiver.ACTION_NETWORK_CONNECTED
            }
            val pendingIntent = PendingIntent.getBroadcast(
                appContext,
                RECONNECT_PENDING_INTENT_CODE,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            runCatching {
                connectivityManager.registerNetworkCallback(request, pendingIntent)
            }
        }
    }
}
