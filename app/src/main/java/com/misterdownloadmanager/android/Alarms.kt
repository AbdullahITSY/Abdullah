package com.misterdownloadmanager.android

import android.app.Activity
import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.misterdownloadmanager.android.engine.DownloadManagerCore
import org.json.JSONObject

object Alarms {
    private const val WINDOW = 10 * 60 * 1000L
    const val ACTION_ALARM = "idm.internet.download.manager.QUEUE_ALARM"
    const val ACTION_START_QUEUE = "idm.internet.download.manager.START_QUEUE"
    const val EXTRA_QUEUE = "queue"
    private const val NOTICE_ID = 900

    private fun prefs(context: Context) = context.getSharedPreferences("alarm", Context.MODE_PRIVATE)

    private fun operation(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, 1,
        Intent(context, AlarmReceiver::class.java).setAction(ACTION_ALARM),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    fun exactAllowed(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

    fun wakeAt(context: Context, times: String?, queue: String?, words: String?): String {
        val am = context.getSystemService(AlarmManager::class.java)
        am.cancel(operation(context))
        PendingIntent.getActivity(
            context, 1, Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
        )?.let { am.cancel(it) }
        val t = parseTimes(times)
        if (t == null) {
            prefs(context).edit().clear().apply()
            dues(context).edit().clear().apply()
            return "off"
        }
        prefs(context).edit()
            .putLong("at", t.at)
            .putLong("start", t.start)
            .putString("queue", queue)
            .putString("words", words)
            .apply()
        return set(context, t.at, t.start)
    }

    private fun set(context: Context, at: Long, start: Long): String {
        val am = context.getSystemService(AlarmManager::class.java)
        val pi = operation(context)
        if (exactAllowed(context)) {
            am.setAlarmClock(AlarmManager.AlarmClockInfo(at * 1000, Notices.openApp(context)), pi)
            return "exact"
        }
        am.setWindow(AlarmManager.RTC_WAKEUP, start * 1000, WINDOW, pi)
        return "inexact"
    }

    fun hasPendingFutureAlarm(context: Context): Boolean {
        val p = prefs(context)
        val now = System.currentTimeMillis() / 1000
        return rearmPlan(p.getLong("at", 0), p.getLong("start", 0), now) != null
    }

    fun rearm(context: Context) {
        val p = prefs(context)
        val plan = rearmPlan(p.getLong("at", 0), p.getLong("start", 0), System.currentTimeMillis() / 1000)
        if (plan == null) {
            if (p.contains("at") || p.contains("start")) {
                p.edit().clear().apply()
                Log.i("vdm", "cleared stale scheduler alarm")
            }
            return
        }
        Log.i("vdm", "the Scheduler's future alarm is set again")
        set(context, plan.at, plan.start)
    }

    data class Plan(val at: Long, val start: Long)

    fun rearmPlan(at: Long, start: Long, now: Long): Plan? = when {
        at <= 0 && start <= 0 -> null
        start > now -> Plan(maxOf(at, now + 5), start)
        else -> null
    }

    fun parseTimes(times: String?): Plan? {
        val t = times?.split(',')?.mapNotNull { it.trim().toLongOrNull() } ?: return null
        return if (t.size == 2) Plan(t[0], t[1]) else null
    }

    fun wentOff(context: Context) {
        val p = prefs(context)
        val at = p.getLong("at", 0)
        val start = p.getLong("start", 0)
        val queue = p.getString("queue", "scheduled") ?: "scheduled"
        Log.i("vdm", "the Scheduler's alarm went off for queue=$queue")
        if (start > System.currentTimeMillis() / 1000 + 1) set(context, start, start)
        if (MainActivity.inFront) {
            Headless.alarm(context, queue, at, start)
            return
        }
        try {
            ContextCompat.startForegroundService(
                context, Intent(context, TransferService::class.java).setAction(ACTION_ALARM),
            )
        } catch (e: Exception) {
            Log.w("vdm", "Android doesn't let VDM start the queue in the background: a notice offers it", e)
            if (start > 0) dueNotice(context)
            Headless.alarm(context, queue, at, start)
        }
    }

    fun inService(context: Context) {
        val p = prefs(context)
        holdAwake(context, p.getLong("start", 0))
        Headless.start(context, p.getString("queue", "scheduled") ?: "scheduled", p.getLong("at", 0), p.getLong("start", 0))
    }

    private var awake: PowerManager.WakeLock? = null

    @Synchronized
    private fun holdAwake(context: Context, start: Long) {
        val now = System.currentTimeMillis() / 1000
        val secs = ((if (start > 0) start else now) - now + 30).coerceIn(30, 600)
        val lock = awake ?: context.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "vdm:queue start")
            .also {
                it.setReferenceCounted(false)
                awake = it
            }
        lock.acquire(secs * 1000)
    }

    @Synchronized
    fun letSleep() {
        awake?.takeIf { it.isHeld }?.release()
    }

    fun waitingLine(context: Context): String? {
        val p = prefs(context)
        if (p.getLong("start", 0) <= 0) return null
        return words(context).optString("waiting").takeIf { it.isNotEmpty() }
    }

    private fun words(context: Context): JSONObject = try {
        JSONObject(prefs(context).getString("words", null) ?: "{}")
    } catch (e: Exception) {
        JSONObject()
    }

    fun dueEnd(context: Context) {
        letSleep()
        if (!Transfers.wanted) context.stopService(Intent(context, TransferService::class.java))
    }

    fun dueNotice(context: Context) {
        val p = prefs(context)
        val queue = p.getString("queue", null) ?: return
        dues(context).edit().putString("queue", queue).putLong("start", p.getLong("start", 0)).commit()
        val words = words(context)
        val open = PendingIntent.getActivity(
            context, 2,
            Intent(context, MainActivity::class.java)
                .setAction(ACTION_START_QUEUE)
                .putExtra(EXTRA_QUEUE, queue)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        Transfers.channels(context)
        val notice = NotificationCompat.Builder(context, Transfers.CHANNEL_DONE)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle(words.optString("due_title").ifEmpty { context.getString(R.string.app_name) })
            .setContentText(words.optString("due_text").ifEmpty { "Tap to start scheduled queue" })
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        try {
            context.getSystemService(NotificationManager::class.java)?.notify(NOTICE_ID, notice)
        } catch (e: SecurityException) {
            Log.w("vdm", "the queue's due notice can't be shown", e)
        }
    }

    private fun dues(context: Context) = context.getSharedPreferences("alarm-due", Context.MODE_PRIVATE)

    fun dueQueue(context: Context, name: String?): Boolean {
        val d = dues(context)
        val ok = dueAccepted(name, d.getString("queue", null), d.getLong("start", 0), System.currentTimeMillis() / 1000)
        if (ok) d.edit().clear().commit()
        return ok
    }

    fun dueAccepted(name: String?, kept: String?, start: Long, now: Long): Boolean =
        name != null && name == kept && start > 0 && start <= now + 120 && now - start < 24 * 60 * 60

    fun clearNotice(context: Context) {
        context.getSystemService(NotificationManager::class.java)?.cancel(NOTICE_ID)
    }

    fun ask(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        val open = Intent(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${context.packageName}"))
        if (context !is Activity) open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(open)
            true
        } catch (e: ActivityNotFoundException) {
            false
        }
    }
}

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        when (intent.action) {
            Alarms.ACTION_ALARM -> Alarms.wentOff(app)
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED,
            -> Alarms.rearm(app)
        }
    }
}

object Headless {
    @Volatile
    var running = false
        private set

    fun start(context: Context, queueId: String, at: Long, start: Long) {
        try {
            Platform.init(context)
            running = true
            if (start > 0L) {
                DownloadManagerCore.getInstance(context).startQueue(queueId)
            } else {
                Alarms.dueEnd(context)
            }
        } catch (e: Throwable) {
            Log.e("vdm", "headless queue start failed", e)
            running = false
            if (start > 0) Alarms.dueNotice(context)
            context.stopService(Intent(context, TransferService::class.java))
        }
    }

    fun alarm(context: Context, queueId: String, at: Long, start: Long) {
        if (start > 0L) {
            DownloadManagerCore.getInstance(context).startQueue(queueId)
        }
    }
}
