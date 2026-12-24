package com.misterdownloadmanager.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.misterdownloadmanager.android.engine.DownloadManagerCore
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicInteger

object Transfers {
    const val CHANNEL = "downloads"
    const val CHANNEL_DONE = "finished"
    const val ONGOING_ID = 1
    private const val JOB_ID = 1

    @Volatile
    var wanted = false
        private set

    @Volatile
    private var line: String? = null

    @Volatile
    private var stopLabel: String? = null

    @Volatile
    private var waits = false

    @Volatile
    private var lastProgressPermille = -1

    @Volatile
    private var lastNotificationUpdateMs = 0L

    @Volatile
    private var channelsCreated = false

    private const val PROGRESS_THROTTLE_MS = 750L
    private const val PROGRESS_THROTTLE_PERMILLE_STEP = 10 // >= 1%

    private val doneCounter = AtomicInteger(2_000_100)

    fun channels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || channelsCreated) return
        synchronized(this) {
            if (channelsCreated) return
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, context.getString(R.string.app_name), NotificationManager.IMPORTANCE_LOW),
            )
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_DONE, context.getString(R.string.channel_done), NotificationManager.IMPORTANCE_DEFAULT),
            )
            channelsCreated = true
        }
    }

    fun ensureRunning(context: Context) {
        channels(context)
        Locks.hold(context, "downloads")
        if (!wanted) {
            stopLabel = context.getString(R.string.notif_pause_all)
            start(context, context.getString(R.string.notif_downloading))
        }
    }

    fun stopRunning(context: Context) {
        Locks.hold(context, null)
        stop(context)
        Notices.clearRunning(context)
    }

    fun shouldPublishProgress(
        nowMs: Long,
        lastUpdateMs: Long,
        newPermille: Int,
        lastPermille: Int,
    ): Boolean {
        if (lastUpdateMs <= 0L) return true
        val elapsed = nowMs - lastUpdateMs
        if (elapsed >= PROGRESS_THROTTLE_MS) return true
        if (newPermille >= 0 && lastPermille >= 0 && kotlin.math.abs(newPermille - lastPermille) >= PROGRESS_THROTTLE_PERMILLE_STEP) {
            return true
        }
        if (newPermille == 1000 && lastPermille != 1000) return true
        return false
    }

    fun updateProgress(
        context: Context,
        names: List<String>,
        statusLine: String,
        permille: Int,
    ) {
        val nowMs = SystemClock.elapsedRealtime()
        if (!shouldPublishProgress(nowMs, lastNotificationUpdateMs, permille, lastProgressPermille)) {
            return
        }
        lastNotificationUpdateMs = nowMs
        lastProgressPermille = permille
        val summary = buildString {
            if (names.size == 1) {
                append(names.first())
                append(" · ")
            }
            append(statusLine)
        }
        status(context, summary, context.getString(R.string.notif_pause_all))
    }

    fun postCompletion(
        context: Context,
        fileName: String,
        success: Boolean,
        message: String? = null,
    ) {
        channels(context)
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val title = context.getString(if (success) R.string.notif_download_complete else R.string.notif_download_failed)
        val body = if (success || message.isNullOrBlank()) fileName else "$fileName — $message"
        val notice = NotificationCompat.Builder(context, CHANNEL_DONE)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle(title)
            .setContentText(body)
            .setAutoCancel(true)
            .setContentIntent(Notices.openApp(context))
            .build()
        try {
            manager.notify(doneCounter.incrementAndGet(), notice)
        } catch (se: SecurityException) {
            Log.w("vdm", "Unable to post completion notification", se)
        } catch (e: Throwable) {
            Log.w("vdm", "Completion notification failed", e)
        }
    }

    fun start(context: Context, why: String) {
        channels(context)
        if (line == null || waits) line = why
        waits = false
        wanted = true
        if (stopLabel == null) stopLabel = context.getString(R.string.notif_pause_all)
        try {
            if (TransferService.foreground) {
                runCatching {
                    context.getSystemService(NotificationManager::class.java)
                        ?.notify(ONGOING_ID, ongoing(context))
                }
                return
            }
            try {
                ContextCompat.startForegroundService(context, Intent(context, TransferService::class.java))
            } catch (fgEx: Exception) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    schedule(context)
                } else {
                    Log.w("vdm", "foreground start refused", fgEx)
                }
            }
        } catch (e: Throwable) {
            Log.w("vdm", "downloads not kept running in the background", e)
        }
    }

    fun stop(context: Context) {
        wanted = false
        line = null
        waits = false
        lastProgressPermille = -1
        lastNotificationUpdateMs = 0L
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            runCatching { TransferJob.finish() }
            runCatching { context.getSystemService(JobScheduler::class.java)?.cancel(JOB_ID) }
        }
        runCatching { context.stopService(Intent(context, TransferService::class.java)) }
    }

    fun waiting(context: Context) {
        if (wanted) return
        line = Alarms.waitingLine(context)
        waits = true
    }

    fun status(context: Context, text: String, stop: String) {
        line = text
        waits = false
        stopLabel = stop
        if (!wanted) return
        try {
            context.getSystemService(NotificationManager::class.java)
                ?.notify(ONGOING_ID, ongoing(context))
        } catch (_: SecurityException) {
        } catch (_: Throwable) {
        }
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun schedule(context: Context) {
        val jobs = context.getSystemService(JobScheduler::class.java) ?: return
        if (jobs.getPendingJob(JOB_ID) != null) return
        val job = JobInfo.Builder(JOB_ID, ComponentName(context, TransferJob::class.java))
            .setUserInitiated(true)
            .setEstimatedNetworkBytes(10_000_000L, 1_000_000L)
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .build()
        jobs.schedule(job)
    }

    fun ongoing(context: Context): Notification {
        channels(context)
        val pct = if (lastProgressPermille in 0..1000) lastProgressPermille / 10f else 0f
        val accentColor = com.misterdownloadmanager.android.ui.VdmProgressPalette.blendedColorArgb(pct)
        val builder = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle(context.getString(R.string.app_name))
            .setContentText(line ?: context.getString(R.string.app_name))
            .setColor(accentColor)
            .setColorized(false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setGroup(Notices.GROUP)
            .setGroupSummary(true)
            .setContentIntent(Notices.openApp(context))
        if (lastProgressPermille in 0..1000) {
            builder.setProgress(1000, lastProgressPermille, false)
        }
        val actionLabel = stopLabel ?: context.getString(R.string.notif_pause_all)
        builder.addAction(0, actionLabel, StopReceiver.stopAll(context))
        return builder.build()
    }
}

@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
class TransferJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        if (!Transfers.wanted) return false
        Transfers.channels(this)
        runCatching {
            setNotification(params, Transfers.ONGOING_ID, Transfers.ongoing(this), JOB_END_NOTIFICATION_POLICY_REMOVE)
        }
        running = this to params
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running = null
        return false
    }

    companion object {
        @Volatile
        private var running: Pair<TransferJob, JobParameters>? = null

        fun finish() {
            running?.let { (job, params) -> runCatching { job.jobFinished(params, false) } }
            running = null
        }
    }
}

