package com.misterdownloadmanager.android.engine

import android.content.Context

data class StoredHotspotCredentials(
    val ssid: String,
    val password: String,
)

object HotspotCredentialStore {
    private const val PREFS_NAME = "vdm_hotspot_prefs"
    private const val KEY_SSID = "manual_hotspot_ssid"
    private const val KEY_PASSWORD = "manual_hotspot_password"

    fun load(context: Context): StoredHotspotCredentials {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return StoredHotspotCredentials(
            ssid = prefs.getString(KEY_SSID, "") ?: "",
            password = prefs.getString(KEY_PASSWORD, "") ?: "",
        )
    }

    fun save(context: Context, ssid: String, password: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_SSID, ssid.trim())
            .putString(KEY_PASSWORD, password)
            .apply()
    }
}

object WifiQrHelper {

    /**
     * Formats an industry-standard WPA Wi-Fi QR string:
     * `WIFI:T:WPA;S:<SSID>;P:<PASSWORD>;;`
     * escaping `\`, `;`, `,`, `:`, and `"` per ZXing specification.
     */
    fun buildWifiQrPayload(ssid: String, password: String): String {
        val cleanSsid = ssid.trim()
        if (cleanSsid.isEmpty()) return ""
        val escapedSsid = escapeWifiField(cleanSsid)
        return if (password.isEmpty()) {
            "WIFI:T:nopass;S:$escapedSsid;;"
        } else {
            val escapedPassword = escapeWifiField(password)
            "WIFI:T:WPA;S:$escapedSsid;P:$escapedPassword;;"
        }
    }

    fun escapeWifiField(value: String): String {
        val sb = StringBuilder(value.length)
        for (ch in value) {
            when (ch) {
                '\\', ';', ',', ':', '"' -> {
                    sb.append('\\')
                    sb.append(ch)
                }
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }
}
