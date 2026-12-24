package com.misterdownloadmanager.android

import android.annotation.SuppressLint
import android.app.Activity
import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import java.io.File
import java.lang.ref.WeakReference
import java.security.KeyStore
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

object Platform {
    private lateinit var app: Context
    private var activity = WeakReference<Activity>(null)
    private val clips = AtomicLong()
    private var listening = false
    private var withScreen = false

    fun ready(): Boolean = ::app.isInitialized && (withScreen || true)

    fun init(activity: Activity) {
        this.activity = WeakReference(activity)
        withScreen = true
        init(activity.applicationContext)
    }

    fun initLightweight(context: Context) {
        app = context.applicationContext
    }

    fun init(context: Context) {
        app = context.applicationContext
        Transfers.channels(app)
        if (!listening) {
            runCatching {
                app.getSystemService(ClipboardManager::class.java)
                    ?.addPrimaryClipChangedListener { clips.incrementAndGet() }
                listening = true
            }
        }
    }

    private fun clipboard(op: String, text: String?): String {
        val board = app.getSystemService(ClipboardManager::class.java) ?: return "err:no clipboard"
        return when (op) {
            "get" -> board.primaryClip?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)?.coerceToText(app)?.toString()
                ?.let { "ok:$it" } ?: "none"
            "set" -> {
                board.setPrimaryClip(ClipData.newPlainText(app.getString(R.string.app_name), text.orEmpty()))
                "ok:"
            }
            "changes" -> "ok:${clips.get()}"
            else -> "err:unknown clipboard op $op"
        }
    }

    fun call(what: String, a: String?, b: String?, c: String?, d: String?): String? = try {
        when (what) {
            "keychain" -> keychain(a.orEmpty(), b.orEmpty(), c.orEmpty(), d)
            "wakeAt" -> "ok:" + Alarms.wakeAt(app, a, b, c)
            "dueEnd" -> {
                Alarms.dueEnd(app)
                "ok:"
            }
            "exactAlarms" -> "ok:" + if (Alarms.exactAllowed(app)) "1" else "0"
            "exactAlarmsAsk" -> if (Alarms.ask(activity.get() ?: app)) "ok:" else "err:no settings page"
            "keepAwake" -> if (Locks.hold(app, a)) {
                if (a != null) Transfers.start(app, a) else Transfers.stop(app)
                "ok:"
            } else {
                "err:the locks were refused"
            }
            "clipboard" -> clipboard(a.orEmpty(), b)
            "pick" -> activity.get()?.let { Picker.pick(it, a.orEmpty(), b) }?.let { "ok:$it" } ?: "none"
            "notifyState" -> "ok:" + Notify.state(app)
            "online" -> "ok:" + if (Notify.online(app)) "1" else "0"
            "metered" -> "ok:" + Notify.metered(app)
            "shareText" -> {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, a.orEmpty())
                val chooser = Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                (activity.get() ?: app).startActivity(chooser)
                "ok:"
            }
            "open" -> {
                Opener.open(activity.get() ?: app, a.orEmpty(), b.orEmpty())
                "ok:"
            }
            "version" -> app.packageManager.getPackageInfo(app.packageName, 0).versionName?.let { "ok:$it" } ?: "none"
            "versionCode" -> "ok:" + androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(app.packageManager.getPackageInfo(app.packageName, 0))
            "browser" -> Browser.call(activity.get() ?: app, a.orEmpty(), b, c)
            "exit" -> {
                Notices.clearRunning(app)
                Transfers.stop(app)
                Process.killProcess(Process.myPid())
                "ok:"
            }
            else -> "err:unknown call $what"
        }
    } catch (e: Exception) {
        Log.w("vdm", "platform $what", e)
        "err:${e.message ?: e.javaClass.simpleName}"
    }

    private fun keychain(op: String, service: String, account: String, secret: String?): String {
        val secrets = Secrets(app)
        return when (op) {
            "probe" -> "none"
            "read" -> secrets.read(service, account)?.let { "ok:$it" } ?: "none"
            "write" -> {
                secrets.write(service, account, secret.orEmpty())
                "ok:"
            }
            "delete" -> {
                secrets.delete(service, account)
                "ok:"
            }
            "list" -> "ok:" + secrets.list(service).joinToString("\n")
            else -> "err:unknown keychain op $op"
        }
    }
}