class TransferService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Call startForeground immediately before ANY intent validation or extra work
        // to eliminate ForegroundServiceDidNotStartInTimeException on Android 12+.
        try {
            Transfers.channels(this)
            ServiceCompat.startForeground(
                this,
                Transfers.ONGOING_ID,
                Transfers.ongoing(this),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
            )
            foreground = true
        } catch (e: Throwable) {
            Log.w("vdm", "foreground refused", e)
            if (intent?.action == Alarms.ACTION_ALARM) {
                runCatching { Alarms.dueNotice(this) }
            }
            stopSelf()
            return START_NOT_STICKY
        }
        val alarm = intent?.action == Alarms.ACTION_ALARM
        if (alarm) {
            Transfers.waiting(this)
            Alarms.inService(this)
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w("vdm", "Android ended the downloads' service (its daily time for data sync is spent)")
        foreground = false
        stopSelf()
    }

    override fun onDestroy() {
        foreground = false
        Alarms.letSleep()
        super.onDestroy()
    }

    companion object {
        @Volatile
        var foreground = false
            private set
    }
}

class StopReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val core = DownloadManagerCore.getInstance(app)
        when (intent.action) {
            ACTION_STOP_ALL -> core.pauseAll()
            ACTION_STOP -> intent.getStringExtra(EXTRA_DOWNLOAD_ID)?.let { core.pause(it) }
            ACTION_RESUME -> intent.getStringExtra(EXTRA_DOWNLOAD_ID)?.let { core.startOrResume(it) }
            ACTION_CANCEL -> intent.getStringExtra(EXTRA_DOWNLOAD_ID)?.let { core.delete(it) }
        }
    }

    companion object {
        private const val ACTION_STOP_ALL = "idm.internet.download.manager.STOP_ALL"
        private const val ACTION_STOP = "idm.internet.download.manager.STOP"
        private const val ACTION_RESUME = "idm.internet.download.manager.RESUME"
        private const val ACTION_CANCEL = "idm.internet.download.manager.CANCEL"
        private const val EXTRA_DOWNLOAD_ID = "download_id"

        fun stopAll(context: Context): PendingIntent = PendingIntent.getBroadcast(
            context, 0,
            Intent(context, StopReceiver::class.java).setAction(ACTION_STOP_ALL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        fun stop(context: Context, id: String, code: Int): PendingIntent = PendingIntent.getBroadcast(
            context, code,
            Intent(context, StopReceiver::class.java).setAction(ACTION_STOP).putExtra(EXTRA_DOWNLOAD_ID, id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        fun cancel(context: Context, id: String, code: Int): PendingIntent = PendingIntent.getBroadcast(
            context, code + 500_000,
            Intent(context, StopReceiver::class.java).setAction(ACTION_CANCEL).putExtra(EXTRA_DOWNLOAD_ID, id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        fun resume(context: Context, id: String, code: Int): PendingIntent = PendingIntent.getBroadcast(
            context, code,
            Intent(context, StopReceiver::class.java).setAction(ACTION_RESUME).putExtra(EXTRA_DOWNLOAD_ID, id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}

object Notices {
    private const val BASE = 1000
    private const val END_BASE = 2_000_000
    private const val PROGRESS_EVERY_MS = 1_500L

    private fun runId(download: Long) = BASE + (download % 1_000_000).toInt()
    private fun endId(download: Long) = END_BASE + (download % 1_000_000).toInt()

    const val GROUP = "idm.internet.download.manager.DOWNLOADS"
    private const val GROUP_DONE = "idm.internet.download.manager.DONE"
    private const val DONE_SUMMARY_ID = END_BASE - 1

    private val shown = mutableSetOf<Int>()
    private val posted = mutableMapOf<Int, Long>()

    fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
        context, 0,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    @Synchronized
    fun clearRunning(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.cancel(Transfers.ONGOING_ID)
        try {
            for (n in manager.activeNotifications) {
                if (n.id >= BASE && (n.notification.flags and Notification.FLAG_ONGOING_EVENT) != 0) {
                    manager.cancel(n.id)
                }
            }
        } catch (e: Exception) {
            Log.w("vdm", "the downloads' notifications", e)
        }
        shown.clear()
        posted.clear()
    }
}
