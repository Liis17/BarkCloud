package com.barkfluff.BarkCloud.data.offline

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.barkfluff.BarkCloud.BarkCloudApplication
import com.barkfluff.BarkCloud.MainActivity
import com.barkfluff.BarkCloud.R

object OfflineSyncNotification {
    const val ID = 4203
    private const val CHANNEL_ID = "barkcloud_offline"

    fun create(context: Context, progress: OfflineProgress?): Notification {
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.offline_title),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
        val total = progress?.total ?: 0
        val done = progress?.done ?: 0
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_barkcloud)
            .setContentTitle(context.getString(R.string.offline_notification_title))
            .setContentText(if (total > 0) context.getString(R.string.offline_progress, done, total) else null)
            .setContentIntent(
                PendingIntent.getActivity(
                    context,
                    0,
                    Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            .addAction(
                0,
                context.getString(R.string.common_cancel),
                PendingIntent.getBroadcast(
                    context,
                    0,
                    Intent(context, OfflineSyncCancelReceiver::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(total, done, total == 0)
            .build()
    }

    /** Смахнутое уведомление обновления не возвращают. */
    fun isShown(context: Context): Boolean =
        context.getSystemService(NotificationManager::class.java).activeNotifications.any { it.id == ID }
}

/** «Отмена» в уведомлении. Работу отменяет сам воркер: отмена через WorkManager сняла бы и периодическую. */
class OfflineSyncCancelReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        (context.applicationContext as BarkCloudApplication).offlineLibrary.cancelCurrentSync()
    }
}
