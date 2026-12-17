package com.misterdownloadmanager.android.engine

import android.content.Context
import android.net.Uri
import android.webkit.CookieManager
import java.io.File

object YtDlpCookieManager {
    private const val PRIVATE_DIR = "private"
    private const val COOKIE_FILE_NAME = "yt_cookies.txt"

    fun cookieFile(context: Context): File {
        val dir = File(context.filesDir, PRIVATE_DIR).apply { mkdirs() }
        return File(dir, COOKIE_FILE_NAME)
    }

    fun getCookieFileIfValid(context: Context): File? {
        val f = cookieFile(context)
        return f.takeIf { it.exists() && it.length() > 16L }
    }

    fun hasCookies(context: Context): Boolean = getCookieFileIfValid(context) != null

    fun clearCookies(context: Context) {
        runCatching {
            val f = cookieFile(context)
            if (f.exists()) f.delete()
        }
    }

    fun importFromUri(context: Context, uri: Uri): Result<Int> = runCatching {
        val raw = context.contentResolver.openInputStream(uri)?.use { stream ->
            stream.bufferedReader(Charsets.UTF_8).readText()
        } ?: throw IllegalStateException("Unable to read selected cookies file")

        val normalized = normalizeNetscapeCookies(raw)
        val count = countCookieEntries(normalized)
        require(count > 0) { "No valid Netscape cookie entries found in file" }

        val target = cookieFile(context)
        target.parentFile?.mkdirs()
        target.writeText(normalized, Charsets.UTF_8)
        count
    }

    fun syncFromWebViewCookieManager(context: Context): Result<Int> = runCatching {
        val cm = CookieManager.getInstance()
        val domainCookies = linkedMapOf<String, String>()
        val targets = listOf(
            "https://www.youtube.com" to ".youtube.com",
            "https://m.youtube.com" to ".youtube.com",
            "https://youtube.com" to ".youtube.com",
            "https://accounts.google.com" to ".google.com",
            "https://www.google.com" to ".google.com",
        )
        targets.forEach { (url, domain) ->
            val raw = cm.getCookie(url)
            if (!raw.isNullOrBlank()) {
                domainCookies[domain] = if (domainCookies[domain].isNullOrBlank()) {
                    raw
                } else {
                    "${domainCookies[domain]}; $raw"
                }
            }
        }

        val netscape = buildNetscapeFromHeaderMap(domainCookies)
        val count = countCookieEntries(netscape)
        require(count > 0) { "No active YouTube/Google cookies in built-in browser yet" }
        val target = cookieFile(context)
        target.parentFile?.mkdirs()
        target.writeText(netscape, Charsets.UTF_8)
        count
    }

    fun buildNetscapeFromHeaderMap(domainToCookieHeader: Map<String, String>): String {
        val expiryEpoch = (System.currentTimeMillis() / 1000L) + 365L * 24L * 3600L
        val seen = linkedSetOf<Pair<String, String>>()
        val sb = StringBuilder("# Netscape HTTP Cookie File\n")
        domainToCookieHeader.forEach { (rawDomain, header) ->
            val domain = if (rawDomain.startsWith(".")) rawDomain else ".$rawDomain"
            header.split(';').forEach { part ->
                val trimmed = part.trim()
                val eq = trimmed.indexOf('=')
                if (eq > 0) {
                    val name = trimmed.substring(0, eq).trim()
                    val value = trimmed.substring(eq + 1).trim()
                    if (name.isNotBlank() && value.isNotBlank() && seen.add(domain to name)) {
                        sb.append(domain)
                            .append('\t')
                            .append("TRUE")
                            .append('\t')
                            .append("/")
                            .append('\t')
                            .append("TRUE")
                            .append('\t')
                            .append(expiryEpoch)
                            .append('\t')
                            .append(name)
                            .append('\t')
                            .append(value)
                            .append('\n')
                    }
                }
            }
        }
        return sb.toString()
    }

    fun normalizeNetscapeCookies(raw: String): String {
        val lines = raw.replace("\r\n", "\n").replace('\r', '\n').lines()
        val entries = lines.filter { line ->
            val t = line.trim()
            t.isNotEmpty() && !t.startsWith('#') && t.count { it == '\t' } >= 6
        }
        return buildString {
            append("# Netscape HTTP Cookie File\n")
            entries.forEach { append(it.trim()).append('\n') }
        }
    }

    fun countCookieEntries(netscapeText: String): Int =
        netscapeText.lines().count { line ->
            val t = line.trim()
            t.isNotEmpty() && !t.startsWith('#') && t.count { it == '\t' } >= 6
        }
}
