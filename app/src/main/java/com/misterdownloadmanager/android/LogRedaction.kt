package com.misterdownloadmanager.android

object LogRedaction {
    private val ADDRESS = Regex(
        """\b([a-zA-Z][a-zA-Z0-9+.\-]{1,15}://)(?:[^\s/?#@]*@)?([^\s/?#"'<>()\[\]]*)([^\s"'<>()\[\]]*)""",
    )
    private val MAGNET = Regex("""\bmagnet:\?[^\s"'<>]*""", RegexOption.IGNORE_CASE)
    private val SECRET = Regex(
        """(?i)\b((?:access[_-]?|refresh[_-]?|id[_-]?|auth[_-]?|api[_-]?|session[_-]?)?token|password|passwd|pwd|secret|api[_-]?key|apikey|authorization|cookie|set-cookie|session|sid|signature|sig)("?\s*[:=]\s*)("[^"]*"|'[^']*'|[^\s,;&]+)""",
    )
    private val CREDENTIALS = Regex("""(?i)\b(Bearer|Basic|Digest)\s+[A-Za-z0-9._~+/=\-]{8,}""")

    fun redact(text: String): String {
        var out = MAGNET.replace(text) { "magnet:?…" }
        out = ADDRESS.replace(out) { m ->
            val (scheme, host, rest) = m.destructured
            scheme + host + if (rest.isEmpty() || rest == "/") rest else "/…"
        }
        out = CREDENTIALS.replace(out) { m -> m.groupValues[1] + " …" }
        out = SECRET.replace(out) { m -> m.groupValues[1] + m.groupValues[2] + "…" }
        return out
    }
}
