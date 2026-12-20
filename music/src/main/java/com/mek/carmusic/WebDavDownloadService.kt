package com.mek.carmusic

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import java.util.Locale
import java.util.concurrent.Executors

/** Keeps explicitly started downloads alive in the background. Restored tasks are never auto-started. */
class WebDavDownloadService : Service() {
    private lateinit var manager: WebDavManager
    private val executor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "localmusic-webdav-download") }
    private val main = Handler(Looper.getMainLooper())
    private val lock = Any()
    private var working = false
    private var startRequested = false
    private var foreground = false
    @Volatile private var destroyed = false
    @Volatile private var normalStop = false
    @Volatile private var currentTaskId: Long? = null
    @Volatile private var currentNotification: Notification? = null

    override fun onCreate() {
        super.onCreate()
        manager = (application as MusicApplication).webDavManager
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "WebDAV 下载", NotificationManager.IMPORTANCE_LOW).apply {
                description = "显示用户启动的 WebDAV 文件下载进度"
                setShowBadge(false)
            }
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                if (!manager.hasPendingWork()) {
                    if (!working) finishService()
                    return START_NOT_STICKY
                }
                ensureForeground(manager.runningTask())
                startWorking()
            }
            ACTION_PAUSE_ALL -> {
                manager.pauseAll()
                if (!working) finishService()
            }
            ACTION_CANCEL_CURRENT -> currentTaskId?.let { manager.requestCancel(it) }
        }
        return START_NOT_STICKY
    }

    private fun startWorking() {
        synchronized(lock) {
            startRequested = true
            if (working) return
            working = true
        }
        executor.execute { runLoop() }
    }

    private fun runLoop() {
        try {
            while (true) {
                val task = manager.takeNextQueued()
                if (task == null) {
                    val restart = synchronized(lock) {
                        if (startRequested && manager.hasPendingWork()) {
                            startRequested = false
                            true
                        } else {
                            working = false
                            false
                        }
                    }
                    if (restart) continue else return
                }
                currentTaskId = task.id
                main.post {
                    if (!destroyed) updateNotification(task, task.bytesDone, task.bytesTotal, forceForeground = false)
                }
                val downloader = WebDavDownloadWorker(applicationContext, manager) { updated, done, total ->
                    if (currentTaskId == updated.id) {
                        main.post { if (!destroyed) updateNotification(updated, done, total, forceForeground = false) }
                    }
                }
                val outcome = try {
                    downloader.run(task)
                } catch (e: Exception) {
                    TransferOutcome(TransferOutcomeKind.FAILED, e.message ?: "下载失败", task.bytesDone, task.bytesTotal, task.etag, task.lastModified)
                }
                currentTaskId = null
                when (outcome.kind) {
                    TransferOutcomeKind.DONE -> manager.finishTask(task.id, task.mountId, WebDavTaskState.DONE, "", outcome.bytesDone, outcome.bytesTotal, outcome.etag, outcome.lastModified)
                    TransferOutcomeKind.PAUSED -> manager.finishTask(task.id, task.mountId, WebDavTaskState.PAUSED, outcome.message, outcome.bytesDone, outcome.bytesTotal, outcome.etag, outcome.lastModified)
                    TransferOutcomeKind.CANCELLED -> {
                        manager.deleteTaskRecord(task.id)
                        manager.discardPartialFile(task)
                    }
                    TransferOutcomeKind.NEEDS_ACTION -> manager.finishTask(task.id, task.mountId, WebDavTaskState.NEEDS_ACTION, outcome.message, outcome.bytesDone, outcome.bytesTotal, outcome.etag, outcome.lastModified)
                    TransferOutcomeKind.FAILED -> manager.finishTask(task.id, task.mountId, WebDavTaskState.FAILED, outcome.message, outcome.bytesDone, outcome.bytesTotal, outcome.etag, outcome.lastModified)
                }
            }
        } finally {
            synchronized(lock) { working = false }
            manager.flushCompletedScans()
            main.post { if (!destroyed) finishService() }
        }
    }

    private fun finishService() {
        val hasWork = try { manager.hasPendingWork() || synchronized(lock) { working || startRequested } } catch (_: Exception) { false }
        if (hasWork) {
            if (synchronized(lock) { !working }) startWorking()
            return
        }
        normalStop = true
        stopForeground(STOP_FOREGROUND_REMOVE)
        foreground = false
        notifyManager?.cancel(NOTIFICATION_ID)
        stopSelf()
    }

    private fun ensureForeground(task: WebDavDownload?) {
        val notification = buildNotification(task, task?.bytesDone ?: 0L, task?.bytesTotal ?: -1L)
        currentNotification = notification
        if (!foreground) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            foreground = true
        } else {
            notificationManager.notify(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(task: WebDavDownload, done: Long, total: Long, forceForeground: Boolean) {
        if (destroyed) return
        val notification = buildNotification(task, done, total)
        currentNotification = notification
        if (foreground) notificationManager.notify(NOTIFICATION_ID, notification)
        else if (forceForeground) ensureForeground(task)
    }

    private fun buildNotification(task: WebDavDownload?, done: Long, total: Long): Notification {
        val launch = packageManager.getLaunchIntentForPackage(packageName) ?: Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
            setPackage(packageName)
        }
        launch.putExtra(EXTRA_OPEN_WEBDAV_DOWNLOADS, true)
        launch.flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        val open = PendingIntent.getActivity(
            this, 7100, launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_music)
            .setContentTitle("WebDAV 下载")
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
        if (task == null) {
            builder.setContentText("准备下载…").setProgress(0, 0, true)
        } else {
            val name = task.fileName
            val progressText = when {
                total > 0L -> "${percent(done, total)}% · ${formatBytes(done)} / ${formatBytes(total)}"
                done > 0L -> "已下载 ${formatBytes(done)}"
                else -> "正在连接…"
            }
            builder.setContentText("$name · $progressText").setTicker(name)
            if (total > 0L) builder.setProgress(100, percent(done, total), false)
            else builder.setProgress(0, 0, true)
            builder.setStyle(Notification.BigTextStyle().bigText(name))
        }
        builder.addAction(
            Notification.Action.Builder(
                null, "暂停",
                PendingIntent.getService(
                    this, 7101,
                    Intent(this, WebDavDownloadService::class.java).setAction(ACTION_PAUSE_ALL),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            ).build()
        )
        if (task != null) {
            builder.addAction(
                Notification.Action.Builder(
                    null, "取消当前",
                    PendingIntent.getService(
                        this, 7102,
                        Intent(this, WebDavDownloadService::class.java).setAction(ACTION_CANCEL_CURRENT),
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                    ),
                ).build()
            )
        }
        return builder.build()
    }

    private val notificationManager: NotificationManager get() = getSystemService(NotificationManager::class.java)
    private val notifyManager: NotificationManager? get() = runCatching { notificationManager }.getOrNull()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        destroyed = true
        if (!normalStop) manager.pauseAll()
        executor.shutdownNow()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.mek.carmusic.action.WEBDAV_START"
        const val ACTION_PAUSE_ALL = "com.mek.carmusic.action.WEBDAV_PAUSE_ALL"
        const val ACTION_CANCEL_CURRENT = "com.mek.carmusic.action.WEBDAV_CANCEL_CURRENT"
        private const val CHANNEL_ID = "webdav_downloads"
        private const val NOTIFICATION_ID = 7100

        private fun percent(done: Long, total: Long): Int =
            if (total <= 0L) 0 else ((done.coerceAtLeast(0L) * 100L) / total).toInt().coerceIn(0, 100)

        private fun formatBytes(bytes: Long): String = when {
            bytes >= 1024L * 1024L * 1024L -> String.format(Locale.ROOT, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
            bytes >= 1024L * 1024L -> String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0))
            bytes >= 1024L -> String.format(Locale.ROOT, "%.0f KB", bytes / 1024.0)
            else -> "$bytes B"
        }
    }
}