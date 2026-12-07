package com.grabit.grabit

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager

/**
 * Foreground service that keeps the process (and the CPU) alive while downloads run,
 * shows one ongoing progress notification, and posts a notification when a file finishes.
 * It stops itself when the last download ends.
 */
class DownloadService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private var wakeLock: PowerManager.WakeLock? = null
    private var lastUpdate = 0L

    private val listener: (Map<String, Any?>) -> Unit = { event -> onEngineEvent(event) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_PROGRESS, "Downloads in progress", NotificationManager.IMPORTANCE_LOW),
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_DONE, "Finished downloads", NotificationManager.IMPORTANCE_DEFAULT),
        )
        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "grabit:download").apply {
            setReferenceCounted(false)
            acquire(WAKE_LOCK_MAX_MS)
        }
        DownloadEngine.addListener(listener)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Must be called within a few seconds of startForegroundService().
        startForeground(NOTIF_PROGRESS, progressNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)

        val id = intent?.getStringExtra(EXTRA_ID)
        val url = intent?.getStringExtra(EXTRA_URL)
        if (id != null && url != null) {
            DownloadEngine.start(
                context = this,
                id = id,
                url = url,
                title = intent.getStringExtra(EXTRA_TITLE) ?: url,
                audioOnly = intent.getBooleanExtra(EXTRA_AUDIO_ONLY, false),
                maxHeight = intent.getIntExtra(EXTRA_MAX_HEIGHT, 1080),
                streams = intent.getIntExtra(EXTRA_STREAMS, 1),
            )
        } else {
            stopIfIdle()
        }
        return START_NOT_STICKY
    }

    /** Android 15+: a dataSync foreground service may only run ~6 hours; we must stop in time. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        DownloadEngine.cancelAll()
        stopSelf()
    }

    override fun onDestroy() {
        DownloadEngine.removeListener(listener)
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    private fun onEngineEvent(event: Map<String, Any?>) {
        val nm = getSystemService(NotificationManager::class.java)
        when (event["type"]) {
            "progress" -> {
                val now = System.currentTimeMillis()
                if (now - lastUpdate >= 1000) {
                    lastUpdate = now
                    nm.notify(NOTIF_PROGRESS, progressNotification())
                }
            }

            "done" -> {
                nm.notify(doneId(event), finishedNotification(event["title"] as? String, "Saved to ${event["file"]}"))
                stopIfIdle()
            }

            "error" -> {
                if (event["cancelled"] != true) {
                    nm.notify(
                        doneId(event),
                        finishedNotification(event["title"] as? String, "Download failed: ${event["message"]}"),
                    )
                }
                stopIfIdle()
            }
        }
    }

    private fun stopIfIdle() {
        main.post {
            if (DownloadEngine.activeCount == 0) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    private fun doneId(event: Map<String, Any?>) = NOTIF_DONE_BASE + (event["id"] as String).hashCode().and(0xFFFF)

    private fun openAppIntent(): PendingIntent {
        val launch = packageManager.getLaunchIntentForPackage(packageName)
        return PendingIntent.getActivity(this, 0, launch, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun progressNotification(): Notification {
        val items = DownloadEngine.activeSnapshot()
        val builder = Notification.Builder(this, CH_PROGRESS)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppIntent())

        when (items.size) {
            0 -> builder.setContentTitle("Starting download…").setProgress(0, 0, true)
            1 -> {
                val pct = items[0].progress.toInt().coerceIn(0, 100)
                builder.setContentTitle(items[0].title)
                    .setContentText(if (pct > 0) "$pct%" else "Starting…")
                    .setProgress(100, pct, pct <= 0)
            }

            else -> {
                val pct = (items.sumOf { it.progress.toDouble() } / items.size).toInt().coerceIn(0, 100)
                builder.setContentTitle("Downloading ${items.size} files")
                    .setContentText("$pct%")
                    .setProgress(100, pct, pct <= 0)
            }
        }
        return builder.build()
    }

    private fun finishedNotification(title: String?, text: String): Notification =
        Notification.Builder(this, CH_DONE)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title ?: "Grabit")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(openAppIntent())
            .build()

    companion object {
        private const val CH_PROGRESS = "downloads_progress"
        private const val CH_DONE = "downloads_done"
        private const val NOTIF_PROGRESS = 1
        private const val NOTIF_DONE_BASE = 1000
        private const val WAKE_LOCK_MAX_MS = 5 * 60 * 60 * 1000L // safety net: 5 hours

        private const val EXTRA_ID = "id"
        private const val EXTRA_URL = "url"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_AUDIO_ONLY = "audioOnly"
        private const val EXTRA_MAX_HEIGHT = "maxHeight"
        private const val EXTRA_STREAMS = "streams"

        fun start(
            context: Context,
            id: String,
            url: String,
            title: String,
            audioOnly: Boolean,
            maxHeight: Int,
            streams: Int,
        ) {
            val intent = Intent(context, DownloadService::class.java)
                .putExtra(EXTRA_ID, id)
                .putExtra(EXTRA_URL, url)
                .putExtra(EXTRA_TITLE, title)
                .putExtra(EXTRA_AUDIO_ONLY, audioOnly)
                .putExtra(EXTRA_MAX_HEIGHT, maxHeight)
                .putExtra(EXTRA_STREAMS, streams)
            context.startForegroundService(intent)
        }
    }
}
