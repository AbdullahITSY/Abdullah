package com.misterdownloadmanager.android

import android.net.Uri
import android.util.Log
import com.misterdownloadmanager.android.data.ContainerFormat
import com.misterdownloadmanager.android.data.StreamKind
import com.misterdownloadmanager.android.engine.DownloadManagerCore
import com.misterdownloadmanager.android.engine.HttpHeaderClient
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Pure Kotlin implementation of MDM's browser bridge, replacing Rust JNI (`libmdm.so`):
 * - Translations & theme look tokens for [Browser] / [BrowserActivity]
 * - Search engines list
 * - Full-edition video & direct download capture (no Play-edition YouTube restrictions)
 * - Real EasyList & EasyPrivacy downloader, parser, blocker, and cosmetic CSS injector
 */
object BrowserNative {
    private const val TAG = "vdm-browser-native"

    @Volatile
    private var noticeMessage: String? = null

    private val blockDomains = ConcurrentHashMap.newKeySet<String>()
    private val exceptionDomains = ConcurrentHashMap.newKeySet<String>()
    private val blockSubstrings = ArrayList<String>()
    private val cosmeticGlobal = ArrayList<String>()
    private val cosmeticByDomain = HashMap<String, MutableList<String>>()
    private val cosmeticLock = Any()

    @Volatile
    private var compiledRuleCount = 0

    fun postNotice(message: String) {
        noticeMessage = message
    }

    fun nativeTexts(): String {
        val ctx = runCatching { Browser.context }.getOrNull()
        val lang = Locale.getDefault().language
        val isArabic = lang.equals("ar", ignoreCase = true)
        val look = ctx?.let {
            val prefs = it.getSharedPreferences("vdm_ui_cache", android.content.Context.MODE_PRIVATE)
            prefs.getString("theme_mode", "system")
        } ?: "system"

        val obj = JSONObject()
        obj.put("__look", look)
        obj.put("__rtl", isArabic)
        obj.put("__lang", Locale.getDefault().toLanguageTag())

        if (isArabic) {
            obj.put("Search or type an address", "ابحث أو اكتب عنواناً")
            obj.put("Connection is secure", "الاتصال آمن")
            obj.put("Connection is not secure", "الاتصال غير آمن")
            obj.put("Back", "رجوع")
            obj.put("Forward", "أمام")
            obj.put("Reload", "إعادة تحميل")
            obj.put("Stop", "إيقاف")
            obj.put("Tabs", "الألسنة")
            obj.put("Menu", "القائمة")
            obj.put("Downloads", "التنزيلات")
            obj.put("Browser", "المتصفح")
            obj.put("Queues", "الطوابير")
            obj.put("Settings", "الإعدادات")
            obj.put("Video found", "تم العثور على فيديو")
            obj.put("Add to VDM", "إضافة إلى VDM")
            obj.put("New tab", "لسان جديد")
            obj.put("New private tab", "لسان خاص جديد")
            obj.put("Home", "الرئيسية")
            obj.put("Share", "مشاركة")
            obj.put("Find in page", "بحث في الصفحة")
            obj.put("Desktop site", "موقع سطح المكتب")
            obj.put("Open in another app", "فتح في تطبيق آخر")
            obj.put("Copy address", "نسخ العنوان")
            obj.put("History", "السجل")
            obj.put("Close private tabs", "إغلاق الألسنة الخاصة")
            obj.put("Close all", "إغلاق الكل")
            obj.put("Private", "خاص")
            obj.put("Grid", "شبكة")
            obj.put("List", "قائمة")
            obj.put("Cancel", "إلغاء")
            obj.put("OK", "موافق")
            obj.put("View", "عرض")
            obj.put("Browser settings", "إعدادات المتصفح")
            obj.put("Block ads and trackers", "حظر الإعلانات والمتتبعات")
            obj.put("Update block lists", "تحديث قوائم الحظر")
            obj.put("Update now", "تحديث الآن")
            obj.put("Search engine", "محرك البحث")
            obj.put("Home page", "الصفحة الرئيسية")
            obj.put("Clear history", "مسح السجل")
            obj.put("Clear cookies and site data", "مسح ملفات الارتباط وبيانات المواقع")
            obj.put("Try again", "إعادة المحاولة")
        }
        return obj.toString()
    }

