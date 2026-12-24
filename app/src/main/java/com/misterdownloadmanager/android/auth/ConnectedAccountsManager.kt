package com.misterdownloadmanager.android.auth

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.webkit.CookieManager
import androidx.browser.customtabs.CustomTabsIntent
import com.misterdownloadmanager.android.Browser
import com.misterdownloadmanager.android.BuildConfig
import com.misterdownloadmanager.android.Motion
import com.misterdownloadmanager.android.engine.VdmLogger
import com.misterdownloadmanager.android.engine.YtDlpCookieManager
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale

enum class AccountProvider(
    val id: String,
    val displayName: String,
) {
    GOOGLE("google", "Google"),
    FACEBOOK("facebook", "Facebook"),
    INSTAGRAM("instagram", "Instagram"),
}

data class ConnectedAccountUiState(
    val provider: AccountProvider,
    val isOAuthConnected: Boolean = false,
    val hasBrowserSession: Boolean = false,
    val oauthConfiguredInSecrets: Boolean = false,
    val accountLabel: String? = null,
    val lastUpdatedMs: Long = 0L,
) {
    val isConnected: Boolean
        get() = isOAuthConnected || hasBrowserSession
}

sealed class OAuthLaunchOutcome {
    data class Launched(val provider: AccountProvider) : OAuthLaunchOutcome()
    data class NotConfigured(val provider: AccountProvider) : OAuthLaunchOutcome()
    data class Failed(val provider: AccountProvider, val reason: String) : OAuthLaunchOutcome()
}

data class OAuthRedirectResult(
    val isSuccess: Boolean,
    val provider: AccountProvider? = null,
    val authorizationCode: String? = null,
    val state: String? = null,
    val error: String? = null,
)

object ConnectedAccountsManager {
    const val REDIRECT_SCHEME = "idm.internet.download.manager"
    const val REDIRECT_HOST = "oauth2redirect"
    const val REDIRECT_URI = "$REDIRECT_SCHEME://$REDIRECT_HOST"

    private const val PREFS_NAME = "vdm_oauth_state"
    private const val KEY_PENDING_STATE = "pending_state"
    private const val KEY_PENDING_PROVIDER = "pending_provider"
    private const val KEY_PENDING_VERIFIER = "pending_verifier"

    private val GOOGLE_DOMAINS = listOf(
        "https://accounts.google.com",
        "https://www.google.com",
        "https://www.youtube.com",
        "https://m.youtube.com",
    )
    private val FACEBOOK_DOMAINS = listOf(
        "https://www.facebook.com",
        "https://m.facebook.com",
        "https://fb.com",
    )
    private val INSTAGRAM_DOMAINS = listOf(
        "https://www.instagram.com",
        "https://i.instagram.com",
        "https://instagram.com",
    )

    fun clientIdFor(provider: AccountProvider): String = when (provider) {
        AccountProvider.GOOGLE -> BuildConfig.GOOGLE_OAUTH_CLIENT_ID.trim()
        AccountProvider.FACEBOOK -> BuildConfig.FACEBOOK_APP_ID.trim()
        AccountProvider.INSTAGRAM -> BuildConfig.INSTAGRAM_APP_ID.trim()
    }

    fun isOAuthConfigured(provider: AccountProvider): Boolean =
        clientIdFor(provider).isNotBlank()

    fun loginUrlFor(provider: AccountProvider): String = when (provider) {
        AccountProvider.GOOGLE -> "https://accounts.google.com/ServiceLogin?service=youtube"
        AccountProvider.FACEBOOK -> "https://m.facebook.com/login.php"
        AccountProvider.INSTAGRAM -> "https://www.instagram.com/accounts/login/"
    }

    fun openBrowserSignIn(context: Context, provider: AccountProvider) {
        Browser.open(context, loginUrlFor(provider), Motion.PUSH)
    }

    fun launchOAuthFlow(context: Context, provider: AccountProvider): OAuthLaunchOutcome {
        val clientId = clientIdFor(provider)
        if (clientId.isBlank()) {
            return OAuthLaunchOutcome.NotConfigured(provider)
        }

        val state = generateCodeVerifier().take(32)
        val verifier = generateCodeVerifier()
        val challenge = computeS256CodeChallenge(verifier)
        val authUrl = buildAuthorizationUrl(
            provider = provider,
            clientId = clientId,
            state = state,
            codeChallenge = challenge,
        ) ?: return OAuthLaunchOutcome.NotConfigured(provider)

        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_PENDING_STATE, state)
            .putString(KEY_PENDING_PROVIDER, provider.id)
            .putString(KEY_PENDING_VERIFIER, verifier)
            .apply()

