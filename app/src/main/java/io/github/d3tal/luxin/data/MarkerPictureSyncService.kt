package io.github.d3tal.luxin.data

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import io.github.d3tal.luxin.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Foreground `dataSync` service keeping [MarkerPictureSyncManager] alive in the background
 * when the user switches apps or locks the screen, with a live progress notification and
 * one-tap stop action.
 */
class MarkerPictureSyncService : Service() {

    private val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    private var observerJob: Job? = null
    private var lastNotifyElapsedMs: Long = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureNotificationChannel()
        when (intent?.action) {
            ACTION_CANCEL -> {
                MarkerPictureSyncManager.cancelSync()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                val initial = MarkerPictureSyncManager.state.value
                startForegroundCompat(buildProgressNotification(initial))
                if (!initial.running) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return START_NOT_STICKY
                }
                startObservingProgress()
                return START_NOT_STICKY
            }
        }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15+ dataSync FGS timeout guard: stop cleanly preserving already-cached WebP files.
        MarkerPictureSyncManager.cancelSync()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        observerJob?.cancel()
        observerJob = null
        scope.cancel()
        super.onDestroy()
    }

    private fun startObservingProgress() {
        if (observerJob?.isActive == true) return
        val nm = getSystemService(NotificationManager::class.java)
        observerJob = scope.launch {
            var sawRunning = MarkerPictureSyncManager.state.value.running
            MarkerPictureSyncManager.state.collect { st ->
                if (st.running) {
                    sawRunning = true
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastNotifyElapsedMs >= NOTIFY_MIN_INTERVAL_MS || st.processed >= st.total) {
                        lastNotifyElapsedMs = now
                        nm.notify(PROGRESS_NOTIFICATION_ID, buildProgressNotification(st))
                    }
                } else if (sawRunning) {
                    st.statusText?.takeIf { it.isNotBlank() }?.let { summary ->
                        nm.notify(RESULT_NOTIFICATION_ID, buildResultNotification(summary, st.errorText))
                    }
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                PROGRESS_NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(PROGRESS_NOTIFICATION_ID, notification)
        }
    }

    private fun ensureNotificationChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Загрузка офлайн-подсказок",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Прогресс фоновой загрузки скриншотов меток Kongying"
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun openAppIntent(): PendingIntent = PendingIntent.getActivity(
        this,
        1,
        Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        },
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun cancelIntent(): PendingIntent = PendingIntent.getService(
        this,
        2,
        Intent(this, MarkerPictureSyncService::class.java).apply { action = ACTION_CANCEL },
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun buildProgressNotification(state: PictureSyncState): Notification {
        val title = if (state.scopeLabel.isNotBlank()) {
            "Подсказки: ${state.scopeLabel}"
        } else {
            "Загрузка подсказок Luxin"
        }
        val text = if (state.total > 0) {
            buildString {
                append("${state.processed} / ${state.total}")
                append(" · скачано ${state.downloaded} (${MarkerPictureSyncManager.formatBytes(state.bytesAdded)})")
                if (state.failed > 0) append(" · ошибок ${state.failed}")
            }
        } else {
            state.statusText ?: "Подготовка загрузки…"
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setProgress(state.total.coerceAtLeast(0), state.processed.coerceAtLeast(0), state.total <= 0)
            .setContentIntent(openAppIntent())
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Остановить", cancelIntent())
            .build()
    }

    private fun buildResultNotification(summary: String, errorText: String?): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(if (errorText != null) "Загрузка подсказок приостановлена" else "Подсказки загружены")
            .setContentText(summary)
            .setStyle(NotificationCompat.BigTextStyle().bigText(errorText ?: summary))
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(openAppIntent())
            .build()

    companion object {
        private const val CHANNEL_ID = "luxin_picture_sync"
        private const val PROGRESS_NOTIFICATION_ID = 2042
        private const val RESULT_NOTIFICATION_ID = 2043
        private const val NOTIFY_MIN_INTERVAL_MS = 450L

        const val ACTION_START = "io.github.d3tal.luxin.data.ACTION_PICTURE_SYNC_START"
        const val ACTION_CANCEL = "io.github.d3tal.luxin.data.ACTION_PICTURE_SYNC_CANCEL"

        fun start(context: Context) {
            val intent = Intent(context.applicationContext, MarkerPictureSyncService::class.java).apply {
                action = ACTION_START
            }
            runCatching {
                ContextCompat.startForegroundService(context.applicationContext, intent)
            }
        }
    }
}
