package com.misterdownloadmanager.android

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.util.Log
import java.io.File
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

object Picker {
    private const val REQUEST = 7301

    @Volatile
    private var answer: ArrayBlockingQueue<String>? = null

    fun pick(activity: Activity, kind: String, start: String? = null): String? {
        if (kind == "time") return time(activity, start)
        val queue = ArrayBlockingQueue<String>(1)
        answer = queue
        activity.runOnUiThread {
            val intent = if (kind == "folder") {
                Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
            } else {
                Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            }
            try {
                @Suppress("DEPRECATION")
                activity.startActivityForResult(intent, REQUEST)
            } catch (e: ActivityNotFoundException) {
                queue.offer("")
            }
        }
        val picked = queue.poll(30, TimeUnit.MINUTES).orEmpty()
        answer = null
        if (picked.isEmpty()) return null
        val uri = Uri.parse(picked)
        return if (kind == "folder") folderPath(uri) else copied(activity, uri)
    }

    private fun time(activity: Activity, start: String?): String? {
        val queue = ArrayBlockingQueue<String>(1)
        val h = start?.substringBefore(':')?.toIntOrNull() ?: 23
        val m = start?.substringAfter(':', "")?.toIntOrNull() ?: 0
        activity.runOnUiThread {
            val d = android.app.TimePickerDialog(
                activity,
                R.style.Theme_Mdm_TimePicker,
                { _, hour, minute -> queue.offer("%02d:%02d".format(hour, minute)) },
                h, m, true,
            )
            d.setOnDismissListener { queue.offer("") }
            d.show()
        }
        val picked = queue.poll(30, TimeUnit.MINUTES).orEmpty()
        return picked.ifEmpty { null }
    }

    fun result(requestCode: Int, resultCode: Int, data: Intent?): Boolean {
        if (requestCode != REQUEST) return false
        val picked = if (resultCode == Activity.RESULT_OK) data?.dataString.orEmpty() else ""
        answer?.offer(picked)
        return true
    }

    fun folderPath(tree: Uri): String? {
        if (tree.authority != "com.android.externalstorage.documents") return null
        val id = DocumentsContract.getTreeDocumentId(tree)
        val volume = id.substringBefore(':')
        val inside = id.substringAfter(':', "")
        val root = if (volume.equals("primary", ignoreCase = true)) {
            @Suppress("DEPRECATION")
            Environment.getExternalStorageDirectory()
        } else {
            File("/storage", volume)
        }
        return File(root, inside).path
    }

    private fun copied(activity: Activity, uri: Uri): String? = try {
        val name = activity.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
            ?.map { if (it == '/' || it == '\\' || it == '\u0000') '_' else it }?.joinToString("")
            ?.takeUnless { it.isBlank() || it == "." || it == ".." } ?: "picked"
        val dir = File(activity.cacheDir, "picked").apply { mkdirs() }
        val file = File(dir, name)
        if (copyAtMost(activity, uri, file, MAX_COPY)) file.path else null
    } catch (e: Exception) {
        Log.w("vdm", "picked file", e)
        null
    }

    const val MAX_COPY = 16L shl 20

    fun copyAtMost(context: Context, uri: Uri, file: File, limit: Long): Boolean {
        var total = 0L
        val fits = context.contentResolver.openInputStream(uri)?.use { input ->
            file.outputStream().use { output ->
                val buf = ByteArray(64 * 1024)
                var within = true
                while (within) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > limit) within = false else output.write(buf, 0, n)
                }
                within
            }
        } ?: false
        if (!fits || total == 0L) {
            file.delete()
            return false
        }
        return true
    }
}
