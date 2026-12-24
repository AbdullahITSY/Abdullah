package com.misterdownloadmanager.android

import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Mandatory, non-bypassable Built-in Browser content safety engine:
 * - Blocks adult websites, TLDs, explicit URL/path keywords, and redirect wrappers.
 * - Forces SafeSearch strict mode across supported search engines with zero opt-out.
 * - Provides search-page detection and DOM-level result filtering JS.
 */
object AdultContentBlocker {
    private val BLOCKED_TLDS = setOf("xxx", "porn", "sex", "adult", "sexcam", "webcam", "cams")

    private val BLOCKED_SECOND_LEVEL_TOKENS = setOf(
        "pornhub", "xvideos", "xvideos2", "xvideos3", "xnxx", "xnxx2", "xnxx3",
        "xhamster", "xhamsterlive", "redtube", "youporn", "tube8", "spankbang",
        "eporner", "beeg", "tnaflix", "empflix", "drtuber", "chaturbate",
        "bongacams", "stripchat", "cam4", "livejasmin", "myfreecams", "camsoda",
        "onlyfans", "fansly", "brazzers", "bangbros", "realitykings", "naughtyamerica",
        "evilangel", "kink", "rule34", "e621", "nhentai", "hanime", "hentaihaven",
        "fakku", "exhentai", "gelbooru", "danbooru", "sankakucomplex", "txxx",
        "hclips", "hdzog", "vporn", "nuvid", "motherless", "heavy-r", "efukt",
        "thisvid", "javhd", "javlibrary", "missav", "jable", "1pondo", "caribbeancom",
        "youjizz", "jizzbunker", "thumbzilla", "xtube", "fapello", "coomer",
        "literotica", "erome", "hqporner", "daftsex", "sxyprn", "ixxx", "anyporn",
        "fapvid", "sunporno", "alotporn", "porntrex", "spankwire", "keezmovies",
        "extremetube", "4tube", "pornerbros", "gotporn", "fuq", "pornmd",
        "lobstertube", "pornhd", "xozilla", "zbporn", "sexvid", "xbabe", "porn300",
        "pornone", "iceporn", "xfantazy", "voyeurhit", "hdsex", "jerkmate",
        "hentai", "porn", "xxx", "erotica", "nsfw", "camgirl", "camgirls",
    )

    private val BLOCKED_EXACT_DOMAINS = setOf(
        "pornhub.com", "xvideos.com", "xnxx.com", "xnxx.tv", "xhamster.com",
        "redtube.com", "youporn.com", "tube8.com", "spankbang.com", "eporner.com",
        "beeg.com", "tnaflix.com", "chaturbate.com", "bongacams.com", "stripchat.com",
        "livejasmin.com", "myfreecams.com", "camsoda.com", "onlyfans.com", "fansly.com",
        "brazzers.com", "bangbros.com", "realitykings.com", "naughtyamerica.com",
        "rule34.xxx", "nhentai.net", "hanime.tv", "ok.xxx", "missav.com", "jable.tv",
        "motherless.com", "youjizz.com", "hqporner.com", "porntrex.com", "fapello.com",
        "erome.com", "txxx.com", "porn.com", "sex.com",
    )

    private val EXPLICIT_HOST_LABEL_TOKENS = setOf(
        "porn", "porno", "pornhub", "xxx", "xnxx", "xvideos", "xhamster", "hentai",
        "nsfw", "camgirl", "camgirls", "sexchat", "livejasmin", "chaturbate",
        "stripchat", "bongacams", "onlyfans", "fansly", "milf", "bdsm",
        "blowjob", "handjob", "gangbang", "creampie", "deepthroat", "jerkmate",
        "fap", "redtube", "youporn", "spankbang", "brazzers", "bangbros",
    )

    private val EXPLICIT_PATH_SEGMENTS = setOf(
        "porn", "porno", "pornography", "xxx", "xnxx", "xvideos", "hentai",
        "nsfw", "nude", "nudes", "camgirls", "sex-videos", "adult-videos",
        "erotic-videos", "onlyfans", "bdsm", "hardcore-porn",
    )