    fun nativeEngines(): String {
        val arr = JSONArray()
        arr.put(
            JSONObject()
                .put("id", "duckduckgo")
                .put("name", "DuckDuckGo")
                .put("search", "https://duckduckgo.com/?q={q}")
                .put("home", "https://duckduckgo.com/")
        )
        arr.put(
            JSONObject()
                .put("id", "google")
                .put("name", "Google")
                .put("search", "https://www.google.com/search?q={q}")
                .put("home", "https://www.google.com/")
        )
        arr.put(
            JSONObject()
                .put("id", "bing")
                .put("name", "Bing")
                .put("search", "https://www.bing.com/search?q={q}")
                .put("home", "https://www.bing.com/")
        )
        arr.put(
            JSONObject()
                .put("id", "startpage")
                .put("name", "Startpage")
                .put("search", "https://www.startpage.com/do/search?query={q}")
                .put("home", "https://www.startpage.com/")
        )
        arr.put(
            JSONObject()
                .put("id", "qwant")
                .put("name", "Qwant")
                .put("search", "https://www.qwant.com/?q={q}")
                .put("home", "https://www.qwant.com/")
        )
        return arr.toString()
    }

    /** Full edition: all sites and streams supported without restriction. */
    fun nativeRefused(url: String): String? = null

    fun nativeNotice(): String? {
        val msg = noticeMessage
        noticeMessage = null
        return msg
    }

    fun nativeDownload(json: String): String? {
        return try {
            val ctx = Browser.context
            val obj = JSONObject(json)
            val url = obj.optString("url").takeIf { it.isNotBlank() }
                ?: return "Missing download URL"
            val name = obj.optString("name").takeIf { it.isNotBlank() && it != "null" }
            val mime = obj.optString("mime").takeIf { it.isNotBlank() && it != "null" }
            val page = obj.optString("page").takeIf { it.isNotBlank() && it != "null" }
            val cookies = obj.optString("cookies").takeIf { it.isNotBlank() && it != "null" }
            val ua = obj.optString("user_agent").takeIf { it.isNotBlank() && it != "null" }
            val ask = obj.optBoolean("ask", false)

            val headers = linkedMapOf<String, String>()
            if (ua != null) headers["User-Agent"] = ua
            if (page != null) headers["Referer"] = page
            if (cookies != null) headers["Cookie"] = cookies

            val parsed = IntentCaptureParser.parseFields(
                url = url,
                mimeType = mime,
                extraAndroidFilename = name,
                headers = headers,
                preferredContainer = ContainerFormat.MP4,
                hasExplicitDownloadExtras = true,
            )

            if (ask) {
                VdmEventBus.pendingCapture.value = parsed
                VdmEventBus.requestedTab.value = "downloads"
                null
            } else {
                val core = DownloadManagerCore.getInstance(ctx)
                runBlocking {
                    val settings = core.settingsStore.snapshot()
                    val finalName = IntentCaptureParser.buildFinalFileName(
                        baseOrRawTitle = parsed.sanitizedBaseTitle,
                        url = parsed.url,
                        streamKind = parsed.streamKind,
                        container = settings.defaultContainer,
                        hasExplicitTitle = parsed.rawTitle != null,
                    )
                    val entity = core.repository.createDownloadFromCapture(
                        capture = parsed,
                        editedFileName = finalName,
                        containerFormat = settings.defaultContainer,
                        saveFolderUri = settings.defaultSaveFolderUri,
                        saveDisplayPath = settings.defaultSaveFolderLabel,
                        queueId = "main",
                        startPaused = false,
                    )
                    core.startOrResume(entity.id)
                }
                noticeMessage = "Downloading ${parsed.resolvedFileName}"
                null
            }
        } catch (t: Throwable) {
            Log.e(TAG, "nativeDownload failed", t)
            t.message ?: "Unable to queue download"
        }
    }

