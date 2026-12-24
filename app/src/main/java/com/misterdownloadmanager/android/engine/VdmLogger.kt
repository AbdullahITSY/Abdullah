package com.misterdownloadmanager.android.engine

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.core.content.FileProvider
import com.misterdownloadmanager.android.LogRedaction
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

object VdmLogger {
    private const val MAX_BYTES = 512 * 1024L
    private const val LOG_TAG = "VDM"
    private val lock = Any()
    private val timeFormat = ThreadLocal.withInitial {
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
    }
    private val logWriter = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "vdm-logger").apply { isDaemon = true }
    }

    private val _tick = MutableStateFlow(0L)
    val tick: StateFlow<Long> = _tick.asStateFlow()

    @Volatile
    var redactTokens: Boolean = true

    private fun logDir(context: Context): File =
        File(context.filesDir, "logs").apply { mkdirs() }

    fun currentLogFile(context: Context): File =
        File(logDir(context), "vdm_events.log")

    private fun backupLogFile(context: Context): File =
        File(logDir(context), "vdm_events.log.1")

    fun lastCrashFile(context: Context): File =
        File(logDir(context), "last_crash.log")

    /** Formats a crash report with mandatory secret/cookie/token redaction (safe for unit tests). */
    fun formatRedactedCrash(
        timestamp: String,
        threadName: String,
        message: String,
        stackTrace: String,
    ): String {
        val safeMessage = LogRedaction.redact(message)
        val safeStack = LogRedaction.redact(stackTrace)
            .lineSequence()
            .take(60)
            .joinToString("\n")
        return buildString {
            append("Time: $timestamp\n")
            append("Thread: $threadName\n")
            append("Error: $safeMessage\n\n")
            if (safeStack.isNotBlank()) {
                append(safeStack)
                append('\n')
            }
        }
    }

    fun recordLastCrash(context: Context, threadName: String, error: Throwable) {
        val rawMessage = error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName
        val rawStack = Log.getStackTraceString(error).trim()
        val stamp = timeFormat.get()?.format(Date()).orEmpty()
        val payload = formatRedactedCrash(
            timestamp = stamp,
            threadName = threadName,
            message = "${error.javaClass.simpleName}: $rawMessage",
            stackTrace = rawStack,
        )
        synchronized(lock) {
            runCatching {
                lastCrashFile(context).writeText(payload, Charsets.UTF_8)
                _tick.value = System.currentTimeMillis()
            }
        }
    }

    fun readLastCrash(context: Context): String = synchronized(lock) {
        val file = lastCrashFile(context)
        if (!file.exists()) return ""
        runCatching { file.readText(Charsets.UTF_8).trim() }.getOrDefault("")
    }

    fun clearLastCrash(context: Context) = synchronized(lock) {
        runCatching { lastCrashFile(context).delete() }
        _tick.value = System.currentTimeMillis()
    }

    fun info(context: Context, tag: String, message: String) {
        append(context, "INFO", tag, message, null)
    }

    fun warn(context: Context, tag: String, message: String, error: Throwable? = null) {
        append(context, "WARN", tag, message, error)
    }

    fun error(context: Context, tag: String, message: String, error: Throwable? = null) {
        append(context, "ERROR", tag, message, error)
    }

    fun append(
        context: Context,
        level: String,
        tag: String,
        rawMessage: String,
        error: Throwable? = null,
    ) {
        val msg = if (redactTokens) LogRedaction.redact(rawMessage) else rawMessage
        val stack = error?.let {
            val rawStack = Log.getStackTraceString(it).trim()
            if (redactTokens) LogRedaction.redact(rawStack) else rawStack
        }
        val stamp = timeFormat.get()?.format(Date()).orEmpty()
        val line = buildString {
            append("$stamp [$level/$tag] $msg\n")
            if (!stack.isNullOrBlank()) {
                append(stack.lineSequence().take(18).joinToString("\n") { "    $it" })
                append('\n')
            }
        }
        when (level) {
            "ERROR" -> Log.e(LOG_TAG, "[$tag] $msg", error)
            "WARN" -> Log.w(LOG_TAG, "[$tag] $msg", error)
            else -> Log.i(LOG_TAG, "[$tag] $msg")
        }
        val appCtx = context.applicationContext ?: context
        logWriter.execute {
            synchronized(lock) {
                runCatching {
                    val active = currentLogFile(appCtx)
                    if (active.exists() && active.length() >= MAX_BYTES) {
                        val backup = backupLogFile(appCtx)
                        if (backup.exists()) backup.delete()
                        active.renameTo(backup)
                    }
                    active.appendText(line, Charsets.UTF_8)
                    _tick.value = System.currentTimeMillis()
                }
            }
        }
    }

    fun readAll(context: Context): String = synchronized(lock) {
        val backup = backupLogFile(context)
        val active = currentLogFile(context)
        buildString {
            if (backup.exists()) {
                append(runCatching { backup.readText(Charsets.UTF_8) }.getOrDefault(""))
            }
            if (active.exists()) {
                append(runCatching { active.readText(Charsets.UTF_8) }.getOrDefault(""))
            }
        }.trim()
    }

    fun clear(context: Context) = synchronized(lock) {
        runCatching { backupLogFile(context).delete() }
        runCatching { currentLogFile(context).delete() }
        _tick.value = System.currentTimeMillis()
    }

    fun exportToUri(context: Context, uri: Uri): Result<Unit> = runCatching {
        val content = readAll(context).ifBlank { "No diagnostic entries recorded yet." }
        context.contentResolver.openOutputStream(uri)?.use { out ->
            out.write(content.toByteArray(Charsets.UTF_8))
        } ?: error("Unable to open destination file")
    }

    fun createShareIntent(context: Context): Intent {
        val exportFile = File(logDir(context), "vdm_diagnostics.txt")
        val content = readAll(context).ifBlank { "No diagnostic entries recorded yet." }
        exportFile.writeText(content, Charsets.UTF_8)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", exportFile)
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, "VDM Diagnostic Logs")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return Intent.createChooser(send, null)
    }
}
