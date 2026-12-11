package com.example

import android.webkit.WebSettings
import android.webkit.WebViewClient
import com.example.notifications.KothaHubNotificationManager
import com.example.notifications.KothaHubNotificationManager.NotificationCategory
import com.example.ui.components.buildMobileChromeUserAgent
import com.example.ui.components.resolveWebCacheMode
import com.example.webview.KothaHubTimeZoneHelper
import com.example.webview.KothaHubVideoThumbHelper
import com.example.webview.KothaHubWebConfig
import com.example.webview.KothaHubWebConfig.ConnectionErrorType
import com.example.webview.KothaHubWebConfig.SocialSection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExampleUnitTest {

    @Test
    fun timeZoneResolver_selectsCountrySpecificZonesForBangladeshAndIndia() {
        assertEquals(
            "Asia/Dhaka",
            KothaHubTimeZoneHelper.resolveEffectiveTimeZoneId(
                systemTimeZoneId = "UTC",
                networkCountryIso = "bd",
                simCountryIso = null,
                localeCountry = "US"
            )
        )
        assertEquals(
            "Asia/Kolkata",
            KothaHubTimeZoneHelper.resolveEffectiveTimeZoneId(
                systemTimeZoneId = "Asia/Dhaka",
                networkCountryIso = "IN",
                simCountryIso = "in",
                localeCountry = "BD"
            )
        )
        assertEquals(
            "Asia/Dhaka",
            KothaHubTimeZoneHelper.resolveEffectiveTimeZoneId(
                systemTimeZoneId = "Etc/UTC",
                networkCountryIso = "",
                simCountryIso = "bd",
                localeCountry = "US"
            )
        )
        assertEquals(
            "America/New_York",
            KothaHubTimeZoneHelper.resolveEffectiveTimeZoneId(
                systemTimeZoneId = "America/New_York",
                networkCountryIso = "us",
                simCountryIso = "us",
                localeCountry = "US"
            )
        )
    }

    @Test
    fun internalUrlMatcher_identifiesInternalAndExternalHosts() {
        assertTrue(KothaHubWebConfig.isInternalUrl("https://kothahub.com/"))
        assertTrue(KothaHubWebConfig.isInternalUrl("https://www.kothahub.com/feed"))
        assertTrue(KothaHubWebConfig.isInternalUrl("https://m.kothahub.com/profile"))
        assertTrue(
            KothaHubWebConfig.isInternalUrl(
                "https://kothahub.com${KothaHubVideoThumbHelper.VIRTUAL_THUMB_PATH}?src=https%3A%2F%2Fkothahub.com%2Freels%2F1.mp4"
            )
        )
        assertFalse(KothaHubWebConfig.isInternalUrl("https://example.com/kothahub.com"))
        assertFalse(KothaHubWebConfig.isInternalUrl("https://fakekothahub.com/"))
        assertFalse(KothaHubWebConfig.isInternalUrl("tel:+8801700000000"))
        assertFalse(KothaHubWebConfig.isInternalUrl(null))
    }

    @Test
    fun authAndFormRoutes_alwaysUseNetworkDefaultCacheMode() {
        assertTrue(KothaHubWebConfig.isAuthOrFormUrl("https://kothahub.com/reg/register.php"))
        assertTrue(KothaHubWebConfig.isAuthOrFormUrl("https://kothahub.com/verify-otp"))
        assertTrue(KothaHubWebConfig.isAuthOrFormUrl("https://kothahub.com/messages"))
        assertFalse(KothaHubWebConfig.isAuthOrFormUrl("https://kothahub.com/"))

        assertEquals(
            WebSettings.LOAD_DEFAULT,
            resolveWebCacheMode("https://kothahub.com/reg/register.php", isOnline = false)
        )
        assertEquals(
            WebSettings.LOAD_CACHE_ELSE_NETWORK,
            resolveWebCacheMode("https://kothahub.com/", isOnline = false)
        )
        assertEquals(
            WebSettings.LOAD_DEFAULT,
            resolveWebCacheMode("https://kothahub.com/", isOnline = true)
        )
    }

    @Test
    fun mobileChromeUserAgent_stripsWebViewMarkers() {
        val rawUa =
            "Mozilla/5.0 (Linux; Android 14; Pixel 7 Build/AP2A; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/128.0.0.0 Mobile Safari/537.36"
        val cleanUa = buildMobileChromeUserAgent(rawUa)
        assertFalse(cleanUa.contains("; wv"))
        assertFalse(cleanUa.contains("Version/4.0"))
        assertTrue(cleanUa.contains("Chrome/128.0.0.0 Mobile Safari/537.36"))
    }

    @Test
    fun inferActiveSection_mapsSocialRoutesCorrectly() {
        assertEquals(SocialSection.HOME, KothaHubWebConfig.inferActiveSection("https://kothahub.com/"))
        assertEquals(SocialSection.FRIENDS, KothaHubWebConfig.inferActiveSection("https://kothahub.com/friends"))
        assertEquals(SocialSection.NOTIFICATIONS, KothaHubWebConfig.inferActiveSection("https://kothahub.com/notifications"))
        assertEquals(SocialSection.MESSAGES, KothaHubWebConfig.inferActiveSection("https://kothahub.com/messages"))
        assertEquals(SocialSection.PROFILE, KothaHubWebConfig.inferActiveSection("https://kothahub.com/profile/kaium"))
        assertEquals(SocialSection.COMMUNITIES, KothaHubWebConfig.inferActiveSection("https://kothahub.com/communities"))
        assertEquals(SocialSection.VOICE_ROOMS, KothaHubWebConfig.inferActiveSection("https://kothahub.com/voice-rooms"))
        assertEquals(SocialSection.LOGIN, KothaHubWebConfig.inferActiveSection("https://kothahub.com/login"))
    }

    @Test
    fun errorCodeMapper_masksNetworkErrorsWithoutExposingUrls() {
        assertEquals(
            ConnectionErrorType.NO_INTERNET,
            KothaHubWebConfig.mapErrorCode(WebViewClient.ERROR_HOST_LOOKUP, isDeviceOnline = false)
        )
        assertEquals(
            ConnectionErrorType.TIMEOUT,
            KothaHubWebConfig.mapErrorCode(WebViewClient.ERROR_TIMEOUT, isDeviceOnline = true)
        )
        assertEquals(
            ConnectionErrorType.SECURITY_ERROR,
            KothaHubWebConfig.mapErrorCode(WebViewClient.ERROR_FAILED_SSL_HANDSHAKE, isDeviceOnline = true)
        )
        assertFalse(
            KothaHubWebConfig.shouldTreatAsConnectionFailure(
                errorCode = WebViewClient.ERROR_UNKNOWN,
                description = "net::ERR_ABORTED",
                isDeviceOnline = true
            )
        )
        assertTrue(KothaHubWebConfig.isCacheMissError("net::ERR_CACHE_MISS"))
        assertTrue(
            KothaHubWebConfig.shouldTreatAsConnectionFailure(
                errorCode = WebViewClient.ERROR_UNKNOWN,
                description = "net::ERR_CACHE_MISS",
                isDeviceOnline = true
            )
        )
        assertTrue(
            KothaHubWebConfig.shouldTreatAsConnectionFailure(
                errorCode = WebViewClient.ERROR_HOST_LOOKUP,
                description = "net::ERR_NAME_NOT_RESOLVED",
                isDeviceOnline = false
            )
        )
        assertTrue(
            KothaHubWebConfig.shouldTreatAsConnectionFailure(
                errorCode = WebViewClient.ERROR_UNKNOWN,
                description = "net::ERR_INTERNET_DISCONNECTED",
                isDeviceOnline = true
            )
        )
        assertTrue(
            KothaHubWebConfig.shouldTreatAsConnectionFailure(
                errorCode = WebViewClient.ERROR_UNKNOWN,
                description = "net::ERR_CONNECTION_RESET",
                isDeviceOnline = true
            )
        )
        assertEquals(
            ConnectionErrorType.NO_INTERNET,
            KothaHubWebConfig.mapErrorCode(
                errorCode = WebViewClient.ERROR_UNKNOWN,
                isDeviceOnline = true,
                description = "net::ERR_INTERNET_DISCONNECTED"
            )
        )
    }

    @Test
    fun sanitizeToSafeLoadUrl_upgradesHttpAndFallsBackToEntry() {
        assertEquals(
            "https://kothahub.com/posts",
            KothaHubWebConfig.sanitizeToSafeLoadUrl("http://kothahub.com/posts")
        )
        assertEquals(
            "https://kothahub.com/",
            KothaHubWebConfig.sanitizeToSafeLoadUrl("https://evil.com/")
        )
    }

    @Test
    fun notificationClassifier_categorizesAllSocialAndMarketingEvents() {
        assertEquals(
            NotificationCategory.FRIEND_REQUEST,
            KothaHubNotificationManager.classifyCategory("Rahim", "sent you a friend request")
        )
        assertEquals(
            NotificationCategory.FRIEND_ACCEPTED,
            KothaHubNotificationManager.classifyCategory("Karim", "accepted your friend request")
        )
        assertEquals(
            NotificationCategory.LIKE_OR_COMMENT,
            KothaHubNotificationManager.classifyCategory("Nadia", "commented on your post")
        )
        assertEquals(
            NotificationCategory.SHARE,
            KothaHubNotificationManager.classifyCategory("Tariq", "shared your photo")
        )
        assertEquals(
            NotificationCategory.GROUP_APPROVAL,
            KothaHubNotificationManager.classifyCategory("Admin", "approved your request to join Dhaka Tech group")
        )
        assertEquals(
            NotificationCategory.MESSAGE,
            KothaHubNotificationManager.classifyCategory("Sadia", "New message in inbox")
        )
        assertEquals(
            NotificationCategory.VIDEO_UPLOAD,
            KothaHubNotificationManager.classifyCategory("Rafi", "uploaded a new video")
        )
        assertEquals(
            NotificationCategory.VIDEO_REMOVED,
            KothaHubNotificationManager.classifyCategory("Moderation", "Your video was removed for policy review")
        )
        assertEquals(
            NotificationCategory.ADMIN_NOTICE,
            KothaHubNotificationManager.classifyCategory("Admin", "Important platform notice from অ্যাডমিন")
        )
        assertEquals(
            NotificationCategory.MARKETING,
            KothaHubNotificationManager.classifyCategory("Announcement", "Special promo update for creators")
        )
    }

    @Test
    fun notificationSanitizer_stripsRawUrlsFromContent() {
        val cleaned = KothaHubNotificationManager.sanitizeText(
            "Visit https://kothahub.com/promo or www.kothahub.com and m.kothahub.com and chrome-error://chromewebdata/ net::ERR_CACHE_MISS for details"
        )
        assertFalse(cleaned.contains("https://"))
        assertFalse(cleaned.contains("kothahub.com"))
        assertFalse(cleaned.contains("chrome-error"))
        assertFalse(cleaned.contains("ERR_CACHE_MISS"))
    }
}