    fun nativeVideo(json: String): String? {
        return try {
            val obj = JSONObject(json)
            val stream = obj.optString("stream").takeIf { it.isNotBlank() && it != "null" }
            val page = obj.optString("page").takeIf { it.isNotBlank() && it != "null" }
            val target = stream ?: page ?: return "No video URL found"
            val title = obj.optString("title").takeIf { it.isNotBlank() && it != "null" }
            val cookies = obj.optString("cookies").takeIf { it.isNotBlank() && it != "null" }
            val ua = obj.optString("user_agent").takeIf { it.isNotBlank() && it != "null" }

            val headers = linkedMapOf<String, String>()
            if (ua != null) headers["User-Agent"] = ua
            if (page != null) headers["Referer"] = page
            if (cookies != null) headers["Cookie"] = cookies

            val kind = IntentCaptureParser.detectStreamKind(target, null)
            val parsed = IntentCaptureParser.parseFields(
                url = target,
                mimeType = if (kind == StreamKind.HLS_M3U8) "application/x-mpegURL" else null,
                extraTitle = title,
                headers = headers,
                preferredContainer = ContainerFormat.MP4,
                hasExplicitDownloadExtras = true,
            )
            VdmEventBus.pendingCapture.value = parsed
            VdmEventBus.requestedTab.value = "downloads"
            null
        } catch (t: Throwable) {
            Log.e(TAG, "nativeVideo failed", t)
            t.message ?: "Unable to open video capture"
        }
    }

    fun nativeAddLink(url: String) {
        val parsed = IntentCaptureParser.parseFields(
            url = url,
            preferredContainer = ContainerFormat.MP4,
            hasExplicitDownloadExtras = true,
        )
        VdmEventBus.pendingCapture.value = parsed
        VdmEventBus.requestedTab.value = "downloads"
    }

    fun nativeShowTab(name: String) {
        VdmEventBus.requestedTab.value = name
    }

