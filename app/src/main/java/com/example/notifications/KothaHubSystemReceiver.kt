package com.example.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Wakes notification and friend-request sync immediately when internet connectivity
 * returns or after device reboot / app update, even while the app UI is closed.
 */
class KothaHubSystemReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context?, intent: Intent?) {
        val appContext = context?.applicationContext ?: return
        val action = intent?.action ?: return

        when (action) {
            ACTION_NETWORK_CONNECTED -> {
                KothaHubNotificationSyncJobService.schedulePeriodicSync(appContext)
                KothaHubNotificationSyncJobService.scheduleImmediateCheck(
                    context = appContext,
                    minimumLatencyMs = 0L
                )
            }
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                KothaHubNotificationSyncJobService.schedulePeriodicSync(appContext)
                KothaHubNotificationSyncJobService.registerNetworkReconnectTrigger(appContext)
                KothaHubNotificationSyncJobService.scheduleImmediateCheck(
                    context = appContext,
                    minimumLatencyMs = 2_000L
                )
            }
        }
    }

    companion object {
        const val ACTION_NETWORK_CONNECTED = "com.example.notifications.ACTION_NETWORK_CONNECTED"
    }
}
