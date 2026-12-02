package com.example

import android.app.Application
import com.example.network.NetworkMonitor
import com.example.notifications.KothaHubNotificationManager
import com.example.notifications.KothaHubNotificationSyncJobService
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
        // Ensure heads-up + ping-sound channels and background sync job exist from startup
        KothaHubNotificationManager(this)
        KothaHubNotificationSyncJobService.schedulePeriodicSync(this)

        // Pre-warm DNS + TLS connection in background when device has validated internet
        appScope.launch {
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
