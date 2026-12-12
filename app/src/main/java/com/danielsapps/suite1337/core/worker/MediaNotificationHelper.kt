package com.danielsapps.suite1337.core.worker

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.ForegroundInfo
import androidx.work.WorkManager
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.VideoEditorApplication
import com.danielsapps.suite1337.data.local.FgsQuotaType
import java.util.UUID

class MediaNotificationHelper(
    private val context: Context,
    private val conversionController: EditConversionNotificationController? = null
) {

    private val notificationManager =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    val controller: EditConversionNotificationController?
        get() = conversionController
            ?: (context.applicationContext as? VideoEditorApplication)?.container?.editConversionNotificationController

    fun ensureChannelCreated() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = context.getString(R.string.notification_channel_description)
            setShowBadge(false)
        }
        notificationManager.createNotificationChannel(channel)
    }

    fun buildProgressNotification(
        workId: UUID?,
        title: String,
        progressPercent: Int,
        detailText: String,
        ongoing: Boolean = progressPercent < 100,
        contentIntent: android.app.PendingIntent? = null,
        deepLinkJobId: String? = null
    ): android.app.Notification {
        ensureChannelCreated()
        val resolvedContentIntent = contentIntent ?: com.danielsapps.suite1337.core.navigation.NotificationDeepLinkRouter
            .buildPendingIntent(
                context = context,
                target = com.danielsapps.suite1337.core.navigation.NotificationDeepLinkTarget
                    .EditsConversionsTab2(focusJobId = deepLinkJobId ?: workId?.toString())
            )

        val indeterminate = progressPercent <= 0
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(title)
            .setContentText(detailText)
            .setContentIntent(resolvedContentIntent)
            .setOnlyAlertOnce(true)
            .setOngoing(ongoing)
            .setAutoCancel(!ongoing)
            .setProgress(100, progressPercent.coerceIn(0, 100), indeterminate)
        if (ongoing && workId != null) {
            val cancelPendingIntent = WorkManager.getInstance(context)
                .createCancelPendingIntent(workId)
            builder.addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                context.getString(R.string.cancel_job),
                cancelPendingIntent
            )
        }
        return builder.build()
    }

    fun notifyStandardProgress(
        workId: UUID?,
        notificationId: Int,
        title: String,
        progressPercent: Int,
        detailText: String,
        ongoing: Boolean = progressPercent < 100,
        contentIntent: android.app.PendingIntent? = null,
        deepLinkJobId: String? = null
    ) {
        runCatching {
            notificationManager.notify(
                null,
                notificationId,
                buildProgressNotification(workId, title, progressPercent, detailText, ongoing, contentIntent, deepLinkJobId)
            )
        }
    }

    fun cancelNotification(notificationId: Int) {
        runCatching { notificationManager.cancel(null, notificationId) }
    }

    fun createForegroundInfo(
        workId: UUID,
        notificationId: Int,
        title: String,
        progressPercent: Int,
        detailText: String,
        fgsType: FgsQuotaType = FgsQuotaType.MEDIA_PROCESSING,
        contentIntent: android.app.PendingIntent? = null,
        deepLinkJobId: String? = null
    ): ForegroundInfo {
        val notification = buildProgressNotification(
            workId = workId,
            title = title,
            progressPercent = progressPercent,
            detailText = detailText,
            contentIntent = contentIntent,
            deepLinkJobId = deepLinkJobId
        )
        return when {
            fgsType == FgsQuotaType.DATA_SYNC && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> {
                ForegroundInfo(
                    notificationId,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM -> {
                ForegroundInfo(
                    notificationId,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
                )
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> {
                ForegroundInfo(
                    notificationId,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            }
            else -> {
                ForegroundInfo(notificationId, notification)
            }
        }
    }

    companion object {
        const val CHANNEL_ID = "offline_media_processing_channel"
    }
}
