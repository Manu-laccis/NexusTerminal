package com.nexus.terminal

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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Servizio in primo piano: tiene vivo il processo mentre si scarica il modello e mostra
 * l'avanzamento nella notifica, anche con l'app in background o lo schermo spento.
 */
class DownloadService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var watcher: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            ModelDownloader.cancel()
            return START_NOT_STICKY
        }
        ensureChannel()
        val first = build("Preparo il download...", "", 0, 0, ongoing = true)
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, first, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, first)
        }
        ModelDownloader.start(applicationContext, ModelCatalog.byId(intent?.getStringExtra(EXTRA_MODEL)))
        if (watcher?.isActive != true) watcher = scope.launch { watch() }
        return START_NOT_STICKY
    }

    private suspend fun watch() {
        var last = 0L
        ModelDownloader.status.collect { s ->
            when (s) {
                is DownloadStatus.Running -> {
                    val now = SystemClock.uptimeMillis()
                    if (now - last >= 1000) {
                        last = now
                        val mb = "${s.done / 1_000_000} / ${s.total / 1_000_000} MB"
                        val pct = if (s.total > 0) (s.done * 100 / s.total).toInt() else 0
                        notify(NOTIF_ID, build("Scarico ${ModelDownloader.active?.name ?: "il modello"}", mb, pct, s.total, ongoing = true))
                    }
                }

                DownloadStatus.Done ->
                    finish("Modello scaricato", "Pronto all'uso nell'assistente.", done = true)

                is DownloadStatus.Failed -> finish("Download interrotto", s.message, done = false)
                DownloadStatus.Cancelled -> finish(null, "", done = false)
                DownloadStatus.Idle -> Unit
            }
        }
    }

    private fun finish(title: String?, text: String, done: Boolean) {
        stopForeground(STOP_FOREGROUND_REMOVE)
        if (title != null) {
            notify(DONE_ID, build(title, text, 0, 0, ongoing = false, finished = done))
        }
        stopSelf()
    }

    private fun notify(id: Int, n: Notification) {
        try {
            getSystemService(NotificationManager::class.java).notify(id, n)
        } catch (_: Exception) {
            // Senza permesso per le notifiche il download continua lo stesso.
        }
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Download del modello", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun build(
        title: String,
        text: String,
        percent: Int,
        total: Long,
        ongoing: Boolean,
        finished: Boolean = false
    ): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK
            ),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val b = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(
                if (finished) android.R.drawable.stat_sys_download_done
                else android.R.drawable.stat_sys_download
            )
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setOngoing(ongoing)
            .setAutoCancel(!ongoing)
        if (ongoing) {
            b.setProgress(100, percent, total <= 0)
            val cancel = PendingIntent.getService(
                this,
                1,
                Intent(this, DownloadService::class.java).setAction(ACTION_CANCEL),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            b.addAction(0, "Annulla", cancel)
        }
        return b.build()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "model_download"
        private const val NOTIF_ID = 41
        private const val DONE_ID = 42
        private const val ACTION_CANCEL = "com.nexus.terminal.CANCEL_DOWNLOAD"

        private const val EXTRA_MODEL = "model_id"

        fun start(context: Context, model: LocalModel) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, DownloadService::class.java).putExtra(EXTRA_MODEL, model.id)
            )
        }
    }
}

/** Permette al download di chiedere il permesso per le notifiche (Android 13 e successivi). */
object NotificationAccess {
    @Volatile
    var request: (() -> Unit)? = null

    fun ask() {
        request?.invoke()
    }
}
