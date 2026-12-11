package com.example.notifications

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.webview.KothaHubWebConfig
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Displays Facebook-style high-priority Android heads-up notifications with ping sound,
 * vibration, and lock-screen visibility for friend requests, video uploads/removals,
 * admin alerts, likes, comments, shares, group approvals, and messages.
 */
class KothaHubNotificationManager(context: Context) {

    private val appContext = context.applicationContext
    private val notificationManager =
        appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    enum class NotificationCategory {
        FRIEND_REQUEST,
        FRIEND_ACCEPTED,
        VIDEO_UPLOAD,
        VIDEO_REMOVED,
        ADMIN_NOTICE,
        LIKE_OR_COMMENT,
        SHARE,
        GROUP_APPROVAL,
        MESSAGE,
        MARKETING,
        GENERAL
    }

    init {
        ensureChannelsCreated()
    }

    fun hasNotificationPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun showHeadsUpNotification(
        rawTitle: String?,
        rawBody: String?,
        categoryHint: String? = null,
        targetUrl: String? = null
    ) {
        if (!hasNotificationPermission()) return

        val sanitizedBody = sanitizeText(rawBody)
        val category = classifyCategory(rawTitle, sanitizedBody, categoryHint)
        val finalTitle = sanitizeText(rawTitle).ifBlank {
            appContext.getString(defaultTitleRes(category))
        }
        val finalBody = sanitizedBody.ifBlank { finalTitle }

        val dedupeKey = "${category.name}|$finalTitle|$finalBody"
        val now = System.currentTimeMillis()
        val lastShownAt = recentNotifications[dedupeKey]
        if (lastShownAt != null && (now - lastShownAt) < DEDUPE_WINDOW_MS) {
            return
        }
        recentNotifications[dedupeKey] = now
        if (recentNotifications.size > 64) {
            recentNotifications.entries.removeIf { (now - it.value) > DEDUPE_WINDOW_MS * 2 }
        }

        val channelId = channelIdFor(category)
        val tapIntent = Intent(appContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (KothaHubWebConfig.isInternalUrl(targetUrl)) {
                putExtra(EXTRA_TARGET_URL, KothaHubWebConfig.sanitizeToSafeLoadUrl(targetUrl))
            }
        }
        val requestCode = notificationIdCounter.incrementAndGet()
        val pendingIntent = PendingIntent.getActivity(
            appContext,
            requestCode,
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val largeIconBitmap = runCatching {
            BitmapFactory.decodeResource(appContext.resources, R.drawable.img_kothahub_logo)
        }.getOrNull()

        val pingSoundUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)

        val builder = NotificationCompat.Builder(appContext, channelId)
            .setSmallIcon(R.drawable.ic_notification_kh)
            .setContentTitle(finalTitle)
            .setContentText(finalBody)
            .setStyle(NotificationCompat.BigTextStyle().bigText(finalBody))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setSound(pingSoundUri)
            .setVibrate(PING_VIBRATION_PATTERN)
            .setDefaults(NotificationCompat.DEFAULT_LIGHTS)
            .setOnlyAlertOnce(false)
            .setWhen(now)
            .setShowWhen(true)
            .setCategory(
                when (category) {
                    NotificationCategory.MESSAGE -> NotificationCompat.CATEGORY_MESSAGE
                    NotificationCategory.MARKETING -> NotificationCompat.CATEGORY_PROMO
                    else -> NotificationCompat.CATEGORY_SOCIAL
                }
            )
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)

        if (largeIconBitmap != null) {
            builder.setLargeIcon(largeIconBitmap)
        }

        runCatching {
            NotificationManagerCompat.from(appContext).notify(requestCode, builder.build())
        }

