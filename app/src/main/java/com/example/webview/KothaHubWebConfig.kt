package com.example.webview

import android.webkit.WebViewClient
import java.net.URI

/**
 * Encapsulates KothaHub web routing, verified platform endpoints, and strict URL-privacy rules.
 * Never expose raw endpoint strings or error descriptions containing URLs to the UI.
 */
object KothaHubWebConfig {

    private const val PRIMARY_HOST = "kothahub.com"
    internal const val ENTRY_ENDPOINT = "https://$PRIMARY_HOST/"
    internal const val LOGIN_ENDPOINT = "https://$PRIMARY_HOST/login"
    internal const val REGISTER_ENDPOINT = "https://$PRIMARY_HOST/register"
    internal const val ABOUT_ENDPOINT = "https://$PRIMARY_HOST/about"
    internal const val TERMS_ENDPOINT = "https://$PRIMARY_HOST/terms"
    internal const val BLANK_PAGE = "about:blank"

    enum class ConnectionErrorType {
        NO_INTERNET,
        TIMEOUT,
        SERVER_BUSY,
        SECURITY_ERROR
    }

    enum class SocialSection {
        HOME,
        FRIENDS,
        CREATE_POST,
        NOTIFICATIONS,
        MESSAGES,
        PROFILE,
        COMMUNITIES,
        VOICE_ROOMS,
        SEARCH,
        SETTINGS,
        LOGIN,
        REGISTER,
        ABOUT,
        TERMS,
        LOGOUT
    }

    fun isInternalUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase() ?: return false
        if (scheme != "https" && scheme != "http") return false
        val host = uri.host?.lowercase() ?: return false
        return host == PRIMARY_HOST || host.endsWith(".$PRIMARY_HOST")
    }

    fun sanitizeToSafeLoadUrl(candidateUrl: String?): String {
        return if (isInternalUrl(candidateUrl)) {
            candidateUrl!!.trim().replaceFirst("http://", "https://")
        } else {
            ENTRY_ENDPOINT
        }
    }

    fun inferActiveSection(url: String?): SocialSection {
        if (url.isNullOrBlank() || url == BLANK_PAGE) return SocialSection.HOME
        val path = runCatching { URI(url.trim()).path?.lowercase().orEmpty() }.getOrDefault("")
        return when {
            path == "/" || path.isEmpty() || path.contains("feed") || path.contains("home") ->
                SocialSection.HOME
            path.contains("friend") || path.contains("people") || path.contains("requests") ->
                SocialSection.FRIENDS
            path.contains("notification") || path.contains("alert") ->
                SocialSection.NOTIFICATIONS
            path.contains("message") || path.contains("chat") || path.contains("inbox") ->
                SocialSection.MESSAGES
            path.contains("profile") || path.contains("/user") || path.contains("/u/") ->
                SocialSection.PROFILE
            path.contains("communit") || path.contains("group") ->
                SocialSection.COMMUNITIES
            path.contains("voice") || path.contains("audio") || path.contains("room") ->
                SocialSection.VOICE_ROOMS
            path.contains("search") || path.contains("explore") || path.contains("discover") ->
                SocialSection.SEARCH
            path.contains("setting") || path.contains("privacy") ->
                SocialSection.SETTINGS
            path.contains("login") || path.contains("signin") ->
                SocialSection.LOGIN
            path.contains("register") || path.contains("signup") ->
                SocialSection.REGISTER
            path.contains("about") -> SocialSection.ABOUT
            path.contains("terms") -> SocialSection.TERMS
            else -> SocialSection.HOME
        }
    }

    fun isAuthOrFormUrl(url: String?): Boolean {
        if (url.isNullOrBlank() || url == BLANK_PAGE) return false
        val lower = url.trim().lowercase()
        return lower.contains("/reg/") ||
            lower.contains("register") ||
            lower.contains("signup") ||
            lower.contains("login") ||
            lower.contains("signin") ||
            lower.contains("verify") ||
            lower.contains("otp") ||
            lower.contains("confirm") ||
            lower.contains("activate") ||
            lower.contains("password") ||
            lower.contains("reset") ||
            lower.contains("auth") ||
            lower.contains("message") ||
            lower.contains("chat") ||
            lower.contains("inbox")
    }

    fun isCacheMissError(description: CharSequence?): Boolean {
        val desc = description?.toString()?.uppercase().orEmpty()
        return desc.contains("ERR_CACHE_MISS")
    }

    fun shouldTreatAsConnectionFailure(
        errorCode: Int,
        description: CharSequence?,
        isDeviceOnline: Boolean
    ): Boolean {
        val desc = description?.toString()?.uppercase().orEmpty()
        // Chromium fires ERR_ABORTED when a fast click or SPA redirect cancels an active request
        if (isDeviceOnline && desc.contains("ERR_ABORTED")) {
            return false
        }
        // Any other main-frame error (including ERR_INTERNET_DISCONNECTED, ERR_CACHE_MISS,
        // ERR_CONNECTION_RESET, ERR_NETWORK_CHANGED) must be masked so Chromium never shows a URL
        return true
    }

    fun mapErrorCode(
        errorCode: Int,
        isDeviceOnline: Boolean,
        description: CharSequence? = null
    ): ConnectionErrorType {
        if (!isDeviceOnline) return ConnectionErrorType.NO_INTERNET
        val desc = description?.toString()?.uppercase().orEmpty()
        return when {
            desc.contains("INTERNET_DISCONNECTED") ||
                desc.contains("NAME_NOT_RESOLVED") ||
                desc.contains("ADDRESS_UNREACHABLE") ||
                desc.contains("NETWORK_CHANGED") ||
                desc.contains("CONNECTION_RESET") ||
                desc.contains("CONNECTION_CLOSED") ||
                desc.contains("CONNECTION_REFUSED") ||
                desc.contains("DISCONNECTED") -> ConnectionErrorType.NO_INTERNET
            desc.contains("TIMED_OUT") -> ConnectionErrorType.TIMEOUT
            desc.contains("SSL") || desc.contains("CERT") -> ConnectionErrorType.SECURITY_ERROR
            else -> when (errorCode) {
                WebViewClient.ERROR_TIMEOUT,
                WebViewClient.ERROR_CONNECT -> ConnectionErrorType.TIMEOUT
                WebViewClient.ERROR_HOST_LOOKUP,
                WebViewClient.ERROR_IO,
                WebViewClient.ERROR_UNKNOWN -> ConnectionErrorType.NO_INTERNET
                WebViewClient.ERROR_FAILED_SSL_HANDSHAKE -> ConnectionErrorType.SECURITY_ERROR
                else -> ConnectionErrorType.SERVER_BUSY
            }
        }
    }
}