class Secrets(context: Context) {
    private val prefs = context.getSharedPreferences("mdm-secrets", Context.MODE_PRIVATE)

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    private fun name(service: String, account: String) = "$service\u0000$account"

    fun read(service: String, account: String): String? {
        val stored = prefs.getString(name(service, account), null) ?: return null
        val bytes = Base64.decode(stored, Base64.NO_WRAP)
        if (bytes.size < IV) return null
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, IV))
        return String(cipher.doFinal(bytes, IV, bytes.size - IV), Charsets.UTF_8)
    }

    fun write(service: String, account: String, secret: String) {
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val sealed = cipher.iv + cipher.doFinal(secret.toByteArray(Charsets.UTF_8))
        prefs.edit().putString(name(service, account), Base64.encodeToString(sealed, Base64.NO_WRAP)).apply()
    }

    fun delete(service: String, account: String) {
        prefs.edit().remove(name(service, account)).apply()
    }

    fun list(service: String): List<String> =
        prefs.all.keys.filter { it.startsWith("$service\u0000") }.map { it.substringAfter('\u0000') }

    private companion object {
        const val ALIAS = "mdm-secrets"
        const val TRANSFORM = "AES/GCM/NoPadding"
        const val IV = 12
    }
}

object Locks {
    private const val WAKE_TIMEOUT_MS = 15 * 60_000L
    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null
    private var multicast: WifiManager.MulticastLock? = null

    @Synchronized
    fun hold(context: Context, reason: String?): Boolean {
        if (reason == null) {
            runCatching { wake?.takeIf { it.isHeld }?.release() }
            runCatching { wifi?.takeIf { it.isHeld }?.release() }
            runCatching { multicast?.takeIf { it.isHeld }?.release() }
            wake = null
            wifi = null
            multicast = null
            return true
        }
        runCatching {
            val lock = wake ?: context.getSystemService(PowerManager::class.java)
                ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "vdm:downloads")
                ?.apply { setReferenceCounted(false) }
                ?.also { wake = it }
            lock?.acquire(WAKE_TIMEOUT_MS)
        }
        runCatching {
            val wm = context.getSystemService(WifiManager::class.java)
            if (wifi == null && wm != null) {
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    @Suppress("DEPRECATION")
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifi = wm.createWifiLock(mode, "vdm:downloads")
                    .apply {
                        setReferenceCounted(false)
                        acquire()
                    }
            }
        }
        return true
    }

    @Synchronized
    fun renewIfHeld() {
        runCatching {
            wake?.takeIf { it.isHeld }?.acquire(WAKE_TIMEOUT_MS)
        }
    }
}

object BatteryHelper {
    fun isIgnoringOptimizations(context: Context): Boolean {
        val pm = context.getSystemService(PowerManager::class.java) ?: return true
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    @SuppressLint("BatteryLife")
    fun createRequestIgnoreIntent(context: Context): Intent {
        val direct = Intent(
            android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:${context.packageName}"),
        )
        if (direct.resolveActivity(context.packageManager) != null) return direct
        return Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
    }
}

object Opener {
    fun viewIntent(context: Context, target: String): Intent? = try {
        if (target.startsWith("content://")) {
            val uri = Uri.parse(target)
            val resolvedType = context.contentResolver.getType(uri) ?: "video/*"
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, resolvedType)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        } else {
            val file = File(target)
            val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
            val ext = file.extension.lowercase()
            val type = when (ext) {
                "apk" -> "application/vnd.android.package-archive"
                "ts", "m2ts" -> "video/mp2t"
                "mkv" -> "video/x-matroska"
                "mp4", "m4v" -> "video/mp4"
                "part" -> "video/*"
                else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
            }
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, type)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    } catch (_: Throwable) {
        null
    }

    enum class InstallApkResult { LAUNCHED, NEEDS_PERMISSION, MISSING_FILE }

