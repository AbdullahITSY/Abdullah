package com.misterdownloadmanager.android

object AppRedirects {
    private val HOSTS = setOf("onelink.me", "app.link", "app.adjust.com")
    private val DOMAINS = listOf("onelink.me", "app.link", "test-app.link", "page.link", "adj.st", "sng.link")

    fun isRedirect(host: String?, path: String?): Boolean {
        val h = host?.lowercase()?.trimEnd('.')?.takeIf { it.isNotEmpty() } ?: return false
        if (h in HOSTS) return true
        if (DOMAINS.any { h.endsWith(".$it") }) return true
        return h == "adjust.com" && !path.isNullOrEmpty() && path.trim('/').isNotEmpty()
    }
}
