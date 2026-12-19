package com.misterdownloadmanager.android.ui

import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Exact 20 jewel-tone palette copied verbatim from the unmodified `VDM.html` asset
 * (`app/src/main/assets/vdm_progress_bar/VDM.html`).
 *
 * Used exclusively for:
 *  - Static color-synced progress bars on idle/paused/queued/completed download rows
 *  - Color-synced Android download notification tint
 */
object VdmProgressPalette {
    const val ASSET_PATH = "vdm_progress_bar/VDM.html"
    const val ASSET_URL = "file:///android_asset/vdm_progress_bar/VDM.html"

    val HEX_PALETTE: List<String> = listOf(
        "#0C2EB6", //  0% (H=228.0°)
        "#0C54B9", //  5% (H=215.0°)
        "#0D7CBC", // 10% (H=202.0°)
        "#0EA4BF", // 15% (H=189.0°)
        "#0FC2B6", // 20% (H=176.0°)
        "#10C491", // 25% (H=163.0°)
        "#11C76C", // 30% (H=150.0°)
        "#12CA46", // 35% (H=137.0°)
        "#13CD1F", // 40% (H=124.0°)
        "#30CF14", // 45% (H=111.0°)
        "#59CF14", // 50% (H=98.0°)
        "#7FCD13", // 55% (H=85.0°)
        "#A5CA12", // 60% (H=72.0°)
        "#C7C411", // 65% (H=59.0°)
        "#C49A10", // 70% (H=46.0°)
        "#C2710F", // 75% (H=33.0°)
        "#BF490E", // 80% (H=20.0°)
        "#BC220D", // 85% (H=7.0°)
        "#B90C1E", // 90% (H=354.0°)
        "#B60C42", // 95% (H=341.0°)
    )

    private fun smoothstep(t: Float): Float = t * t * (3f - 2f * t)

    /** Matches `Math.min(20, Math.floor(c / 5) + 1)` from VDM.html. */
    fun stepForPercent(percent: Float): Int {
        val c = percent.coerceIn(0f, 100f)
        return minOf(20, floor(c / 5f).toInt() + 1)
    }

    /** Returns ARGB Int color blended with the exact smoothstep logic of VDM.html. */
    fun blendedColorArgb(percent: Float): Int {
        val c = percent.coerceIn(0f, 100f)
        val pos = (c / 100f) * (HEX_PALETTE.size - 1)
        val i0 = floor(pos).toInt().coerceIn(0, HEX_PALETTE.lastIndex)
        val i1 = minOf(HEX_PALETTE.lastIndex, i0 + 1)
        val t = smoothstep(pos - i0)
        val a = parseHexRgb(HEX_PALETTE[i0])
        val b = parseHexRgb(HEX_PALETTE[i1])
        val r = (a.first + (b.first - a.first) * t).roundToInt().coerceIn(0, 255)
        val g = (a.second + (b.second - a.second) * t).roundToInt().coerceIn(0, 255)
        val bl = (a.third + (b.third - a.third) * t).roundToInt().coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or bl
    }

    /** Returns uppercase `#RRGGBB` matching VDM.html's `getBlendedColor(pct).hex`. */
    fun blendedHex(percent: Float): String {
        val argb = blendedColorArgb(percent)
        return String.format(java.util.Locale.US, "#%06X", argb and 0xFFFFFF)
    }

    /** Pure Kotlin hex parser so unit tests work cleanly without Android stubs. */
    fun parseHexRgb(hex: String): Triple<Int, Int, Int> {
        val clean = hex.removePrefix("#")
        val n = clean.toInt(16)
        return Triple((n shr 16) and 0xFF, (n shr 8) and 0xFF, n and 0xFF)
    }
}
