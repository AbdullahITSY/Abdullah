package com.misterdownloadmanager.android

import android.net.Uri
import android.util.Log
import com.misterdownloadmanager.android.data.ContainerFormat
import com.misterdownloadmanager.android.data.StreamKind
import com.misterdownloadmanager.android.engine.DownloadManagerCore
import com.misterdownloadmanager.android.engine.HttpHeaderClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

/**
 * Pure Kotlin implementation of MDM's browser bridge, replacing Rust JNI (`libmdm.so`):
 * - Translations & theme look tokens for [Browser] / [BrowserActivity]
 * - Search engines list
 * - Full-edition video & direct download capture (no Play-edition YouTube restrictions)
 * - Real EasyList & EasyPrivacy downloader, parser, blocker, and cosmetic CSS injector
 */
object BrowserNative {
    private const val TAG = "vdm-browser-native"
    private val bridgeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var noticeMessage: String? = null

    private const val PREFIX_BLOOM_MASK = 0xFFFF // 65,536 bits = 8 KB
    private val EMPTY_BLOOM = IntArray(0)

    internal data class RulesSnapshot(
        val blockDomains: Set<String> = emptySet(),
        val exceptionDomains: Set<String> = emptySet(),
        val blockSubstringsByPrefix: Map<Long, List<String>> = emptyMap(),
        val prefixBloom: IntArray = EMPTY_BLOOM,
        val cosmeticGlobal: Set<String> = emptySet(),
        val cosmeticByDomain: Map<String, List<String>> = emptyMap(),
        val ruleCount: Int = 0,
    )

    @Volatile
    private var rulesSnapshot = RulesSnapshot()

    private fun pack3(c0: Char, c1: Char, c2: Char): Long =
        (c0.code.toLong() shl 32) or (c1.code.toLong() shl 16) or c2.code.toLong()

    private fun bloomSlot(key: Long): Int =
        ((key xor (key ushr 16) xor (key ushr 32)) and PREFIX_BLOOM_MASK.toLong()).toInt()

    internal fun setRulesSnapshotForTest(
        blockDomains: Set<String> = emptySet(),
        exceptionDomains: Set<String> = emptySet(),
        blockSubstrings: List<String> = emptyList(),
        cosmeticGlobal: Set<String> = emptySet(),
        cosmeticByDomain: Map<String, List<String>> = emptyMap(),
    ) {
        val (index, bloom) = buildPrefixIndex(blockSubstrings)
        rulesSnapshot = RulesSnapshot(
            blockDomains = blockDomains,
            exceptionDomains = exceptionDomains,
            blockSubstringsByPrefix = index,
            prefixBloom = bloom,
            cosmeticGlobal = cosmeticGlobal,
            cosmeticByDomain = cosmeticByDomain,
            ruleCount = blockDomains.size + exceptionDomains.size + blockSubstrings.size + cosmeticGlobal.size,
        )
    }

    private fun buildPrefixIndex(substrings: List<String>): Pair<Map<Long, List<String>>, IntArray> {
        if (substrings.isEmpty()) return emptyMap<Long, List<String>>() to EMPTY_BLOOM
        val buckets = HashMap<Long, MutableList<String>>()
        val bloom = IntArray((PREFIX_BLOOM_MASK + 1) ushr 5)
        for (raw in substrings) {
            val s = raw.lowercase(Locale.US)
            if (s.length >= 3) {
                val key = pack3(s[0], s[1], s[2])
                buckets.getOrPut(key) { ArrayList() }.add(s)
                val slot = bloomSlot(key)
                bloom[slot ushr 5] = bloom[slot ushr 5] or (1 shl (slot and 31))
            }
        }
        return buckets to bloom
    }

    fun postNotice(message: String) {
        noticeMessage = message
    }

