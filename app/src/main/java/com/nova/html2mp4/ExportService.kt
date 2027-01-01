package com.nova.html2mp4

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean

class ExportService : Service() {
    private class ExportRun(val runId: Long, var serviceStartId: Int) {
        val cancelled = AtomicBoolean(false)
        val terminalStatusSent = AtomicBoolean(false)
        val cancellingStatusSent = AtomicBoolean(false)
        val executor: ExecutorService = Executors.newSingleThreadExecutor()
        @Volatile var future: Future<*>? = null
        @Volatile var stoppedByTimeout = false
        @Volatile var publicationCommitted = false
        @Volatile var publishedUri: Uri? = null
        @Volatile var exportStartedElapsed = 0L
        @Volatile var lastProgressAt = 0L
        @Volatile var workerStarted = false
        @Volatile var workerExited = false
        @Volatile var publicationInProgress = false
        @Volatile var lastReport: ExportReport? = null
    }

    @Volatile private var activeRun: ExportRun? = null
    private var nextRunId = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> {
                synchronized(exportLock) {
                    val run = activeRun
                    if (run != null) {
                        run.serviceStartId = startId
                        if (!run.publicationCommitted && !run.publicationInProgress) run.cancelled.set(true)
                        if (!run.publicationCommitted && !run.publicationInProgress && !run.terminalStatusSent.get() &&
                            run.cancellingStatusSent.compareAndSet(false, true)
                        ) {
                            sendStatus(STATE_CANCELLING, 0, 0, "Ləğv edilir…", null)
                        }
                    } else {
                        Log.i("HTML2MP4", "ACTION_CANCEL ignored: no export is active")
                        stopSelf(startId)
                    }
                }
            }
            ACTION_START -> {
                val run = synchronized(exportLock) {
                    val current = activeRun
                    if (current != null || isExporting) {
                        current?.serviceStartId = startId
                        null
                    } else {
                        ExportRun(++nextRunId, startId).also {
                            activeRun = it
                            isExporting = true
                        }
                    }
                }
                if (run != null) {
                    // Config parsing (including canonical-file checks) and channel creation
                    // intentionally happen after the exportLock has been released.
                    startExport(intent, run)
                } else {
                    Log.w("HTML2MP4", "ACTION_START ignored: an export is already running")
                }
            }
            else -> synchronized(exportLock) {
                if (activeRun == null && !isExporting) {
                    stopSelf(startId)
                } else {
                    Log.w("HTML2MP4", "Unknown service action ignored while an export remains active.")
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun startExport(intent: Intent, run: ExportRun) {
        run.exportStartedElapsed = SystemClock.elapsedRealtime()
        try {
            createChannel()
            startAsForeground(buildNotification("İxrac hazırlanır", 0))
        } catch (error: Throwable) {
            Log.e("HTML2MP4", "Foreground export notification could not be promoted.", error)
            sendTerminalStatus(
                run, STATE_FAILED, 0, 0,
                error.message ?: "Foreground ixrac xidməti başlatmaq mümkün olmadı.", null
            )
            finishRun(run)
            return
        }

        val config = runCatching {
            ExportConfig.fromIntent(intent, filesDir).validated(filesDir)
        }.getOrElse {
            sendTerminalStatus(run, STATE_FAILED, 0, 0, it.message ?: "Parametrlər düzgün deyil.", null)
            updateNotification(it.message ?: "İxrac parametrləri düzgün deyil", null, finished = true)
            finishRun(run)
            return
        }

        try {
            run.future = run.executor.submit {
                val mayStart = synchronized(exportLock) {
                    if (run.workerExited) false else {
                        run.workerStarted = true
                        true
                    }
                }
                if (!mayStart) return@submit
                try {
                    if (run.cancelled.get()) throw CancellationException("İxrac ləğv edildi.")
                    val report = OfflineExportEngine(
                        applicationContext,
                        { run.cancelled.get() || Thread.currentThread().isInterrupted },
                        { completed, total, detail ->
                            val percent = if (total > 0) {
                                (completed * 100 / total).coerceIn(0, 100)
                            } else 0
                            val elapsed = SystemClock.elapsedRealtime() - run.exportStartedElapsed
                            val eta = if (completed > 0 && total > completed) {
                                elapsed * (total - completed) / completed
                            } else -1L
                            val now = SystemClock.elapsedRealtime()
                            if (now - run.lastProgressAt >= 500L) {
                                val shouldNotify = synchronized(exportLock) {
                                    val accepted = activeRun?.runId == run.runId && !run.terminalStatusSent.get()
                                    if (accepted) sendStatus(STATE_PROGRESS, completed, total, detail, null, elapsed, eta)
                                    run.lastProgressAt = now
                                    accepted && !run.stoppedByTimeout
                                }
                                if (shouldNotify) updateNotification(detail, percent)
                            }
                        }
                    ,
                        publishGuard = { uri, makeVisible ->
                            val mayPublish = synchronized(exportLock) {
                                val accepted = activeRun?.runId == run.runId &&
                                    !run.cancelled.get() && !run.terminalStatusSent.get() &&
                                    !run.publicationCommitted && !run.publicationInProgress
                                if (accepted) run.publicationInProgress = true
                                accepted
                            }
                            if (!mayPublish) false else {
                                try {
                                    val published = makeVisible() == 1
                                    synchronized(exportLock) {
                                        run.publicationInProgress = false
                                        if (published) {
                                            run.publicationCommitted = true
                                            run.publishedUri = uri
                                        }
                                    }
                                    published
                                } catch (error: Throwable) {
                                    synchronized(exportLock) { run.publicationInProgress = false }
                                    throw error
                                }
                            }
                        }
                    ).export(config)
                    run.lastReport = report

                    if (sendTerminalStatus(
                            run, STATE_DONE, report.frames, report.targetFrames,
                            report.toDisplayText(), report.uri.toString()
                        )
                    ) {
                            updateNotification("İxrac tamamlandı", null, finished = true)
                    }
                } catch (_: CancellationException) {
                    if (sendTerminalStatus(
                            run, STATE_CANCELLED, 0, 0,
                            "İxrac ləğv edildi. Natamam MP4 silindi.", null
                        )
                    ) {
                        updateNotification("İxrac ləğv edildi", null, finished = true)
                    }
                } catch (error: Throwable) {
                    if (sendTerminalStatus(
                            run, STATE_FAILED, 0, 0,
                            error.message ?: error.javaClass.simpleName, null
                        )
                    ) {
                        updateNotification("İxrac xətası", null, finished = true)
                    }
                } finally {
                    run.workerExited = true
                    finishRun(run)
                }
            }
        } catch (error: Throwable) {
            Log.e("HTML2MP4", "Export worker could not be scheduled.", error)
            sendTerminalStatus(
                run, STATE_FAILED, 0, 0,
                error.message ?: error.javaClass.simpleName, null
            )
            updateNotification("İxrac işçisi başladılmadı", null, finished = true)
            finishRun(run)
        }
    }

    private fun sendTerminalStatus(
        run: ExportRun,
        state: String,
        completed: Int,
        total: Int,
        message: String,
        uri: String?
    ): Boolean = synchronized(exportLock) {
        if (activeRun?.runId != run.runId ||
            !run.terminalStatusSent.compareAndSet(false, true)
        ) return@synchronized false
        sendStatus(state, completed, total, message, uri)
        true
    }

    private fun finishRun(run: ExportRun) {
        val shouldStop = synchronized(exportLock) {
            if (!run.workerStarted) run.workerExited = true
            if (!run.workerExited) return
            if (activeRun?.runId == run.runId) {
                activeRun = null
                isExporting = false
                true
            } else false
        }
        run.executor.shutdown()
        if (shouldStop) {
            if (!run.stoppedByTimeout) {
                stopForeground(if (run.terminalStatusSent.get()) STOP_FOREGROUND_DETACH else STOP_FOREGROUND_REMOVE)
            }
            stopSelf(run.serviceStartId)
        }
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

    private fun buildNotification(
        text: String,
        progress: Int? = null,
        finished: Boolean = false
    ): Notification {
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.html2mp4_notification)
            .setContentTitle("HTML2MP4")
            .setContentText(text)
            .setContentIntent(
                PendingIntent.getActivity(
                    this, 2,
                    Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
            .setOngoing(!finished)
            .setOnlyAlertOnce(true)

        if (finished) {
            builder.setProgress(0, 0, false)
        } else {
            builder.setProgress(100, progress ?: 0, progress == null)
            builder.addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "Ləğv et",
                PendingIntent.getService(
                    this, 1,
                    Intent(this, ExportService::class.java).setAction(ACTION_CANCEL),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
        }
        return builder.build()
    }

    private fun updateNotification(text: String, progress: Int?, finished: Boolean = false) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        runCatching {
            manager.notify(NOTIFICATION_ID, buildNotification(text, progress, finished))
        }.onFailure {
            Log.w("HTML2MP4", "Export notification could not be updated.", it)
        }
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
        val editor = getSharedPreferences("lgmp_tiktok_prefs_v2", MODE_PRIVATE).edit()
            .putString("export_state", state)
            .putInt("export_completed", completed)
            .putInt("export_total", total)
            .putString("export_message", message)
            .putLong("export_elapsed", elapsedMs)
            .putLong("export_eta", etaMs)
        if (uri != null) {
            editor.putString("export_uri", uri)
            if (state == STATE_DONE) {
                editor.putString("report:" + uri, message)
                    .putString("latestReport", message)
            }
        }
        editor.apply()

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
        var timedOutRun: ExportRun? = null
        var notificationText = "İxrac vaxt limiti ilə dayandırıldı"
        var notificationProgress: Int? = null
        synchronized(exportLock) {
            val run = activeRun
            if (run != null) {
                timedOutRun = run
                run.stoppedByTimeout = true
                when {
                    run.publicationCommitted -> {
                        val report = run.lastReport
                        if (report != null) {
                            sendTerminalStatus(
                                run, STATE_DONE, report.frames, report.targetFrames,
                                report.toDisplayText(), report.uri.toString()
                            )
                            notificationText = "İxrac tamamlandı"
                            notificationProgress = 100
                        } else {
                            // The MediaStore row is committed; let the worker finish constructing
                            // its real report rather than replacing it with a generic timeout result.
                            notificationText = "İxrac tamamlandı — hesabat hazırlanır"
                            notificationProgress = 100
                        }
                    }
                    run.publicationInProgress -> {
                        notificationText = "Nəticə yayımlanması tamamlanır"
                    }
                    else -> {
                        run.cancelled.set(true)
                        run.future?.cancel(true)
                        if (!run.workerStarted) run.workerExited = true
                        sendTerminalStatus(
                            run, STATE_FAILED, 0, 0,
                            "Android ixrac üçün vaxt limitini tətbiq etdi; natamam fayllar təmizlənəcək.",
                            null
                        )
                    }
                }
            }
        }
        timedOutRun?.takeIf { it.workerExited }?.let(::finishRun)
        updateNotification(notificationText, notificationProgress, finished = true)
        stopForeground(STOP_FOREGROUND_DETACH)
        stopSelf(timedOutRun?.serviceStartId ?: startId)
    }

    override fun onDestroy() {
        val run = synchronized(exportLock) {
            activeRun?.also { run ->
                run.stoppedByTimeout = true
                if (!run.publicationCommitted && !run.publicationInProgress) {
                    run.cancelled.set(true)
                    run.future?.cancel(true)
                    sendTerminalStatus(
                        run, STATE_CANCELLED, 0, 0,
                        "İxrac xidməti dayandırıldı; yarımçıq nəticə saxlanılmadı.",
                        null
                    )
                }
                if (!run.workerStarted) run.workerExited = true
                // A committed/in-flight publication must not be interrupted by service teardown.
                if (run.publicationCommitted || run.publicationInProgress) {
                    run.executor.shutdown()
                } else {
                    run.executor.shutdownNow()
                }
            }
        }
        run?.takeIf { it.workerExited }?.let(::finishRun)
        if (run != null) {
            Log.i("HTML2MP4", "Export service destroyed; worker cancellation requested; active state retained until cleanup exits.")
        }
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
