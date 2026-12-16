package com.misterdownloadmanager.android

class AppLinkBack(private val window: Long = WINDOW_MS) {
    private var pending: String? = null
    private var pendingAt = 0L
    private var arrived: Long? = null
    private var wentBack = false
    private var backFrom: String? = null

    fun navigation(url: String, gesture: Boolean, redirect: Boolean, now: Long) {
        if (gesture && !redirect) {
            pending = null
            backFrom = null
        } else {
            pending = url
            pendingAt = now
        }
    }

    fun pageStarted(url: String, now: Long) {
        arrived = if (pending == url) now else null
        if (pending == url) pending = null
        wentBack = false
    }

    fun back(host: String?, now: Long): Boolean {
        val at = if (pending != null) pendingAt else arrived
        if (wentBack || at == null || now - at > window) return false
        val h = host?.lowercase()
        if (h == null || h == backFrom) return false
        pending = null
        arrived = null
        wentBack = true
        backFrom = h
        return true
    }

    companion object {
        const val WINDOW_MS = 5_000L
    }
}
