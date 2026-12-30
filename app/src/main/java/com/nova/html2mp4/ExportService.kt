package com.nova.html2mp4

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
import android.util.Log
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class ExportService : Service() {
    private val cancelled = AtomicBoolean(false)
    private val terminalStatusSent = AtomicBoolean(false)
    private val worker = Executors.newSingleThreadExecutor()
    @Volatile private var completionSent = false
    @Volatile private var exporting = false
    private var exportStartedElapsed = 0L
    private var lastProgressAt = 0L
    private var lastProgressPercent = -1

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> synchronized(exportLock) {
                if (exporting && isExporting) {
                    cancelled.set(true)
                    sendStatus(STATE_CANCELLING, 0, 0, "Ləğv edilir…", null)
                } else {
                    Log.i("HTML2MP4", "ACTION_CANCEL ignored: no export is active")
                }
            }
            ACTION_START -> synchronized(exportLock) {
                if (!isExporting) {
                    exporting = true
                    isExporting = true
                    startExport(intent)
                } else {
                    Log.w("HTML2MP4", "ACTION_START ignored: an export is already running")
                }
            }
            else -> stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    private fun startExport(intent: Intent) {
        cancelled.set(false)
        terminalStatusSent.set(false)
        completionSent = false
        exportStartedElapsed = SystemClock.elapsedRealtime()
        lastProgressAt = 0L
        lastProgressPercent = -1
        createChannel()
        try {
            startAsForeground(buildNotification("İxrac hazırlanır", 0))
        } catch (error: Throwable) {
            Log.e("HTML2MP4", "Foreground export notification could not be promoted.", error)
            sendTerminalStatus(
                STATE_FAILED, 0, 0,
                error.message ?: "Foreground ixrac xidməti başlatmaq mümkün olmadı.", null
            )
            synchronized(exportLock) {
                exporting = false
                isExporting = false
            }
            stopSelf()
            return
        }
        val config = runCatching { ExportConfig.fromIntent(intent, filesDir).validated() }.getOrElse {
            sendTerminalStatus(STATE_FAILED, 0, 0, it.message ?: "Parametrlər düzgün deyil.", null)
            stopForeground(STOP_FOREGROUND_REMOVE)
            synchronized(exportLock) {
                exporting = false
                isExporting = false
            }
            stopSelf()
            return
        }
        worker.execute {
            try {
                val report = OfflineExportEngine(
                    applicationContext,
                    { cancelled.get() },
                    { completed, total, detail ->
                        val percent = if (total > 0) (completed * 100 / total).coerceIn(0, 100) else 0
                        val elapsed = SystemClock.elapsedRealtime() - exportStartedElapsed
                        val eta = if (completed > 0 && total > completed) {
                            elapsed * (total - completed) / completed
                        } else -1L
                        val now = SystemClock.elapsedRealtime()
                        if (percent != lastProgressPercent || now - lastProgressAt >= 200L || completed >= total) {
                            if (!terminalStatusSent.get()) {
                                sendStatus(STATE_PROGRESS, completed, total, detail, null, elapsed, eta)
                                updateNotification(detail, percent)
                            }
                            lastProgressAt = now
                            lastProgressPercent = percent
                        }
                    }
                ).export(config)
                if (sendTerminalStatus(
                        STATE_DONE, report.frames, report.targetFrames,
                        report.toDisplayText(), report.uri.toString()
                    )
                ) {
                    completionSent = true
                    updateNotification("İxrac tamamlandı", 100)
                }
            } catch (_: java.util.concurrent.CancellationException) {
                if (sendTerminalStatus(STATE_CANCELLED, 0, 0, "İxrac ləğv edildi. Natamam MP4 silindi.", null)) {
                    updateNotification("İxrac ləğv edildi", 0)
                }
            } catch (t: Throwable) {
                if (sendTerminalStatus(STATE_FAILED, 0, 0, t.message ?: t.javaClass.simpleName, null)) {
                    updateNotification("İxrac xətası", 0)
                }
            } finally {
                synchronized(exportLock) {
                    exporting = false
                    isExporting = false
                }
                stopForeground(if (completionSent) STOP_FOREGROUND_DETACH else STOP_FOREGROUND_REMOVE)
                // Ignore later duplicate ACTION_START startIds; stop after the active export.
                stopSelf()
            }
        }
    }

    private fun sendTerminalStatus(
        state: String,
        completed: Int,
        total: Int,
        message: String,
        uri: String?
    ): Boolean {
        if (!terminalStatusSent.compareAndSet(false, true)) return false
        sendStatus(state, completed, total, message, uri)
        return true
    }

    private fun startAsForeground(notification: Notification) {
        if (Build.VERSION.SDK_INT >= 35) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
            )
        } else if (Build.VERSION.SDK_INT >= 29) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "MP4 ixracı", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun buildNotification(text: String, progress: Int? = null): Notification {
        val cancelIntent = PendingIntent.getService(
            this, 1,
            Intent(this, ExportService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val contentIntent = PendingIntent.getActivity(
            this, 2, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.html2mp4_notification)
            .setContentTitle("HTML2MP4")
            .setContentText(text)
            .setContentIntent(contentIntent)
            .setOngoing(progress != 100)
            .setOnlyAlertOnce(true)
            .setProgress(100, progress ?: 0, progress == null)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Ləğv et", cancelIntent)
            .build()
    }

    private fun updateNotification(text: String, progress: Int) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIFICATION_ID, buildNotification(text, progress))
    }

    private fun sendStatus(
        state: String,
        completed: Int,
        total: Int,
        message: String,
        uri: String?,
        elapsedMs: Long = 0L,
        etaMs: Long = -1L
    ) {
        getSharedPreferences("lgmp_tiktok_prefs_v2", MODE_PRIVATE).edit()
            .putString("export_state", state)
            .putInt("export_completed", completed)
            .putInt("export_total", total)
            .putString("export_message", message)
            .putString("export_uri", uri)
            .putLong("export_elapsed", elapsedMs)
            .putLong("export_eta", etaMs)
            .apply()
        val intent = Intent(ACTION_STATUS).setPackage(packageName).apply {
            putExtra(EXTRA_STATE, state)
            putExtra(EXTRA_COMPLETED, completed)
            putExtra(EXTRA_TOTAL, total)
            putExtra(EXTRA_MESSAGE, message)
            putExtra(EXTRA_URI, uri)
            putExtra(EXTRA_ELAPSED, elapsedMs)
            putExtra(EXTRA_ETA, etaMs)
        }
        sendBroadcast(intent)
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        synchronized(exportLock) {
            if (isExporting) {
                cancelled.set(true)
                sendStatus(STATE_CANCELLING, 0, 0, "Android ixrac xidmətinə vaxt limiti tətbiq etdi; təmizləmə davam edir.", null)
                if (sendTerminalStatus(
                        STATE_FAILED, 0, 0,
                        "Android ixrac üçün vaxt limitini tətbiq etdi; natamam fayllar təmizlənəcək.", null
                    )
                ) {
                    Log.w("HTML2MP4", "Export stopped by foreground-service timeout; codec and muxer cleanup remains owned by the worker finally block.")
                }
                worker.shutdownNow()
            }
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        cancelled.set(true)
        worker.shutdownNow()
        // The worker's finally block owns the global isExporting transition.
        super.onDestroy()
    }

    companion object {
        val exportLock = Any()

        @Volatile var isExporting: Boolean = false
            private set

        const val ACTION_START = "com.nova.html2mp4.export.START"
        const val ACTION_CANCEL = "com.nova.html2mp4.export.CANCEL"
        const val ACTION_STATUS = "com.nova.html2mp4.export.STATUS"
        const val EXTRA_STATE = "state"
        const val EXTRA_COMPLETED = "completed"
        const val EXTRA_TOTAL = "total"
        const val EXTRA_MESSAGE = "message"
        const val EXTRA_URI = "uri"
        const val EXTRA_ELAPSED = "elapsed_ms"
        const val EXTRA_ETA = "eta_ms"
        const val STATE_PROGRESS = "progress"
        const val STATE_CANCELLING = "cancelling"
        const val STATE_CANCELLED = "cancelled"
        const val STATE_DONE = "done"
        const val STATE_FAILED = "failed"
        private const val CHANNEL_ID = "html2mp4_offline_export"
        private const val NOTIFICATION_ID = 4207
    }
}
