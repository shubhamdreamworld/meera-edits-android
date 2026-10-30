package com.meera.edits.engine

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.meera.edits.MainActivity
import com.meera.edits.R
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** The foreground progress notification and the result notifications, throttled to one update a second. */
@androidx.media3.common.util.UnstableApi
@Singleton
class PipelineNotifier @Inject constructor(@ApplicationContext private val context: Context) {

    private var lastPost = 0L

    fun ensureChannels() {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_PROGRESS, context.getString(R.string.notif_channel_progress), NotificationManager.IMPORTANCE_LOW).apply {
                description = context.getString(R.string.notif_channel_progress_desc)
                setShowBadge(false)
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_RESULTS, context.getString(R.string.notif_channel_results), NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = context.getString(R.string.notif_channel_results_desc)
            },
        )
    }

    fun buildProgress(progress: PipelineRunner.Progress?, cancelIntent: PendingIntent, projectId: Long): Notification {
        val builder = NotificationCompat.Builder(context, CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(progress?.title ?: context.getString(R.string.notif_preparing))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(openAppIntent(projectId))
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, context.getString(R.string.action_cancel), cancelIntent)
        if (progress != null) {
            builder.setContentText(progress.detail)
            builder.setProgress(1000, (progress.fraction * 1000).toInt().coerceIn(0, 1000), false)
        } else {
            builder.setProgress(0, 0, true)
        }
        return builder.build()
    }

    fun postProgress(notification: Notification, force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastPost < 1000) return
        lastPost = now
        notify(PROGRESS_ID, notification)
    }

    fun postDone(projectId: Long) = postResult(context.getString(R.string.notif_done_title), context.getString(R.string.notif_done_text), projectId)

    fun postFailed(message: String, projectId: Long) = postResult(context.getString(R.string.notif_failed_title), message, projectId)

    fun postTimeout(projectId: Long) = postResult(context.getString(R.string.notif_paused_title), context.getString(R.string.notif_paused_text), projectId)

    private fun postResult(title: String, text: String, projectId: Long) {
        val n = NotificationCompat.Builder(context, CHANNEL_RESULTS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(openAppIntent(projectId))
            .build()
        notify(RESULT_ID_BASE + (projectId % 1000).toInt(), n)
    }

    private fun notify(id: Int, n: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        try {
            NotificationManagerCompat.from(context).notify(id, n)
        } catch (e: SecurityException) {
            // Notifications disabled; progress is still visible in-app.
        }
    }

    private fun openAppIntent(projectId: Long): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            action = MainActivity.ACTION_OPEN_PROJECT
            putExtra(MainActivity.EXTRA_PROJECT_ID, projectId)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        return PendingIntent.getActivity(context, (projectId % Int.MAX_VALUE).toInt(), intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    companion object {
        const val CHANNEL_PROGRESS = "editing_progress"
        const val CHANNEL_RESULTS = "editing_results"
        const val PROGRESS_ID = 1001
        const val RESULT_ID_BASE = 2000
    }
}