    fun nativeTexts(): String {
        val ctx = runCatching { Browser.context }.getOrNull()
        val appLocale = androidx.appcompat.app.AppCompatDelegate.getApplicationLocales()[0]
        val activeLocale = appLocale ?: Locale.getDefault()
        val isArabic = activeLocale.language.equals("ar", ignoreCase = true)
        val look = ctx?.let {
            val prefs = it.getSharedPreferences("vdm_ui_cache", android.content.Context.MODE_PRIVATE)
            prefs.getString("theme_mode", "system")
        } ?: "system"

        val obj = JSONObject()
        obj.put("__look", look)
        obj.put("__rtl", isArabic)
        obj.put("__lang", activeLocale.toLanguageTag())

        if (isArabic) {
            obj.put("Search or type an address", "ابحث أو اكتب عنواناً")
            obj.put("Connection is secure", "الاتصال آمن")
            obj.put("Connection is not secure", "الاتصال غير آمن")
            obj.put("Back", "رجوع")
            obj.put("Forward", "أمام")
            obj.put("Reload", "إعادة تحميل")
            obj.put("Stop", "إيقاف")
            obj.put("Previous", "السابق")
            obj.put("Next", "التالي")
            obj.put("Close", "إغلاق")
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
            obj.put("Private tabs closed", "تم إغلاق الألسنة الخاصة")
            obj.put("Close all", "إغلاق الكل")
            obj.put("Close tab", "إغلاق اللسان")
            obj.put("No tabs", "لا توجد ألسنة")
            obj.put("No pages yet", "لا توجد صفحات بعد")
            obj.put("Private", "خاص")
            obj.put("Grid", "شبكة")
            obj.put("List", "قائمة")
            obj.put("Cancel", "إلغاء")
            obj.put("OK", "موافق")
            obj.put("Cleared", "تم المسح")
            obj.put("View", "عرض")
            obj.put("Browser settings", "إعدادات المتصفح")
            obj.put("Block ads and trackers", "حظر الإعلانات والمتتبعات")
            obj.put("With the EasyList and EasyPrivacy lists. Each site's shield turns it off for that site.", "باستخدام قوائم EasyList وEasyPrivacy. يمكنك تعطيله لكل موقع عبر الدرع.")
            obj.put("Ad blocking starts once its lists have downloaded.", "يبدأ حظر الإعلانات بعد تنزيل قوائم الحظر.")
            obj.put("Updating…", "جاري التحديث…")
            obj.put("The block lists couldn't be downloaded. They are tried again later.", "تعذّر تنزيل قوائم الحظر. ستتم إعادة المحاولة لاحقاً.")
            obj.put("Updated {when}, {n} rules", "تم التحديث {when}، {n} قاعدة")
            obj.put("Not downloaded yet", "لم يتم التنزيل بعد")
            obj.put("Update block lists", "تحديث قوائم الحظر")
            obj.put("Update now", "تحديث الآن")
            obj.put("Search engine", "محرك البحث")
            obj.put("Home page", "الصفحة الرئيسية")
            obj.put("The search engine's page", "صفحة محرك البحث")
            obj.put("An address", "عنوان مخصص")
            obj.put("Clear history", "مسح السجل")
            obj.put("Clear cookies and site data", "مسح ملفات الارتباط وبيانات المواقع")
            obj.put("Signs you out of sites, and forgets the history and the open tabs' pages.", "يُسجّل خروجك من المواقع ويمسح السجل وصفحات الألسنة المفتوحة.")
            obj.put("The block lists are EasyList and EasyPrivacy (easylist.to), downloaded by VDM.", "قوائم الحظر هي EasyList وEasyPrivacy من easylist.to، يقوم VDM بتنزيلها.")
            obj.put("{n} blocked", "{n} محظور")
            obj.put("Shield up: {n} blocked on this page", "الدرع مفعّل: تم حظر {n} في هذه الصفحة")
            obj.put("Ad blocking starts soon", "سيبدأ حظر الإعلانات قريباً")
            obj.put("Shield down for this site", "الدرع معطّل لهذا الموقع")
            obj.put("Ad blocking is off in Settings.", "حظر الإعلانات معطّل في الإعدادات.")
            obj.put("Block ads and trackers on this site", "حظر الإعلانات والمتتبعات في هذا الموقع")
            obj.put("Lists not downloaded yet", "لم تُنزّل القوائم بعد")
            obj.put("Ads and trackers blocked: {ads}", "الإعلانات والمتتبعات المحظورة: {ads}")
            obj.put("Requests on this page: {n}", "الطلبات في هذه الصفحة: {n}")
            obj.put("Private tab: what you see here isn't kept in the history, and its cookies are forgotten when the last private tab closes.", "لسان خاص: ما تتصفحه هنا لا يُحفظ في السجل، وتُمسح ملفات الارتباط عند إغلاق آخر لسان خاص.")
            obj.put("Open in new tab", "فتح في لسان جديد")
            obj.put("Open in private tab", "فتح في لسان خاص")
            obj.put("Copy link", "نسخ الرابط")
            obj.put("Share link", "مشاركة الرابط")
            obj.put("Download link", "تنزيل الرابط")
            obj.put("Download image", "تنزيل الصورة")
            obj.put("Download this file", "تنزيل هذا الملف")
            obj.put("More qualities and formats", "المزيد من الجودات والصيغ")
            obj.put("Downloading {name}", "جاري تنزيل {name}")
            obj.put("Try again", "إعادة المحاولة")
            obj.put("Certificate", "الشهادة")
            obj.put("Connection", "الاتصال")
            obj.put("Checking…", "جاري الفحص…")
            obj.put("Certificate chain", "سلسلة الشهادات")
            obj.put("Unknown", "غير معروف")
            obj.put("Issued to", "صادرة إلى")
            obj.put("Issued by", "صادرة عن")
            obj.put("Valid from", "صالحة من")
            obj.put("Website blocked by VDM protection", "تم حظر الموقع بواسطة حماية VDM")
            obj.put("SafeSearch & adult protection", "البحث الآمن والحماية من المحتوى غير اللائق")
            obj.put("Always active across all sites and searches", "مفعّلة دائماً على جميع المواقع وعمليات البحث")
            obj.put("Valid until", "صالحة حتى")
            obj.put("SHA-256 fingerprint", "بصمة SHA-256")
            obj.put("Certificates: {n}", "الشهادات: {n}")
            obj.put("The chain couldn't be read.", "تعذّرت قراءة سلسلة الشهادات.")
            obj.put("This site's certificate isn't valid. The page wasn't loaded.", "شهادة هذا الموقع غير صالحة. لم يتم تحميل الصفحة.")
            obj.put("What you send and see here is encrypted on its way to and from this site.", "ما ترسله وتراه هنا مشفّر أثناء انتقاله من الموقع وإليه.")
            obj.put("What you send and see here can be read or changed on its way: don't type a password or a card number on this site.", "ما ترسله وتراه هنا قد يُقرأ أو يُغيّر أثناء النقل: لا تكتب كلمة مرور أو رقم بطاقة في هذا الموقع.")
            obj.put("The certificate has expired.", "انتهت صلاحية الشهادة.")
            obj.put("The certificate isn't valid yet.", "الشهادة ليست صالحة بعد.")
            obj.put("The certificate's dates aren't valid.", "تواريخ الشهادة غير صالحة.")
            obj.put("The certificate is for another site.", "الشهادة تابعة لموقع آخر.")
            obj.put("The certificate isn't from an authority this phone trusts.", "الشهادة ليست من جهة يثق بها هذا الهاتف.")
            obj.put("The certificate isn't valid.", "الشهادة غير صالحة.")
            obj.put("Website blocked by VDM protection", "تم حظر الموقع بواسطة حماية VDM")
            obj.put("SafeSearch & adult protection", "البحث الآمن وحماية المحتوى")
            obj.put("Always active across all sites and searches", "مفعّل دائماً في جميع المواقع ونتائج البحث")
        }
        return obj.toString()
    }

