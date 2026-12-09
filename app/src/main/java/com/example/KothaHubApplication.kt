package com.example

import android.app.Application
import android.webkit.CookieManager
import android.webkit.WebSettings
import com.example.network.NetworkMonitor
import com.example.notifications.KothaHubNotificationManager
import com.example.notifications.KothaHubNotificationSyncJobService
import com.example.webview.KothaHubTimeZoneHelper
import com.example.webview.KothaHubWebConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.net.HttpURLConnection
import java.net.URL

class KothaHubApplication : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        // Ensure heads-up + ping-sound channels, periodic sync, and instant reconnect trigger exist from startup
        KothaHubNotificationManager(this)
        KothaHubNotificationSyncJobService.schedulePeriodicSync(this)
        KothaHubNotificationSyncJobService.registerNetworkReconnectTrigger(this)

        // Pre-warm CookieManager & sync device location timezone before MainActivity draws
        runCatching {
            CookieManager.getInstance().setAcceptCookie(true)
            val tz = KothaHubTimeZoneHelper.resolveDeviceTimeZone(this)
            KothaHubTimeZoneHelper.syncTimeZoneCookies(tz)
        }

        // Pre-warm Chromium default User-Agent & DNS/TLS connection in background
        appScope.launch {
            runCatching { WebSettings.getDefaultUserAgent(this@KothaHubApplication) }
            val monitor = NetworkMonitor(this@KothaHubApplication)
            val online = monitor.isCurrentlyOnline()
            monitor.dispose()
            if (online) {
                runCatching {
                    val conn = (URL(KothaHubWebConfig.ENTRY_ENDPOINT).openConnection() as HttpURLConnection).apply {
                        requestMethod = "HEAD"
                        connectTimeout = 2500
                        readTimeout = 2500
                        instanceFollowRedirects = true
                    }
                    conn.connect()
                    conn.disconnect()
                }
            }
        }
    }
}