        val safeTarget = targetUrl?.takeIf { KothaHubWebConfig.isInternalUrl(it) }
            ?.let { KothaHubWebConfig.sanitizeToSafeLoadUrl(it) }
        _inAppAlerts.tryEmit(
            InAppPushAlert(
                id = requestCode,
                title = finalTitle,
                body = finalBody,
                targetUrl = safeTarget
            )
        )
    }

    private fun ensureChannelsCreated() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return

        val pingSoundUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()

        val socialChannel = NotificationChannel(
            CHANNEL_SOCIAL,
            appContext.getString(R.string.notif_channel_social_name),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = appContext.getString(R.string.notif_channel_social_desc)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            setSound(pingSoundUri, audioAttributes)
            enableVibration(true)
            vibrationPattern = PING_VIBRATION_PATTERN
            enableLights(true)
            setShowBadge(true)
        }

        val messagesChannel = NotificationChannel(
            CHANNEL_MESSAGES,
            appContext.getString(R.string.notif_channel_messages_name),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = appContext.getString(R.string.notif_channel_messages_desc)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            setSound(pingSoundUri, audioAttributes)
            enableVibration(true)
            vibrationPattern = PING_VIBRATION_PATTERN
            enableLights(true)
            setShowBadge(true)
        }

        val marketingChannel = NotificationChannel(
            CHANNEL_MARKETING,
            appContext.getString(R.string.notif_channel_marketing_name),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = appContext.getString(R.string.notif_channel_marketing_desc)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            setSound(pingSoundUri, audioAttributes)
            enableVibration(true)
            vibrationPattern = PING_VIBRATION_PATTERN
            enableLights(true)
            setShowBadge(true)
        }

        notificationManager.createNotificationChannels(
            listOf(socialChannel, messagesChannel, marketingChannel)
        )
    }

    private fun channelIdFor(category: NotificationCategory): String {
        return when (category) {
            NotificationCategory.MESSAGE -> CHANNEL_MESSAGES
            NotificationCategory.MARKETING,
            NotificationCategory.ADMIN_NOTICE -> CHANNEL_MARKETING
            else -> CHANNEL_SOCIAL
        }
    }

    private fun defaultTitleRes(category: NotificationCategory): Int {
        return when (category) {
            NotificationCategory.FRIEND_REQUEST -> R.string.notif_title_friend_request
            NotificationCategory.FRIEND_ACCEPTED -> R.string.notif_title_friend_accepted
            NotificationCategory.VIDEO_UPLOAD -> R.string.notif_title_video_upload
            NotificationCategory.VIDEO_REMOVED -> R.string.notif_title_video_removed
            NotificationCategory.ADMIN_NOTICE -> R.string.notif_title_admin_notice
            NotificationCategory.LIKE_OR_COMMENT -> R.string.notif_title_like_comment
            NotificationCategory.SHARE -> R.string.notif_title_share
            NotificationCategory.GROUP_APPROVAL -> R.string.notif_title_group_approval
            NotificationCategory.MESSAGE -> R.string.notif_title_message
            NotificationCategory.MARKETING -> R.string.notif_title_marketing
            NotificationCategory.GENERAL -> R.string.notif_title_general
        }
    }

    companion object {
        data class InAppPushAlert(
            val id: Int,
            val title: String,
            val body: String,
            val targetUrl: String?
        )

        private val _inAppAlerts = MutableSharedFlow<InAppPushAlert>(extraBufferCapacity = 16)
        val inAppAlerts: SharedFlow<InAppPushAlert> = _inAppAlerts.asSharedFlow()

        // v2 channels ensure existing installs pick up sound + lockscreen + IMPORTANCE_HIGH settings
        const val CHANNEL_SOCIAL = "kothahub_social_v2"
        const val CHANNEL_MESSAGES = "kothahub_messages_v2"
        const val CHANNEL_MARKETING = "kothahub_marketing_v2"
        const val EXTRA_TARGET_URL = "extra_kothahub_target_url"
        private const val DEDUPE_WINDOW_MS = 12_000L
        private val PING_VIBRATION_PATTERN = longArrayOf(0L, 180L, 80L, 180L)

        private val notificationIdCounter = AtomicInteger(2000)
        private val recentNotifications = ConcurrentHashMap<String, Long>()

        fun sanitizeText(input: String?): String {
            if (input.isNullOrBlank()) return ""
            return input
                .replace(Regex("(?:https?|ftp|chrome-error)://\\S*", RegexOption.IGNORE_CASE), "")
                .replace(Regex("(?:www\\.|m\\.)?kothahub\\.com\\S*", RegexOption.IGNORE_CASE), "KothaHub")
                .replace(Regex("net::ERR_[A-Z0-9_]+", RegexOption.IGNORE_CASE), "")
                .replace(Regex("\\bERR_[A-Z0-9_]{3,}\\b", RegexOption.IGNORE_CASE), "")
                .replace(Regex("\\s{2,}"), " ")
                .trim()
        }

        fun classifyCategory(
            title: String?,
            body: String?,
            hint: String? = null
        ): NotificationCategory {
            val combined = listOfNotNull(hint, title, body).joinToString(" ").lowercase()
            return when {
                combined.contains("accept") || combined.contains("accepted") ||
                    combined.contains("এক্সেপ্ট") || combined.contains("গ্রহণ") ->
                    NotificationCategory.FRIEND_ACCEPTED

                combined.contains("friend request") || combined.contains("sent you a request") ||
                    combined.contains("ফ্রেন্ড রিকোয়েস্ট") || combined.contains("বন্ধু") ->
                    NotificationCategory.FRIEND_REQUEST

                (combined.contains("video") || combined.contains("ভিডিও")) &&
                    (combined.contains("remov") || combined.contains("delet") ||
                        combined.contains("takedown") || combined.contains("রিমুভ")) ->
                    NotificationCategory.VIDEO_REMOVED

                (combined.contains("video") || combined.contains("ভিডিও")) &&
                    (combined.contains("upload") || combined.contains("posted") ||
                        combined.contains("new video") || combined.contains("আপলোড")) ->
                    NotificationCategory.VIDEO_UPLOAD

                combined.contains("group") || combined.contains("community") ||
                    combined.contains("approved") || combined.contains("approval") ||
                    combined.contains("গ্রুপ") || combined.contains("অনুমোদন") ->
                    NotificationCategory.GROUP_APPROVAL

                combined.contains("admin") || combined.contains("moderation") ||
                    combined.contains("system notice") || combined.contains("অ্যাডমিন") ->
                    NotificationCategory.ADMIN_NOTICE

                combined.contains("share") || combined.contains("shared") ||
                    combined.contains("শেয়ার") ->
                    NotificationCategory.SHARE

                combined.contains("like") || combined.contains("react") ||
                    combined.contains("comment") || combined.contains("replied") ||
                    combined.contains("লাইক") || combined.contains("কমেন্ট") ->
                    NotificationCategory.LIKE_OR_COMMENT

                combined.contains("message") || combined.contains("chat") ||
                    combined.contains("inbox") || combined.contains("মেসেজ") ->
                    NotificationCategory.MESSAGE

                combined.contains("promo") || combined.contains("offer") ||
                    combined.contains("marketing") || combined.contains("announcement") ||
                    combined.contains("মার্কেটিং") || combined.contains("অফার") ->
                    NotificationCategory.MARKETING

                else -> NotificationCategory.GENERAL
            }
        }
    }
}
