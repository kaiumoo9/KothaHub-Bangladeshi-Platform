package com.example.notifications

import android.content.Context
import com.example.webview.KothaHubWebConfig

/**
 * Persists discovered live KothaHub notification endpoints and seen notification baselines
 * so background sync only alerts on genuinely new events and never duplicates alerts.
 */
class KothaHubNotificationStateStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE
    )

    fun saveDiscoveredApiEndpoint(url: String?) {
        if (!KothaHubWebConfig.isInternalUrl(url)) return
        val sanitized = KothaHubWebConfig.sanitizeToSafeLoadUrl(url)
        prefs.edit().putString(KEY_API_ENDPOINT, sanitized).apply()
    }

    fun getDiscoveredApiEndpoint(): String? {
        return prefs.getString(KEY_API_ENDPOINT, null)?.takeIf {
            KothaHubWebConfig.isInternalUrl(it)
        }
    }

    fun saveNotificationsPageUrl(url: String?) {
        if (!KothaHubWebConfig.isInternalUrl(url)) return
        prefs.edit().putString(KEY_NOTIF_PAGE_URL, KothaHubWebConfig.sanitizeToSafeLoadUrl(url)).apply()
    }

    fun getNotificationsPageUrl(): String? {
        return prefs.getString(KEY_NOTIF_PAGE_URL, null)?.takeIf {
            KothaHubWebConfig.isInternalUrl(it)
        }
    }

    fun getLastUnreadCount(): Int {
        return prefs.getInt(KEY_LAST_UNREAD_COUNT, -1)
    }

    fun setLastUnreadCount(count: Int) {
        prefs.edit().putInt(KEY_LAST_UNREAD_COUNT, count.coerceAtLeast(0)).apply()
    }

    fun getLastFriendRequestCount(): Int {
        return prefs.getInt(KEY_LAST_FRIEND_COUNT, -1)
    }

    fun setLastFriendRequestCount(count: Int) {
        prefs.edit().putInt(KEY_LAST_FRIEND_COUNT, count.coerceAtLeast(0)).apply()
    }

    fun saveDiscoveredFriendApiEndpoint(url: String?) {
        if (!KothaHubWebConfig.isInternalUrl(url)) return
        val sanitized = KothaHubWebConfig.sanitizeToSafeLoadUrl(url)
        prefs.edit().putString(KEY_FRIEND_API_ENDPOINT, sanitized).apply()
    }

    fun getDiscoveredFriendApiEndpoint(): String? {
        return prefs.getString(KEY_FRIEND_API_ENDPOINT, null)?.takeIf {
            KothaHubWebConfig.isInternalUrl(it)
        }
    }

    fun hasSeenNotificationKey(key: String): Boolean {
        val seen = prefs.getStringSet(KEY_SEEN_IDS, emptySet()).orEmpty()
        return seen.contains(key)
    }

    fun markNotificationKeysSeen(keys: Collection<String>) {
        if (keys.isEmpty()) return
        val existing = prefs.getStringSet(KEY_SEEN_IDS, emptySet()).orEmpty().toMutableList()
        keys.forEach { key ->
            if (!existing.contains(key)) {
                existing.add(key)
            }
        }
        val trimmed = if (existing.size > 120) existing.takeLast(120) else existing
        prefs.edit().putStringSet(KEY_SEEN_IDS, trimmed.toSet()).apply()
    }

    companion object {
        private const val PREFS_NAME = "kothahub_notif_sync_prefs"
        private const val KEY_API_ENDPOINT = "discovered_api_endpoint"
        private const val KEY_FRIEND_API_ENDPOINT = "discovered_friend_api_endpoint"
        private const val KEY_NOTIF_PAGE_URL = "discovered_notif_page_url"
        private const val KEY_LAST_UNREAD_COUNT = "last_unread_count"
        private const val KEY_LAST_FRIEND_COUNT = "last_friend_request_count"
        private const val KEY_SEEN_IDS = "seen_notif_keys"
    }
}
