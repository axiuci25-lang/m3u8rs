package ru.yourok.m3u8rs

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Keeps the process (and therefore the Rust download threads) alive while a
 * task is running, mirroring the original app's LoaderService behaviour.
 */
class DownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val ch = NotificationChannel(CHANNEL_ID, "下载任务", NotificationManager.IMPORTANCE_LOW)
            ch.setShowBadge(false)
            nm.createNotificationChannel(ch)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ServiceCompat.startForeground(
            this,
            NOTIF_ID,
            buildNotification("正在准备下载…", 0f, true),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
        scope.launch {
            while (isActive) {
                val tasks = withContext(Dispatchers.IO) { Engine.list() }
                val running = tasks.filter { it.running }
                if (running.isEmpty()) break
                val first = running.first()
                val text = buildString {
                    append(first.title.ifBlank { "任务 " + first.id })
                    append("  ")
                    append(Storage.formatBytes(first.bytesDone))
                    if (first.speedBps > 0) {
                        append("  ")
                        append(Storage.formatBytes(first.speedBps))
                        append("/s")
                    }
                    if (running.size > 1) append("  共 " + running.size + " 个任务")
                }
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.notify(NOTIF_ID, buildNotification(text, first.progress ?: 0f, first.progress == null))
                delay(1000)
            }
            stopSelf()
        }
        return START_STICKY
    }

    private fun buildNotification(text: String, progress: Float, indeterminate: Boolean): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("M3U8 下载器")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .setProgress(1000, (progress * 1000f).toInt(), indeterminate)
            .build()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL_ID = "m3u8rs_download"
        private const val NOTIF_ID = 1001

        fun start(ctx: Context) {
            val intent = Intent(ctx, DownloadService::class.java)
            try {
                ctx.startForegroundService(intent)
            } catch (t: Throwable) {
                // ignore: service start is best-effort
            }
        }
    }
}