    private val SEARCH_PARAM_MAP = mapOf(
        "google." to ("safe" to "active"),
        "bing.com" to ("adlt" to "strict"),
        "duckduckgo.com" to ("kp" to "1"),
        "yahoo.com" to ("vm" to "r"),
        "qwant.com" to ("s" to "2"),
        "yandex." to ("fyandex" to "1"),
        "search.brave.com" to ("safesearch" to "strict"),
        "ecosia.org" to ("safesearch" to "strict"),
        "startpage.com" to ("with_date" to "0"), // Startpage family filter cookie + marker
    )

    private val REDIRECT_PARAM_KEYS = setOf("u", "url", "q", "target", "dest", "redirect", "to", "next", "continue")

    fun isBlocked(url: String?, depth: Int = 0): Boolean {
        if (url.isNullOrBlank()) return false
        val trimmed = url.trim()
        val lower = trimmed.lowercase(Locale.US)
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false

        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return false
        val host = uri.host?.lowercase(Locale.US)?.trim('.') ?: return false
        if (host.isEmpty()) return false

        if (isBlockedHost(host)) return true

        val path = uri.path?.lowercase(Locale.US).orEmpty()
        if (!isSearchResultsPage(trimmed) && path.isNotEmpty()) {
            val segments = path.split('/', '-', '_', '.').filter { it.isNotBlank() }
            if (segments.any { it in EXPLICIT_PATH_SEGMENTS }) {
                return true
            }
        }

        if (depth < 2 && !uri.rawQuery.isNullOrBlank()) {
            for (pair in uri.rawQuery.split('&')) {
                val eq = pair.indexOf('=')
                if (eq <= 0) continue
                val key = pair.substring(0, eq).lowercase(Locale.US)
                if (key in REDIRECT_PARAM_KEYS) {
                    val decoded = runCatching {
                        URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8.name())
                    }.getOrNull()
                    if (!decoded.isNullOrBlank() &&
                        (decoded.startsWith("http://", true) || decoded.startsWith("https://", true))
                    ) {
                        if (isBlocked(decoded, depth + 1)) return true
                    }
                }
            }
        }
        return false
    }

    fun isBlockedHost(rawHost: String): Boolean {
        val host = rawHost.lowercase(Locale.US).removePrefix("www.").trim('.')
        if (host.isEmpty()) return false

        if (host in BLOCKED_EXACT_DOMAINS) return true
        if (BLOCKED_EXACT_DOMAINS.any { host.endsWith(".$it") }) return true

        val labels = host.split('.').filter { it.isNotBlank() }
        if (labels.isEmpty()) return false
        val tld = labels.last()
        if (tld in BLOCKED_TLDS) return true

        for (label in labels) {
            if (label in BLOCKED_SECOND_LEVEL_TOKENS) return true
            val subTokens = label.split('-').filter { it.isNotBlank() }
            if (subTokens.any { it in EXPLICIT_HOST_LABEL_TOKENS }) return true
        }
        return false
    }

    fun isSearchResultsPage(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return false
        val host = uri.host?.lowercase(Locale.US)?.removePrefix("www.") ?: return false
        val path = uri.path?.lowercase(Locale.US).orEmpty()
        val query = uri.rawQuery?.lowercase(Locale.US).orEmpty()
        return when {
            host == "google.com" || host.startsWith("google.") -> path.startsWith("/search") || query.contains("q=")
            host == "bing.com" || host.endsWith(".bing.com") -> path.contains("/search") || path.contains("/images") || path.contains("/videos") || query.contains("q=")
            host == "duckduckgo.com" || host.endsWith(".duckduckgo.com") -> query.contains("q=")
            host == "search.yahoo.com" || host.endsWith(".search.yahoo.com") -> true
            host == "qwant.com" || host.endsWith(".qwant.com") -> query.contains("q=")
            host == "startpage.com" || host.endsWith(".startpage.com") -> path.contains("/search") || query.contains("query=")
            host == "search.brave.com" -> query.contains("q=")
            host == "ecosia.org" || host.endsWith(".ecosia.org") -> query.contains("q=")
            host.startsWith("yandex.") -> path.contains("/search") || path.contains("/images") || query.contains("text=")
            else -> false
        }
    }

    /**
     * Enforces mandatory strict SafeSearch query parameters across major search engines.
     * Any user or page attempt to pass safe=off / kp=-2 / adlt=off / vm=p / safesearch=off is rewritten.
     */
    fun enforceSafeSearch(url: String): String {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return url
        val scheme = uri.scheme?.lowercase(Locale.US) ?: return url
        if (scheme != "http" && scheme != "https") return url
        val host = uri.host?.lowercase(Locale.US) ?: return url
        val cleanHost = host.removePrefix("www.")
        val path = uri.path.orEmpty()
        val hasSearchIntent = isSearchResultsPage(url) || !uri.rawQuery.isNullOrBlank()

        val paramPair: Pair<String, String>? = when {
            cleanHost == "google.com" || Regex("""^(images\.|encrypted\.)?google\.[a-z.]+$""").matches(cleanHost) -> {
                if (path.startsWith("/search") || path.startsWith("/imghp") || path == "/" || !uri.rawQuery.isNullOrBlank()) {
                    "safe" to "active"
                } else null
            }
            cleanHost == "bing.com" || cleanHost.endsWith(".bing.com") -> {
                if (hasSearchIntent) "adlt" to "strict" else null
            }
            cleanHost == "duckduckgo.com" || cleanHost.endsWith(".duckduckgo.com") -> {
                if (hasSearchIntent || path == "/") "kp" to "1" else null
            }
            cleanHost == "search.yahoo.com" || cleanHost.endsWith(".search.yahoo.com") -> "vm" to "r"
            cleanHost == "qwant.com" || cleanHost.endsWith(".qwant.com") -> if (hasSearchIntent) "s" to "2" else null
            cleanHost == "search.brave.com" -> if (hasSearchIntent) "safesearch" to "strict" else null
            cleanHost == "ecosia.org" || cleanHost.endsWith(".ecosia.org") -> if (hasSearchIntent) "safesearch" to "strict" else null
            cleanHost.startsWith("yandex.") -> if (hasSearchIntent) "fyandex" to "1" else null
            else -> null
        }

        if (paramPair == null) return url

        val (targetKey, targetVal) = paramPair
        val existingParams = (uri.rawQuery ?: "")
            .split('&')
            .filter { it.isNotBlank() }
            .toMutableList()

        var foundExact = false
        val updatedParams = ArrayList<String>(existingParams.size + 1)
        for (p in existingParams) {
            val eq = p.indexOf('=')
            val key = if (eq >= 0) p.substring(0, eq) else p
            if (key.equals(targetKey, ignoreCase = true)) {
                val curVal = if (eq >= 0) p.substring(eq + 1) else ""
                if (curVal == targetVal && !foundExact) {
                    foundExact = true
                    updatedParams += "$targetKey=$targetVal"
                }
            } else {
                updatedParams += p
            }
        }
        if (!foundExact) {
            updatedParams += "$targetKey=$targetVal"
        }

        val rebuilt = URI(
            uri.scheme,
            uri.rawAuthority,
            uri.rawPath,
            updatedParams.joinToString("&"),
            uri.rawFragment,
        ).toASCIIString()
        return rebuilt
    }

    /**
     * Injected DOM/URL/Alt filter JS executed on search results pages to hide explicit thumbnails or cards
     * before or during rendering.
     */
    fun buildSearchDomFilterJs(): String = """
        (function(){
          if (window.__vdmSafeDom) return;
          window.__vdmSafeDom = true;
          var badHostRx = /(^|\.)(pornhub|xvideos|xnxx|xhamster|redtube|youporn|tube8|spankbang|eporner|chaturbate|bongacams|stripchat|onlyfans|fansly|brazzers|bangbros|rule34|nhentai|hanime|missav|jable|motherless|youjizz|hqporner|erome)\b|\.(xxx|porn|sex|adult)\b/i;
          var badTextRx = /\b(porn|pornhub|xvideos|xnxx|xhamster|hentai|nsfw|onlyfans|chaturbate|stripchat|blowjob|handjob|gangbang|creampie|hardcore\s*sex|xxx\s*video)\b/i;
          var sweeps = 0, maxSweeps = 15, mo = null;
          function hideCard(el) {
            var card = el.closest('[data-ved], .g, .MjjYud, .isv-r, .b_algo, .iusc, article, [data-testid="result"], .tile--img, li');
            var target = card || el;
            target.style.setProperty('display', 'none', 'important');
            target.style.setProperty('visibility', 'hidden', 'important');
          }
          function sweep() {
            if (sweeps >= maxSweeps) { if (mo) mo.disconnect(); return; }
            sweeps++;
            var links = document.querySelectorAll('a[href]:not([data-vdm-checked])');
            for (var i = 0; i < links.length; i++) {
              var a = links[i];
              a.setAttribute('data-vdm-checked', '1');
              var href = a.href || '';
              var txt = (a.innerText || a.getAttribute('aria-label') || '');
              if (badHostRx.test(href) || badTextRx.test(txt)) {
                hideCard(a);
              }
            }
            var imgs = document.querySelectorAll('img:not([data-vdm-checked])');
            for (var j = 0; j < imgs.length; j++) {
              var im = imgs[j];
              im.setAttribute('data-vdm-checked', '1');
              var meta = (im.alt || '') + ' ' + (im.title || '') + ' ' + (im.src || '') + ' ' + (im.getAttribute('data-src') || '');
              if (badHostRx.test(meta) || badTextRx.test(meta)) {
                im.removeAttribute('src');
                im.removeAttribute('srcset');
                hideCard(im);
              }
            }
            if (sweeps >= maxSweeps && mo) mo.disconnect();
          }
          sweep();
          var timer = null;
          mo = new MutationObserver(function(){
            if (!timer && sweeps < maxSweeps) timer = setTimeout(function(){ timer = null; sweep(); }, 500);
          });
          mo.observe(document.documentElement || document.body, { childList: true, subtree: true });
        })();
    """.trimIndent()

    fun buildBlockedHtmlPage(isArabic: Boolean): String {
        val dir = if (isArabic) "rtl" else "ltr"
        val title = if (isArabic) "تم حظر الموقع" else "Website Blocked"
        val body = if (isArabic) {
            "تحظر حماية متصفح VDM المدمجة المواقع الإباحية والمحتوى غير اللائق تلقائياً وبشكل دائم."
        } else {
            "VDM Built-in Browser protection automatically and permanently blocks adult and explicit websites."
        }
        val safeBadge = if (isArabic) "البحث الآمن مفعّل دائماً" else "SafeSearch Locked Always On"
        val backLabel = if (isArabic) "العودة للصفحة الرئيسية" else "Return to Safe Home"
        return """
            <!doctype html>
            <html dir="$dir">
            <head>
              <meta charset="utf-8" />
              <meta name="viewport" content="width=device-width,initial-scale=1" />
              <title>$title</title>
              <style>
                body {
                  margin: 0; font-family: system-ui, -apple-system, sans-serif;
                  background: #0d1016; color: #f3f5f8; min-height: 100vh;
                  display: flex; align-items: center; justify-content: center; padding: 24px;
                }
                .card {
                  max-width: 420px; width: 100%; background: #161b24; border: 1px solid #262e3d;
                  border-radius: 20px; padding: 28px 24px; text-align: center;
                }
                .shield {
                  width: 56px; height: 56px; margin: 0 auto 14px; border-radius: 16px;
                  background: rgba(87, 204, 90, 0.14); color: #57cc5a;
                  display: flex; align-items: center; justify-content: center; font-size: 28px;
                }
                h1 { margin: 0 0 10px; font-size: 20px; }
                p { margin: 0 0 18px; color: #9ea8ba; font-size: 14px; line-height: 1.55; }
                .badge {
                  display: inline-block; font-size: 12px; font-weight: 600;
                  padding: 6px 12px; border-radius: 999px; background: rgba(87,204,90,0.12);
                  color: #57cc5a; border: 1px solid rgba(87,204,90,0.28); margin-bottom: 20px;
                }
                a.btn {
                  display: inline-block; text-decoration: none; background: #57cc5a; color: #0b110d;
                  font-weight: 700; font-size: 14px; padding: 12px 22px; border-radius: 999px;
                }
              </style>
            </head>
            <body>
              <div class="card">
                <div class="shield">&#x1F6E1;</div>
                <h1>$title</h1>
                <p>$body</p>
                <div class="badge">$safeBadge</div><br/>
                <a class="btn" href="https://duckduckgo.com/?kp=1">$backLabel</a>
              </div>
            </body>
            </html>
        """.trimIndent()
    }
}