    fun nativeFetchList(url: String, path: String): String? {
        return try {
            val outFile = File(path).apply { parentFile?.mkdirs() }
            val tmp = File("$path.part")
            val req = HttpHeaderClient.buildRequest(url, emptyMap())
            HttpHeaderClient.okHttp.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return "HTTP ${resp.code}"
                val body = resp.body ?: return "Empty response"
                body.byteStream().use { input ->
                    FileOutputStream(tmp).use { output -> input.copyTo(output) }
                }
            }
            if (tmp.length() < 64L) {
                tmp.delete()
                return "Filter list was empty"
            }
            if (outFile.exists()) outFile.delete()
            if (!tmp.renameTo(outFile)) {
                tmp.copyTo(outFile, overwrite = true)
                tmp.delete()
            }
            null
        } catch (t: Throwable) {
            t.message ?: t.javaClass.simpleName
        }
    }

    fun nativeAdblockLoad(dir: String, rebuild: Int): Int {
        val folder = File(dir)
        if (!folder.exists()) return -1
        val files = listOf(File(folder, "easylist.txt"), File(folder, "easyprivacy.txt"))
            .filter { it.exists() && it.length() > 0L }
        if (files.isEmpty()) return -1
        if (compiledRuleCount > 0 && rebuild == 0) return 0

        val newDomains = HashSet<String>()
        val newExceptions = HashSet<String>()
        val newSubs = ArrayList<String>()
        val newGlobalCss = ArrayList<String>()
        val newDomainCss = HashMap<String, MutableList<String>>()
        var count = 0

        files.forEach { file ->
            file.bufferedReader().useLines { lines ->
                for (raw in lines) {
                    val line = raw.trim()
                    if (line.isEmpty() || line.startsWith("!") || line.startsWith("[")) continue
                    count++

                    // Cosmetic rule: domains##selector
                    val cosmeticIdx = line.indexOf("##")
                    if (cosmeticIdx >= 0 && !line.contains("#@#")) {
                        val selector = line.substring(cosmeticIdx + 2).trim()
                        if (selector.isEmpty() || selector.length > 160) continue
                        val prefix = line.substring(0, cosmeticIdx).trim()
                        if (prefix.isEmpty()) {
                            if (newGlobalCss.size < 2500) newGlobalCss += selector
                        } else {
                            prefix.split(',').forEach { dom ->
                                val d = dom.trim().lowercase()
                                if (d.isNotEmpty() && !d.startsWith("~")) {
                                    newDomainCss.getOrPut(d) { ArrayList() }.add(selector)
                                }
                            }
                        }
                        continue
                    }

                    // Exception rule: @@||domain^
                    if (line.startsWith("@@||")) {
                        extractPureDomainRule(line.removePrefix("@@||"))?.let { newExceptions += it }
                        continue
                    }

                    // Network rule: ||domain.com^
                    if (line.startsWith("||")) {
                        val ruleBody = line.removePrefix("||")
                        val dom = extractPureDomainRule(ruleBody)
                        if (dom != null) {
                            newDomains += dom
                        } else if (newSubs.size < 4000) {
                            val token = ruleBody.substringBefore('$').trim('^', '*')
                            if (token.length >= 6 && !token.contains('*')) newSubs += token.lowercase()
                        }
                        continue
                    }
                }
            }
        }

        synchronized(cosmeticLock) {
            blockDomains.clear()
            blockDomains.addAll(newDomains)
            exceptionDomains.clear()
            exceptionDomains.addAll(newExceptions)
            blockSubstrings.clear()
            blockSubstrings.addAll(newSubs)
            cosmeticGlobal.clear()
            cosmeticGlobal.addAll(newGlobalCss)
            cosmeticByDomain.clear()
            cosmeticByDomain.putAll(newDomainCss)
            compiledRuleCount = count
        }
        return count
    }

    private fun extractPureDomainRule(body: String): String? {
        val cleaned = body.substringBefore('$')
        val endIdx = cleaned.indexOfAny(charArrayOf('^', '/', '*', '?'))
        val candidate = (if (endIdx >= 0) cleaned.substring(0, endIdx) else cleaned).lowercase().trim('.')
        if (candidate.isEmpty() || !candidate.contains('.')) return null
        if (candidate.any { !it.isLetterOrDigit() && it != '.' && it != '-' }) return null
        return candidate
    }

    fun nativeBlock(url: String, source: String, accept: String, mainFrame: Int): Int {
        if (mainFrame != 0) return 0
        val reqUri = runCatching { Uri.parse(url) }.getOrNull() ?: return 0
        val reqHost = reqUri.host?.lowercase() ?: return 0
        val srcHost = runCatching { Uri.parse(source).host?.lowercase() }.getOrNull()
        if (srcHost != null && (reqHost == srcHost || reqHost.endsWith(".$srcHost"))) {
            return 0
        }
        if (matchesDomainHierarchy(reqHost, exceptionDomains)) return 0
        if (matchesDomainHierarchy(reqHost, blockDomains)) return 1

        val lower = url.lowercase()
        synchronized(cosmeticLock) {
            for (sub in blockSubstrings) {
                if (lower.contains(sub)) return 1
            }
        }
        return 0
    }

    private fun matchesDomainHierarchy(host: String, set: Set<String>): Boolean {
        if (host in set) return true
        var idx = host.indexOf('.')
        while (idx >= 0 && idx + 1 < host.length) {
            val parent = host.substring(idx + 1)
            if (parent in set) return true
            idx = host.indexOf('.', idx + 1)
        }
        return false
    }

    fun nativeCosmetic(url: String): String {
        val host = runCatching { Uri.parse(url).host?.lowercase() }.getOrNull().orEmpty()
        val selectors = ArrayList<String>()
        synchronized(cosmeticLock) {
            if (host.isNotEmpty()) {
                cosmeticByDomain[host]?.let { selectors.addAll(it) }
                var idx = host.indexOf('.')
                while (idx >= 0 && idx + 1 < host.length) {
                    cosmeticByDomain[host.substring(idx + 1)]?.let { selectors.addAll(it) }
                    idx = host.indexOf('.', idx + 1)
                }
            }
        }
        val css = if (selectors.isNotEmpty()) {
            selectors.take(250).joinToString(", ") + " { display: none !important; }"
        } else {
            ""
        }
        return JSONObject()
            .put("css", css)
            .put("generic", cosmeticGlobal.isNotEmpty())
            .put("exceptions", JSONArray())
            .toString()
    }

    fun nativeHidden(classes: String, ids: String, exceptions: String): String {
        if (cosmeticGlobal.isEmpty()) return ""
        val exSet = exceptions.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toHashSet()
        val matched = ArrayList<String>()
        val classSet = classes.lineSequence().map { ".${it.trim()}" }.filter { it.length > 1 }.toHashSet()
        val idSet = ids.lineSequence().map { "#${it.trim()}" }.filter { it.length > 1 }.toHashSet()
        synchronized(cosmeticLock) {
            for (sel in cosmeticGlobal) {
                if ((sel in classSet || sel in idSet) && sel !in exSet) {
                    matched += sel
                    if (matched.size >= 80) break
                }
            }
        }
        return if (matched.isEmpty()) "" else matched.joinToString(", ") + " { display: none !important; }"
    }
}