    fun installApk(context: Context, target: String): InstallApkResult {
        val uri = try {
            if (target.startsWith("content://")) {
                Uri.parse(target)
            } else {
                val file = File(target)
                if (!file.exists()) return InstallApkResult.MISSING_FILE
                FileProvider.getUriForFile(context, context.packageName + ".files", file)
            }
        } catch (_: Throwable) {
            return InstallApkResult.MISSING_FILE
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            val settingsIntent = Intent(
                android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}"),
            ).apply {
                if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { context.startActivity(settingsIntent) }
            return InstallApkResult.NEEDS_PERMISSION
        }

        val installIntent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        return if (runCatching { context.startActivity(installIntent) }.isSuccess) {
            InstallApkResult.LAUNCHED
        } else {
            InstallApkResult.MISSING_FILE
        }
    }

    fun open(context: Context, kind: String, target: String) {
        val intent = when (kind) {
            "url" -> Uri.parse(target).takeIf { it.scheme == "http" || it.scheme == "https" }
                ?.let { Intent(Intent.ACTION_VIEW, it).addCategory(Intent.CATEGORY_BROWSABLE) }
                ?: throw IllegalArgumentException("not a web page")
            "folder" -> folderIntent(target) ?: Intent(DownloadManager.ACTION_VIEW_DOWNLOADS)
            "open-by-default" -> if (Build.VERSION.SDK_INT >= 31) {
                Intent(android.provider.Settings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS, Uri.parse("package:${context.packageName}"))
            } else {
                Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
            }
            "notifications" -> Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)
            "view", "chooser" -> {
                val view = viewIntent(context, target)
                    ?: throw IllegalStateException("no app on this phone opens it")
                if (kind == "chooser") Intent.createChooser(view, null) else view
            }
            "share" -> {
                val view = viewIntent(context, target)
                    ?: throw IllegalStateException("no app on this phone opens it")
                val send = Intent(Intent.ACTION_SEND)
                    .setType(view.type)
                    .putExtra(Intent.EXTRA_STREAM, view.data)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                Intent.createChooser(send, null)
            }
            else -> throw IllegalArgumentException("unknown kind $kind")
        }
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
        } catch (e: Exception) {
            if (e !is ActivityNotFoundException && e !is SecurityException) throw e
            if (kind == "folder" && intent.action == Intent.ACTION_VIEW) {
                val downloads = Intent(DownloadManager.ACTION_VIEW_DOWNLOADS)
                if (context !is Activity) downloads.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(downloads)
                return
            }
            throw IllegalStateException("no app on this phone opens it")
        }
    }

    @Suppress("DEPRECATION")
    private fun folderIntent(path: String): Intent? {
        if (path.startsWith("content://")) {
            return Intent(DownloadManager.ACTION_VIEW_DOWNLOADS)
        }
        val root = android.os.Environment.getExternalStorageDirectory().path
        if (path.isEmpty() || !path.startsWith(root)) return null
        val targetFile = File(path)
        val dirPath = if (targetFile.isFile || targetFile.extension.isNotEmpty()) {
            targetFile.parent ?: path
        } else {
            path
        }
        val inside = dirPath.removePrefix(root).trim('/')
        val uri = android.provider.DocumentsContract.buildDocumentUri(
            "com.android.externalstorage.documents", "primary:$inside",
        )
        return Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, android.provider.DocumentsContract.Document.MIME_TYPE_DIR)
    }
}

object Notify {
    private const val PREFS = "notify"

    fun state(context: Context): String {
        val enabled = androidx.core.app.NotificationManagerCompat.from(context).areNotificationsEnabled()
        if (enabled) return "on"
        val asked = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("asked", false)
        return if (Build.VERSION.SDK_INT >= 33 && !asked) "ask" else "off"
    }

    fun markAsked(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("asked", true).apply()
    }

    fun metered(context: Context): String = try {
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
        val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
        if (cm == null || caps == null) {
            ""
        } else {
            val wifi = caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET)
            val metered = !wifi || cm.isActiveNetworkMetered
            (if (metered) "1" else "0") + "," + (if (wifi) "wifi" else "mobile")
        }
    } catch (e: Exception) {
        ""
    }

    fun online(context: Context): Boolean = try {
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
        val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
        caps?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    } catch (e: Exception) {
        true
    }
}