    fun nativeEngines(): String {
        val arr = JSONArray()
        arr.put(
            JSONObject()
                .put("id", "duckduckgo")
                .put("name", "DuckDuckGo")
                .put("search", "https://duckduckgo.com/?q={q}&kp=1")
                .put("home", "https://duckduckgo.com/?kp=1")
        )
        arr.put(
            JSONObject()
                .put("id", "google")
                .put("name", "Google")
                .put("search", "https://www.google.com/search?q={q}&safe=active")
                .put("home", "https://www.google.com/?safe=active")
        )
        arr.put(
            JSONObject()
                .put("id", "bing")
                .put("name", "Bing")
                .put("search", "https://www.bing.com/search?q={q}&adlt=strict")
                .put("home", "https://www.bing.com/?adlt=strict")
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
                .put("search", "https://www.qwant.com/?q={q}&s=2")
                .put("home", "https://www.qwant.com/?s=2")
        )
        return arr.toString()
    }

    fun nativeRefused(url: String): String? =
        if (AdultContentBlocker.isBlocked(url)) Browser.tr("Website blocked by VDM protection") else null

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
            val page = obj.optString("page").takeIf { it.isNotBlank() && it != "null" }
            if (AdultContentBlocker.isBlocked(url) || AdultContentBlocker.isBlocked(page)) {
                return Browser.tr("Website blocked by VDM protection")
            }
            val name = obj.optString("name").takeIf { it.isNotBlank() && it != "null" }
            val mime = obj.optString("mime").takeIf { it.isNotBlank() && it != "null" }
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
                bridgeScope.launch {
                    runCatching {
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
                    }.onFailure { err ->
                        Log.e(TAG, "Async nativeDownload enqueue failed", err)
                        noticeMessage = err.message ?: "Unable to queue download"
                    }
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
            if (AdultContentBlocker.isBlocked(target) || AdultContentBlocker.isBlocked(page)) {
                return Browser.tr("Website blocked by VDM protection")
            }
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
            if (parsed.streamKind == StreamKind.YTDLP) {
                VdmEventBus.pendingAnalysis.value = parsed
            } else {
                VdmEventBus.pendingCapture.value = parsed
            }
            VdmEventBus.requestedTab.value = "downloads"
            null
        } catch (t: Throwable) {
            Log.e(TAG, "nativeVideo failed", t)
            t.message ?: "Unable to open video capture"
        }
    }

    fun nativeAddLink(url: String) {
        if (AdultContentBlocker.isBlocked(url)) {
            noticeMessage = Browser.tr("Website blocked by VDM protection")
            return
        }
        val parsed = IntentCaptureParser.parseFields(
            url = url,
            preferredContainer = ContainerFormat.MP4,
            hasExplicitDownloadExtras = true,
        )
        if (parsed.streamKind == StreamKind.YTDLP) {
            VdmEventBus.pendingAnalysis.value = parsed
        } else {
            VdmEventBus.pendingCapture.value = parsed
        }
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
        if (rulesSnapshot.ruleCount > 0 && rebuild == 0) return 0

        val newDomains = HashSet<String>()
        val newExceptions = HashSet<String>()
        val newSubs = ArrayList<String>()
        val newGlobalCss = HashSet<String>()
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

        val (prefixIndex, prefixBloom) = buildPrefixIndex(newSubs)
        rulesSnapshot = RulesSnapshot(
            blockDomains = newDomains,
            exceptionDomains = newExceptions,
            blockSubstringsByPrefix = prefixIndex,
            prefixBloom = prefixBloom,
            cosmeticGlobal = newGlobalCss,
            cosmeticByDomain = newDomainCss,
            ruleCount = count,
        )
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
        if (AdultContentBlocker.isBlocked(url) || AdultContentBlocker.isBlocked(source)) return 1
        if (mainFrame != 0) return 0
        val reqUri = runCatching { Uri.parse(url) }.getOrNull() ?: return 0
        val reqHost = reqUri.host?.lowercase() ?: return 0
        val srcHost = if (source.isNotBlank()) runCatching { Uri.parse(source).host?.lowercase() }.getOrNull() else null
        if (srcHost != null && (reqHost == srcHost || reqHost.endsWith(".$srcHost"))) {
            return 0
        }
        val snap = rulesSnapshot
        if (matchesDomainHierarchy(reqHost, snap.exceptionDomains)) return 0
        if (matchesDomainHierarchy(reqHost, snap.blockDomains)) return 1

        val buckets = snap.blockSubstringsByPrefix
        val bloom = snap.prefixBloom
        if (buckets.isNotEmpty() && bloom.isNotEmpty()) {
            val lower = url.lowercase(Locale.US)
            val maxStart = lower.length - 6
            var i = 0
            while (i <= maxStart) {
                val key = pack3(lower[i], lower[i + 1], lower[i + 2])
                val slot = bloomSlot(key)
                if ((bloom[slot ushr 5] and (1 shl (slot and 31))) != 0) {
                    val list = buckets[key]
                    if (list != null) {
                        for (sub in list) {
                            if (lower.startsWith(sub, i)) return 1
                        }
                    }
                }
                i++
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
        val snap = rulesSnapshot
        val host = runCatching { Uri.parse(url).host?.lowercase() }.getOrNull().orEmpty()
        val selectors = ArrayList<String>()
        if (host.isNotEmpty()) {
            snap.cosmeticByDomain[host]?.let { selectors.addAll(it) }
            var idx = host.indexOf('.')
            while (idx >= 0 && idx + 1 < host.length) {
                snap.cosmeticByDomain[host.substring(idx + 1)]?.let { selectors.addAll(it) }
                idx = host.indexOf('.', idx + 1)
            }
        }
        val css = if (selectors.isNotEmpty()) {
            selectors.take(250).joinToString(", ") + " { display: none !important; }"
        } else {
            ""
        }
        return JSONObject()
            .put("css", css)
            .put("generic", snap.cosmeticGlobal.isNotEmpty())
            .put("exceptions", JSONArray())
            .toString()
    }

    fun nativeHidden(classes: String, ids: String, exceptions: String): String {
        val global = rulesSnapshot.cosmeticGlobal
        if (global.isEmpty()) return ""
        val exSet = exceptions.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toHashSet()
        val matched = ArrayList<String>()
        for (raw in classes.lineSequence()) {
            val c = raw.trim()
            if (c.isEmpty()) continue
            val sel = ".$c"
            if (sel in global && sel !in exSet) {
                matched += sel
                if (matched.size >= 80) break
            }
        }
        if (matched.size < 80) {
            for (raw in ids.lineSequence()) {
                val id = raw.trim()
                if (id.isEmpty()) continue
                val sel = "#$id"
                if (sel in global && sel !in exSet) {
                    matched += sel
                    if (matched.size >= 80) break
                }
            }
        }
        return if (matched.isEmpty()) "" else matched.joinToString(", ") + " { display: none !important; }"
    }
}