        return runCatching {
            val customTabsIntent = CustomTabsIntent.Builder()
                .setShowTitle(true)
                .build()
            customTabsIntent.launchUrl(context, Uri.parse(authUrl))
            OAuthLaunchOutcome.Launched(provider)
        }.recoverCatching {
            val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse(authUrl)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(browserIntent)
            OAuthLaunchOutcome.Launched(provider)
        }.getOrElse { err ->
            clearPendingOAuth(context)
            OAuthLaunchOutcome.Failed(provider, err.localizedMessage ?: err.message ?: "OAuth launch failed")
        }
    }

    fun isOAuthRedirectIntent(intent: Intent?): Boolean {
        val data = intent?.data ?: return false
        return data.scheme == REDIRECT_SCHEME && data.host == REDIRECT_HOST
    }

    fun handleRedirectUri(context: Context, uri: Uri): OAuthRedirectResult {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val expectedState = prefs.getString(KEY_PENDING_STATE, null)
        val pendingProviderId = prefs.getString(KEY_PENDING_PROVIDER, null)
        val expectedProvider = AccountProvider.entries.firstOrNull { it.id == pendingProviderId }
        val parsed = parseOAuthRedirect(uri.toString(), expectedState, expectedProvider)
        clearPendingOAuth(context)

        if (parsed.isSuccess && parsed.provider != null) {
            val p = parsed.provider
            val now = System.currentTimeMillis()
            prefs.edit()
                .putBoolean(oauthFlagKey(p), true)
                .putLong(oauthTimestampKey(p), now)
                .putString(oauthLabelKey(p), "OAuth verified")
                .apply()
            VdmLogger.info(context, "AUTH", "OAuth PKCE session verified for ${p.displayName}")
        } else {
            VdmLogger.warn(context, "AUTH", "OAuth callback failed: ${parsed.error ?: "unknown"}")
        }
        return parsed
    }

    fun refreshAllStatuses(
        context: Context,
        queryWebViewCookies: Boolean = true,
    ): List<ConnectedAccountUiState> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return AccountProvider.entries.map { provider ->
            val oauthConnected = prefs.getBoolean(oauthFlagKey(provider), false) &&
                isOAuthConfigured(provider)
            val browserHeader = if (queryWebViewCookies) readProviderCookieHeader(provider) else null
            val browserCookieConnected = hasAuthenticatedCookie(provider, browserHeader)
            val hasImportedYtDlpCookies = if (provider == AccountProvider.GOOGLE) {
                hasGoogleCookiesInYtDlpFile(context)
            } else {
                false
            }
            val browserConnected = browserCookieConnected || hasImportedYtDlpCookies
            val lastUpdated = prefs.getLong(oauthTimestampKey(provider), 0L)
            val label = when {
                oauthConnected && browserConnected -> "OAuth + Browser"
                oauthConnected -> prefs.getString(oauthLabelKey(provider), null) ?: "OAuth"
                browserCookieConnected -> extractSessionHint(provider, browserHeader)
                hasImportedYtDlpCookies -> "cookies.txt"
                else -> null
            }
            ConnectedAccountUiState(
                provider = provider,
                isOAuthConnected = oauthConnected,
                hasBrowserSession = browserConnected,
                oauthConfiguredInSecrets = isOAuthConfigured(provider),
                accountLabel = label,
                lastUpdatedMs = lastUpdated,
            )
        }
    }

    fun disconnect(context: Context, provider: AccountProvider) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .remove(oauthFlagKey(provider))
            .remove(oauthTimestampKey(provider))
            .remove(oauthLabelKey(provider))
            .apply()

        clearProviderWebViewCookies(provider)
        if (provider == AccountProvider.GOOGLE) {
            YtDlpCookieManager.clearCookies(context)
        }
        VdmLogger.info(context, "AUTH", "Disconnected ${provider.displayName} session cleanly")
    }

    private fun clearPendingOAuth(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .remove(KEY_PENDING_STATE)
            .remove(KEY_PENDING_PROVIDER)
            .remove(KEY_PENDING_VERIFIER)
            .apply()
    }

    private fun readProviderCookieHeader(provider: AccountProvider): String? {
        return runCatching {
            val cm = CookieManager.getInstance()
            val urls = when (provider) {
                AccountProvider.GOOGLE -> GOOGLE_DOMAINS
                AccountProvider.FACEBOOK -> FACEBOOK_DOMAINS
                AccountProvider.INSTAGRAM -> INSTAGRAM_DOMAINS
            }
            urls.mapNotNull { url -> cm.getCookie(url)?.takeIf { it.isNotBlank() } }
                .joinToString("; ")
                .ifBlank { null }
        }.getOrNull()
    }

    private fun clearProviderWebViewCookies(provider: AccountProvider) {
        runCatching {
            val cm = CookieManager.getInstance()
            val targets = when (provider) {
                AccountProvider.GOOGLE -> listOf(
                    "https://accounts.google.com" to ".google.com",
                    "https://www.google.com" to ".google.com",
                    "https://www.youtube.com" to ".youtube.com",
                    "https://m.youtube.com" to ".youtube.com",
                )
                AccountProvider.FACEBOOK -> listOf(
                    "https://www.facebook.com" to ".facebook.com",
                    "https://m.facebook.com" to ".facebook.com",
                    "https://fb.com" to ".fb.com",
                )
                AccountProvider.INSTAGRAM -> listOf(
                    "https://www.instagram.com" to ".instagram.com",
                    "https://i.instagram.com" to ".instagram.com",
                    "https://instagram.com" to ".instagram.com",
                )
            }
            targets.forEach { (url, domain) ->
                val raw = cm.getCookie(url) ?: return@forEach
                raw.split(';').forEach { part ->
                    val name = part.substringBefore('=').trim()
                    if (name.isNotBlank()) {
                        cm.setCookie(url, "$name=; Max-Age=0; Path=/; Domain=$domain")
                        cm.setCookie(url, "$name=; Max-Age=0; Path=/")
                    }
                }
            }
            cm.flush()
        }
    }

    private fun hasGoogleCookiesInYtDlpFile(context: Context): Boolean {
        val f = YtDlpCookieManager.getCookieFileIfValid(context) ?: return false
        return runCatching {
            val lines = f.readLines()
            lines.any { line ->
                val t = line.trim()
                if (t.isEmpty() || t.startsWith('#')) return@any false
                val cols = t.split('\t')
                if (cols.size < 7) return@any false
                val domain = cols[0].lowercase(Locale.US)
                val name = cols[5]
                (domain.contains("google.") || domain.contains("youtube.")) &&
                    name in GOOGLE_AUTH_COOKIE_NAMES
            }
        }.getOrDefault(false)
    }

    private fun oauthFlagKey(p: AccountProvider) = "oauth_connected_${p.id}"
    private fun oauthTimestampKey(p: AccountProvider) = "oauth_ts_${p.id}"
    private fun oauthLabelKey(p: AccountProvider) = "oauth_label_${p.id}"

    // ---------------- Pure JVM Testable Helpers ----------------

    private val GOOGLE_AUTH_COOKIE_NAMES = setOf(
        "SID", "HSID", "SSID", "APISID", "SAPISID",
        "__Secure-1PSID", "__Secure-3PSID", "LOGIN_INFO",
    )
    private val FACEBOOK_AUTH_COOKIE_NAMES = setOf("c_user", "xs", "i_user")
    private val INSTAGRAM_AUTH_COOKIE_NAMES = setOf("ds_user_id", "sessionid")

    fun generateCodeVerifier(random: SecureRandom = SecureRandom()): String {
        val bytes = ByteArray(48)
        random.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    fun computeS256CodeChallenge(verifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(verifier.toByteArray(StandardCharsets.US_ASCII))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
    }

    fun buildAuthorizationUrl(
        provider: AccountProvider,
        clientId: String,
        state: String,
        codeChallenge: String,
        redirectUri: String = REDIRECT_URI,
    ): String? {
        val cleanId = clientId.trim()
        if (cleanId.isBlank()) return null
        fun enc(v: String) = URLEncoder.encode(v, StandardCharsets.UTF_8.name())

        return when (provider) {
            AccountProvider.GOOGLE -> buildString {
                append("https://accounts.google.com/o/oauth2/v2/auth")
                append("?client_id=").append(enc(cleanId))
                append("&redirect_uri=").append(enc(redirectUri))
                append("&response_type=code")
                append("&scope=").append(enc("openid email profile"))
                append("&state=").append(enc(state))
                append("&code_challenge=").append(enc(codeChallenge))
                append("&code_challenge_method=S256")
            }
            AccountProvider.FACEBOOK -> buildString {
                append("https://www.facebook.com/v19.0/dialog/oauth")
                append("?client_id=").append(enc(cleanId))
                append("&redirect_uri=").append(enc(redirectUri))
                append("&response_type=code")
                append("&scope=").append(enc("public_profile"))
                append("&state=").append(enc(state))
                append("&code_challenge=").append(enc(codeChallenge))
                append("&code_challenge_method=S256")
            }
            AccountProvider.INSTAGRAM -> buildString {
                append("https://api.instagram.com/oauth/authorize")
                append("?client_id=").append(enc(cleanId))
                append("&redirect_uri=").append(enc(redirectUri))
                append("&response_type=code")
                append("&scope=").append(enc("user_profile,user_media"))
                append("&state=").append(enc(state))
                append("&code_challenge=").append(enc(codeChallenge))
                append("&code_challenge_method=S256")
            }
        }
    }

    fun parseOAuthRedirect(
        uriString: String,
        expectedState: String?,
        expectedProvider: AccountProvider?,
    ): OAuthRedirectResult {
        val parsed = runCatching { java.net.URI(uriString) }.getOrNull()
            ?: return OAuthRedirectResult(isSuccess = false, error = "Malformed redirect URI")
        val params = linkedMapOf<String, String>()
        parsed.rawQuery.orEmpty().split('&').forEach { pair ->
            val idx = pair.indexOf('=')
            if (idx > 0) {
                val k = java.net.URLDecoder.decode(pair.substring(0, idx), StandardCharsets.UTF_8.name())
                val v = java.net.URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8.name())
                params[k] = v
            }
        }
        val err = params["error_description"] ?: params["error"]
        if (!err.isNullOrBlank()) {
            return OAuthRedirectResult(
                isSuccess = false,
                provider = expectedProvider,
                state = params["state"],
                error = err,
            )
        }
        val returnedState = params["state"]
        if (!expectedState.isNullOrBlank() && returnedState != expectedState) {
            return OAuthRedirectResult(
                isSuccess = false,
                provider = expectedProvider,
                state = returnedState,
                error = "OAuth state mismatch",
            )
        }
        val code = params["code"]?.takeIf { it.isNotBlank() }
            ?: return OAuthRedirectResult(
                isSuccess = false,
                provider = expectedProvider,
                state = returnedState,
                error = "Authorization code missing",
            )
        return OAuthRedirectResult(
            isSuccess = true,
            provider = expectedProvider,
            authorizationCode = code,
            state = returnedState,
        )
    }

    fun hasAuthenticatedCookie(provider: AccountProvider, rawCookieHeader: String?): Boolean {
        if (rawCookieHeader.isNullOrBlank()) return false
        val requiredSet = when (provider) {
            AccountProvider.GOOGLE -> GOOGLE_AUTH_COOKIE_NAMES
            AccountProvider.FACEBOOK -> FACEBOOK_AUTH_COOKIE_NAMES
            AccountProvider.INSTAGRAM -> INSTAGRAM_AUTH_COOKIE_NAMES
        }
        val cookies = parseCookieHeader(rawCookieHeader)
        return cookies.any { (name, value) ->
            name in requiredSet && value.isNotBlank() && !value.equals("deleted", ignoreCase = true)
        }
    }

    fun extractSessionHint(provider: AccountProvider, rawCookieHeader: String?): String? {
        val cookies = parseCookieHeader(rawCookieHeader)
        val uid = when (provider) {
            AccountProvider.FACEBOOK -> cookies["c_user"] ?: cookies["i_user"]
            AccountProvider.INSTAGRAM -> cookies["ds_user_id"]
            AccountProvider.GOOGLE -> null
        }
        return if (!uid.isNullOrBlank()) "ID $uid" else null
    }

    private fun parseCookieHeader(rawCookieHeader: String?): Map<String, String> {
        if (rawCookieHeader.isNullOrBlank()) return emptyMap()
        val result = linkedMapOf<String, String>()
        rawCookieHeader.split(';').forEach { part ->
            val trimmed = part.trim()
            val eq = trimmed.indexOf('=')
            if (eq > 0) {
                val name = trimmed.substring(0, eq).trim()
                val value = trimmed.substring(eq + 1).trim()
                if (name.isNotBlank() && value.isNotBlank()) {
                    result[name] = value
                }
            }
        }
        return result
    }
}
