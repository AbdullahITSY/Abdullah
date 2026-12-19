package com.misterdownloadmanager.android

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.Locale
import java.util.UUID

data class BrowserShortcut(
    val id: String,
    val name: String,
    val url: String,
    val createdAtMs: Long,
)

object BrowserShortcuts {
    const val START_PAGE_URL = "vdm://home"
    const val START_PAGE_BASE_URL = "https://vdm-home.local/"
    private const val PREFS_NAME = "browser"
    private const val PREFS_KEY = "custom_shortcuts_v1"

    private val IPV4_REGEX = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")
    private val DOMAIN_REGEX = Regex("^[a-z0-9-]+(\\.[a-z0-9-]+)+$")
    private val FORBIDDEN_SCHEMES = setOf("javascript", "file", "data", "vbscript", "content", "intent", "ftp", "blob")

    /**
     * Normalizes a user-entered site URL (auto-prepending `https://` for domains or `http://` for
     * localhost/IPv4) and returns `null` if blank, unsafe, or syntactically invalid.
     */
    fun normalizeAndValidateUrl(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() || it.isISOControl() }) return null

        val hasScheme = trimmed.contains("://")
        if (!hasScheme && trimmed.contains(":")) {
            val possibleScheme = trimmed.substringBefore(':').lowercase(Locale.US)
            if (possibleScheme in FORBIDDEN_SCHEMES || possibleScheme.all { it.isLetter() }) {
                // Reject javascript:, data:, file:, etc. (allow domain:port like localhost:8080)
                val afterColon = trimmed.substringAfter(':')
                val isPort = afterColon.substringBefore('/').all { it.isDigit() } && afterColon.substringBefore('/').isNotEmpty()
                if (!isPort) return null
            }
        }

        val candidate = if (hasScheme) {
            val scheme = trimmed.substringBefore("://").lowercase(Locale.US)
            if (scheme != "http" && scheme != "https") return null
            trimmed
        } else {
            val hostPart = trimmed.substringBefore('/').substringBefore('?').substringBefore('#')
                .substringBefore(':').lowercase(Locale.US)
            val isLocal = hostPart == "localhost" || IPV4_REGEX.matches(hostPart)
            if (isLocal) "http://$trimmed" else "https://$trimmed"
        }

        return runCatching {
            val uri = URI(candidate)
            val scheme = uri.scheme?.lowercase(Locale.US) ?: return null
            if (scheme != "http" && scheme != "https") return null
            val host = uri.host?.lowercase(Locale.US) ?: return null
            if (host.isEmpty() || host.endsWith(".")) return null
            if (host != "localhost" && !IPV4_REGEX.matches(host) && !DOMAIN_REGEX.matches(host)) return null
            uri.toASCIIString()
        }.getOrNull()
    }

    fun encodeJson(items: List<BrowserShortcut>): String {
        val arr = JSONArray()
        for (item in items) {
            arr.put(
                JSONObject()
                    .put("id", item.id)
                    .put("name", item.name)
                    .put("url", item.url)
                    .put("at", item.createdAtMs),
            )
        }
        return arr.toString()
    }

    fun decodeJson(raw: String?): List<BrowserShortcut> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optString("id").trim()
                    val name = obj.optString("name").trim()
                    val url = obj.optString("url").trim()
                    val at = obj.optLong("at", 0L)
                    if (id.isNotEmpty() && name.isNotEmpty() && url.isNotEmpty()) {
                        add(BrowserShortcut(id = id, name = name, url = url, createdAtMs = at))
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    fun escapeHtml(text: String): String = buildString(text.length + 12) {
        for (ch in text) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&#39;")
                else -> append(ch)
            }
        }
    }

    private fun jsAttrEscape(text: String): String = escapeHtml(
        text.replace("\\", "\\\\").replace("'", "\\'"),
    )

    private fun accentFor(key: String): String {
        val colors = arrayOf(
            "#029751",
            "#028775",
            "#02768F",
            "#026297",
            "#024897",
            "#022C97",
            "#021797",
        )
        val idx = (key.hashCode().toLong() and 0x7FFFFFFFL) % colors.size
        return colors[idx.toInt()]
    }

    fun hostLabel(url: String): String = runCatching {
        URI(url).host?.removePrefix("www.").orEmpty()
    }.getOrDefault("")

    fun buildStartPageHtml(
        shortcuts: List<BrowserShortcut>,
        dark: Boolean,
        rtl: Boolean,
        title: String,
        searchHint: String,
        shortcutsSection: String,
        addSiteLabel: String,
    ): String {
        val bg = if (dark) "#0A0E16" else "#F4F7FC"
        val cardBg = if (dark) "#121826" else "#FFFFFF"
        val cardBorder = if (dark) "#28344E" else "#DCE3EE"
        val fieldBg = if (dark) "#182032" else "#FFFFFF"
        val ink = if (dark) "#EDF2FA" else "#111827"
        val muted = if (dark) "#9AA6BE" else "#5B6476"
        val dir = if (rtl) "rtl" else "ltr"
        val lang = if (rtl) "ar" else "en"

        val tilesHtml = buildString {
            for (sc in shortcuts) {
                val initial = sc.name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "S"
                val safeName = escapeHtml(sc.name)
                val safeHost = escapeHtml(hostLabel(sc.url))
                val safeId = jsAttrEscape(sc.id)
                val safeUrl = jsAttrEscape(sc.url)
                val badgeBg = accentFor(sc.url)
                val menuPos = if (rtl) "left:4px;" else "right:4px;"
                append(
                    """
                    <div class="tile" role="button" tabindex="0"
                         onclick="if(window.VdmStartPage)VdmStartPage.openShortcut('$safeUrl')"
                         oncontextmenu="if(window.VdmStartPage)VdmStartPage.menuShortcut('$safeId');return false;">
                      <button class="more" style="$menuPos" aria-label="Menu"
                              onclick="event.stopPropagation();if(window.VdmStartPage)VdmStartPage.menuShortcut('$safeId')">⋮</button>
                      <div class="icon" style="background:$badgeBg">$initial</div>
                      <div class="name">$safeName</div>
                      <div class="host" dir="ltr">$safeHost</div>
                    </div>
                    """.trimIndent(),
                )
            }
            val safeAdd = escapeHtml(addSiteLabel)
            append(
                """
                <div class="tile add" role="button" tabindex="0"
                     onclick="if(window.VdmStartPage)VdmStartPage.addShortcut()">
                  <div class="icon add-icon">+</div>
                  <div class="name">$safeAdd</div>
                  <div class="host">&nbsp;</div>
                </div>
                """.trimIndent(),
            )
        }

        val safeTitle = escapeHtml(title)
        val safeHint = escapeHtml(searchHint)
        val safeSection = escapeHtml(shortcutsSection)

        return """
            <!doctype html>
            <html lang="$lang" dir="$dir">
            <head>
              <meta charset="utf-8" />
              <meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no" />
              <title>$safeTitle</title>
              <style>
                *{box-sizing:border-box;-webkit-tap-highlight-color:transparent;}
                html,body{margin:0;padding:0;background:$bg;color:$ink;font-family:system-ui,-apple-system,sans-serif;min-height:100vh;}
                .wrap{max-width:680px;margin:0 auto;padding:28px 16px 40px;}
                .brand{display:flex;align-items:center;justify-content:center;gap:10px;margin-bottom:22px;}
                .brand-dot{width:14px;height:14px;border-radius:50%;background:linear-gradient(135deg,#029751,#026297,#020C97);box-shadow:0 0 14px rgba(2,151,81,.65);}
                .brand-name{font-size:24px;font-weight:800;letter-spacing:.6px;}
                .search-form{display:flex;align-items:center;background:$fieldBg;border:1px solid $cardBorder;border-radius:26px;padding:4px 8px;margin-bottom:28px;box-shadow:0 6px 22px rgba(0,0,0,.18);}
                .search-input{flex:1;background:transparent;border:none;outline:none;color:$ink;font-size:15px;padding:12px 14px;min-width:0;}
                .search-input::placeholder{color:$muted;}
                .search-btn{width:44px;height:44px;border-radius:22px;border:none;background:linear-gradient(135deg,#029751,#024897);color:#fff;font-size:18px;font-weight:700;cursor:pointer;display:flex;align-items:center;justify-content:center;}
                .section-label{font-size:12px;font-weight:700;text-transform:uppercase;letter-spacing:.8px;color:$muted;margin:0 4px 12px;}
                .grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(100px,1fr));gap:12px;}
                .tile{position:relative;background:$cardBg;border:1px solid $cardBorder;border-radius:16px;padding:14px 8px 12px;display:flex;flex-direction:column;align-items:center;text-align:center;cursor:pointer;user-select:none;min-height:112px;transition:transform .12s ease,border-color .12s ease;}
                .tile:active{transform:scale(.96);border-color:#029751;}
                .icon{width:46px;height:46px;border-radius:14px;display:flex;align-items:center;justify-content:center;color:#fff;font-weight:800;font-size:20px;margin-bottom:8px;box-shadow:0 4px 12px rgba(0,0,0,.22);}
                .add-icon{background:transparent;border:2px dashed #029751;color:#029751;font-size:24px;box-shadow:none;}
                .name{font-size:13px;font-weight:600;color:$ink;max-width:100%;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;}
                .host{font-size:11px;color:$muted;max-width:100%;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;margin-top:2px;}
                .more{position:absolute;top:2px;width:36px;height:36px;border-radius:18px;border:none;background:transparent;color:$muted;font-size:18px;line-height:1;cursor:pointer;display:flex;align-items:center;justify-content:center;}
                .more:active{background:rgba(128,128,128,.2);}
              </style>
            </head>
            <body>
              <div class="wrap">
                <div class="brand">
                  <span class="brand-dot"></span>
                  <span class="brand-name">VDM</span>
                </div>
                <form class="search-form" onsubmit="event.preventDefault();var v=document.getElementById('q').value.trim();if(v&&window.VdmStartPage)VdmStartPage.search(v);">
                  <input id="q" class="search-input" type="search" placeholder="$safeHint" autocomplete="off" />
                  <button class="search-btn" type="submit" aria-label="$safeHint">&#128269;</button>
                </form>
                <div class="section-label">$safeSection</div>
                <div class="grid">$tilesHtml</div>
              </div>
              <script>
                (function(){
                  var tiles = document.querySelectorAll('.tile:not(.add)');
                  tiles.forEach(function(el){
                    var timer = null;
                    el.addEventListener('touchstart', function(){
                      var btn = el.querySelector('.more');
                      if (!btn) return;
                      timer = setTimeout(function(){
                        btn.click();
                      }, 550);
                    }, {passive:true});
                    el.addEventListener('touchend', function(){ if(timer){clearTimeout(timer);timer=null;} }, {passive:true});
                    el.addEventListener('touchmove', function(){ if(timer){clearTimeout(timer);timer=null;} }, {passive:true});
                  });
                })();
              </script>
            </body>
            </html>
        """.trimIndent()
    }

    fun list(context: Context): List<BrowserShortcut> {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getString(PREFS_KEY, null)
        return decodeJson(raw)
    }

    private fun save(context: Context, items: List<BrowserShortcut>) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(PREFS_KEY, encodeJson(items))
            .apply()
    }

    fun add(context: Context, name: String, url: String): BrowserShortcut {
        val current = list(context).toMutableList()
        val item = BrowserShortcut(
            id = UUID.randomUUID().toString(),
            name = name.trim(),
            url = url.trim(),
            createdAtMs = System.currentTimeMillis(),
        )
        current.add(item)
        save(context, current)
        return item
    }

    fun update(context: Context, id: String, name: String, url: String): Boolean {
        val current = list(context).toMutableList()
        val idx = current.indexOfFirst { it.id == id }
        if (idx < 0) return false
        current[idx] = current[idx].copy(name = name.trim(), url = url.trim())
        save(context, current)
        return true
    }

    fun delete(context: Context, id: String): Boolean {
        val current = list(context).toMutableList()
        val removed = current.removeAll { it.id == id }
        if (removed) save(context, current)
        return removed
    }
}
