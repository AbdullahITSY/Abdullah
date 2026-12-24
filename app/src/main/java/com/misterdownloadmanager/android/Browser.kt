package com.misterdownloadmanager.android

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewFeature
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

object Browser {
    const val TAG = "vdm-browser"
    const val EXTRA_URL = "idm.internet.download.manager.BROWSER_URL"
    const val EXTRA_OPEN = "idm.internet.download.manager.OPEN_BROWSER"
    const val PRIVATE_PROFILE = "vdm-private"
    const val EXTRA_SHOW = "idm.internet.download.manager.BROWSER_SHOW"

    private lateinit var app: Context
    val context: Context get() = app
    private lateinit var prefs: SharedPreferences
    private val main = Handler(Looper.getMainLooper())

    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        prefs = app.getSharedPreferences("browser", Context.MODE_PRIVATE)
        siteShields = prefs.getStringSet("shieldsDown", emptySet())!!.toHashSet()
    }

    val adBlock: Boolean get() = prefs.getBoolean("adblock", true)

    @Volatile
    private var siteShields: Set<String> = emptySet()

    fun shieldUp(host: String?): Boolean = host == null || host !in siteShields

    fun setShield(host: String, up: Boolean) {
        val set = siteShields.toHashSet()
        if (up) set.remove(host) else set.add(host)
        siteShields = set
        prefs.edit().putStringSet("shieldsDown", set).apply()
    }

    fun blocking(host: String?): Boolean = adBlock && Lists.ready && shieldUp(host)

    data class Engine(val id: String, val name: String, val search: String, val home: String)

    val engines: List<Engine> by lazy {
        val out = ArrayList<Engine>()
        try {
            val a = JSONArray(BrowserNative.nativeEngines())
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                out += Engine(o.getString("id"), o.getString("name"), o.getString("search"), o.getString("home"))
            }
        } catch (e: Throwable) {
            Log.w(TAG, "the search engines", e)
        }
        if (out.isEmpty()) out += Engine("duckduckgo", "DuckDuckGo", "https://duckduckgo.com/?q={q}", "https://duckduckgo.com/")
        out
    }

    val engine: Engine
        get() = prefs.getString("search", null)?.let { id -> engines.firstOrNull { it.id == id } } ?: engines[0]

    const val START_PAGE_URL = BrowserShortcuts.START_PAGE_URL

    val home: String
        get() {
            val raw = prefs.getString("home", "").orEmpty().trim()
            if (raw.isEmpty()) return START_PAGE_URL
            return if (AdultContentBlocker.isBlocked(raw)) START_PAGE_URL else AdultContentBlocker.enforceSafeSearch(raw)
        }

    var desktopDefault: Boolean
        get() = prefs.getBoolean("desktop", false)
        set(v) = prefs.edit().putBoolean("desktop", v).apply()

    var tabLayoutGrid: Boolean
        get() = prefs.getBoolean("tabsGrid", true)
        set(v) = prefs.edit().putBoolean("tabsGrid", v).apply()

    fun get(key: String): String? = when (key) {
        "adblock" -> if (adBlock) "1" else "0"
        "search" -> engine.id
        "home" -> prefs.getString("home", "").orEmpty()
        "listsUpdated" -> prefs.getLong("listsUpdated", 0).takeIf { it > 0 }?.toString()
        "listRules" -> prefs.getInt("listRules", 0).takeIf { it > 0 }?.toString()
        "listsStatus" -> Lists.status
        else -> null
    }

    fun set(key: String, value: String) {
        when (key) {
            "adblock" -> prefs.edit().putBoolean("adblock", value == "1" || value == "true").apply()
            "search" -> if (engines.any { it.id == value }) prefs.edit().putString("search", value).apply()
            "home" -> {
                val v = value.trim()
                if (v.isEmpty() || v.startsWith("https://") || v.startsWith("http://")) {
                    prefs.edit().putString("home", v).apply()
                }
            }
            else -> throw IllegalArgumentException("unknown setting $key")
        }
        changed()
    }

    var onChange: (() -> Unit)? = null

    fun changed() = main.post { onChange?.invoke() }

    @Volatile
    var nightMode = androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        private set

    @Volatile
    private var texts: Map<String, String> = emptyMap()

    @Volatile
    var rtl = false
        private set

    @Volatile
    var locale: java.util.Locale = java.util.Locale.getDefault()
        private set

    fun loadTexts() {
        try {
            val o = JSONObject(BrowserNative.nativeTexts())
            val m = HashMap<String, String>()
            for (k in o.keys()) if (!k.startsWith("__")) m[k] = o.getString(k)
            nightMode = when (o.optString("__look")) {
                "dark" -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES
                "light" -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO
                else -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            }
            texts = m
            rtl = o.optBoolean("__rtl", false)
            o.optString("__lang").takeIf { it.isNotBlank() }?.let { locale = java.util.Locale.forLanguageTag(it) }
        } catch (e: Throwable) {
            Log.w(TAG, "the browser's words", e)
        }
    }

    fun tr(english: String): String = texts[english] ?: english

    fun tr(english: String, vararg args: Pair<String, Any>): String {
        var s = tr(english)
        for ((k, v) in args) s = s.replace("{$k}", v.toString())
        return s
    }

    fun call(context: Context, op: String, a: String?, b: String?): String = when (op) {
        "open" -> {
            open(context, a, Motion.of(b))
            "ok:"
        }
        "get" -> get(a.orEmpty())?.let { "ok:$it" } ?: "none"
        "set" -> {
            set(a.orEmpty(), b.orEmpty())
            "ok:"
        }
        "settings" -> {
            val i = Intent(context, BrowserActivity::class.java).putExtra(EXTRA_SHOW, if (a == "clear") "clear" else "settings")
            start(context, i, Motion.PUSH)
            "ok:"
        }
        "updateLists" -> {
            Lists.update(force = true)
            "ok:"
        }
        "clearData" -> {
            main.post { clearData() }
            "ok:"
        }
        "clearHistory" -> {
            History.clear()
            "ok:"
        }
        "cookies" -> CookieManager.getInstance().getCookie(a.orEmpty())?.takeIf { it.isNotBlank() }?.let { "ok:$it" } ?: "none"
        else -> "err:unknown browser call $op"
    }

    fun open(context: Context, url: String?, motion: Motion) {
        val i = Intent(context, BrowserActivity::class.java)
        if (url != null) i.putExtra(EXTRA_URL, url)
        start(context, i, motion)
    }

    var entry = Motion.SECTION
        private set

    private fun start(context: Context, i: Intent, motion: Motion) {
        if (motion != Motion.RETURN) entry = motion
        if (context !is android.app.Activity) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        main.post {
            loadTexts()
            context.startActivity(i, motion.options(context, rtl))
        }
    }

    fun clearData() {
        CookieManager.getInstance().removeAllCookies(null)
        CookieManager.getInstance().flush()
        WebStorage.getInstance().deleteAllData()
        clearPrivate()
        BrowserTabs.all().forEach { it.web?.clearCache(true) }
        WebView(app).apply {
            clearCache(true)
            destroy()
        }
        History.clear()
        File(app.filesDir, "mdm/video-sign-ins").deleteRecursively()
        changed()
    }

    fun clearPrivate() {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            try {
                val p = ProfileStore.getInstance().getOrCreateProfile(PRIVATE_PROFILE)
                p.cookieManager.removeAllCookies(null)
                p.webStorage.deleteAllData()
            } catch (e: Throwable) {
                Log.w(TAG, "the private profile", e)
            }
        }
    }

    fun host(url: String?): String? = url?.let { runCatching { Uri.parse(it).host?.lowercase() }.getOrNull() }

    object History {
        data class Entry(val url: String, val title: String, val at: Long)

        private val file by lazy { File(app.filesDir, "browser-history.json") }
        private var entries: MutableList<Entry>? = null

        @Synchronized
        fun list(): List<Entry> {
            entries?.let { return it.toList() }
            val out = ArrayList<Entry>()
            try {
                if (file.exists()) {
                    val a = JSONArray(file.readText())
                    for (i in 0 until a.length()) {
                        val o = a.getJSONObject(i)
                        out += Entry(o.getString("u"), o.optString("t"), o.optLong("a"))
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "the history", e)
            }
            entries = out
            return out.toList()
        }

        @Synchronized
        fun add(url: String, title: String) {
            if (!(url.startsWith("http://") || url.startsWith("https://"))) return
            list()
            val e = entries!!
            e.removeAll { it.url == url }
            e.add(0, Entry(url, title, System.currentTimeMillis()))
            while (e.size > 1000) e.removeAt(e.size - 1)
            save()
        }

        @Synchronized
        fun clear() {
            entries = ArrayList()
            file.delete()
            changed()
        }

        private fun save() {
            val a = JSONArray()
            for (x in entries!!) a.put(JSONObject().put("u", x.url).put("t", x.title).put("a", x.at))
            val part = File(file.path + ".part")
            part.writeText(a.toString())
            part.renameTo(file)
        }
    }

    object Lists {
        private val SOURCES = listOf(
            "easylist.txt" to "https://easylist.to/easylist/easylist.txt",
            "easyprivacy.txt" to "https://easylist.to/easylist/easyprivacy.txt",
        )
        private const val EVERY_MS = 4L * 24 * 3600 * 1000
        private const val MAX_AUTO_RETRIES = 3
        private val TRIES_MS = longArrayOf(0, 5_000, 20_000)
        private val AGAIN_MS = longArrayOf(5 * 60_000L, 15 * 60_000L, 30 * 60_000L)
        private val listExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "vdm-blocklists").apply {
                isDaemon = true
                priority = Thread.MIN_PRIORITY
            }
        }

        @Volatile
        var ready = false
            private set

        @Volatile
        var updating = false
            private set

        @Volatile
        var failed = false
            private set

        private var failures = 0
        private val busy = AtomicBoolean(false)
        private lateinit var dir: File

        val status: String
            get() = when {
                ready -> "ready"
                updating -> "updating"
                failed -> "failed"
                else -> "none"
            }

        fun start() = run(force = false)

        fun update(force: Boolean) = run(force)

        private fun run(force: Boolean) {
            if (!::dir.isInitialized) dir = File(app.filesDir, "adblock").apply { mkdirs() }
            if (force) failures = 0
            if (!busy.compareAndSet(false, true)) return
            listExecutor.execute {
                var retry = false
                try {
                    if (!ready) {
                        val rules = BrowserNative.nativeAdblockLoad(dir.path, 0)
                        if (rules >= 0) {
                            ready = true
                            if (rules > 0) prefs.edit().putInt("listRules", rules).apply()
                            changed()
                        }
                    }
                    val last = prefs.getLong("listsUpdated", 0) * 1000
                    if (force || !ready || System.currentTimeMillis() - last > EVERY_MS) {
                        updating = true
                        changed()
                        val got = SOURCES.count { (name, url) -> fetch(url, File(dir, name)) }
                        if (got > 0) {
                            val rules = BrowserNative.nativeAdblockLoad(dir.path, 1)
                            if (rules >= 0) {
                                ready = true
                                prefs.edit()
                                    .putLong("listsUpdated", System.currentTimeMillis() / 1000)
                                    .putInt("listRules", rules)
                                    .apply()
                            }
                        }
                        failed = got < SOURCES.size
                        retry = failed
                    }
                } catch (e: Throwable) {
                    Log.w(TAG, "the block lists", e)
                    failed = true
                    retry = true
                } finally {
                    updating = false
                    busy.set(false)
                    if (retry && failures < MAX_AUTO_RETRIES) {
                        val wait = AGAIN_MS[minOf(failures, AGAIN_MS.size - 1)]
                        failures++
                        main.postDelayed({ run(force = false) }, wait)
                    } else if (!retry) {
                        failures = 0
                    }
                    changed()
                }
            }
        }

        private fun fetch(url: String, to: File): Boolean {
            for ((i, wait) in TRIES_MS.withIndex()) {
                if (wait > 0) Thread.sleep(wait)
                val why = BrowserNative.nativeFetchList(url, to.path) ?: return true
                Log.w(TAG, "the block list $url (try ${i + 1} of ${TRIES_MS.size}): $why")
            }
            return false
        }
    }
}
