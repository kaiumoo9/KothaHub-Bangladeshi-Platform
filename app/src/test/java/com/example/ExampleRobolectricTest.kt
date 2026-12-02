package com.example

import android.content.Context
import android.webkit.WebViewClient
import androidx.test.core.app.ApplicationProvider
import com.example.webview.KothaHubWebConfig
import com.example.webview.KothaHubWebConfig.ConnectionErrorType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    @Test
    fun `app name matches KothaHub`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = context.getString(R.string.app_name)
        assertEquals("KothaHub", appName)
    }

    @Test
    fun `offline and error copy never leaks domain URLs`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val sensitiveStrings = listOf(
            context.getString(R.string.offline_title),
            context.getString(R.string.offline_subtitle),
            context.getString(R.string.error_timeout_title),
            context.getString(R.string.error_timeout_subtitle),
            context.getString(R.string.error_server_title),
            context.getString(R.string.error_server_subtitle),
            context.getString(R.string.error_security_title),
            context.getString(R.string.error_security_subtitle)
        )
        sensitiveStrings.forEach { text ->
            val lower = text.lowercase()
            assertFalse("Must not contain domain name", lower.contains("kothahub.com"))
            assertFalse("Must not contain http scheme", lower.contains("http://"))
            assertFalse("Must not contain https scheme", lower.contains("https://"))
        }
    }

    @Test
    fun `internal URL matcher identifies internal vs external hosts`() {
        assertTrue(KothaHubWebConfig.isInternalUrl("https://kothahub.com/"))
        assertTrue(KothaHubWebConfig.isInternalUrl("https://www.kothahub.com/feed"))
        assertTrue(KothaHubWebConfig.isInternalUrl("https://m.kothahub.com/profile"))
        assertFalse(KothaHubWebConfig.isInternalUrl("https://example.com/kothahub.com"))
        assertFalse(KothaHubWebConfig.isInternalUrl("https://fakekothahub.com/"))
        assertFalse(KothaHubWebConfig.isInternalUrl("tel:+8801700000000"))
        assertFalse(KothaHubWebConfig.isInternalUrl(null))
    }

    @Test
    fun `error code mapper masks network errors appropriately`() {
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
    }
}
