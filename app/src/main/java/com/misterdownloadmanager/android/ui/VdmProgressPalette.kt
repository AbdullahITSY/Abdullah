package com.misterdownloadmanager.android.ui

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Exact 20 jewel-tone palette, geometry constants, and pure Kotlin math helpers copied verbatim
 * from the unmodified `vdm1.html` asset (`app/src/main/assets/vdm_progress_bar/vdm1.html`).
 *
 * Used by:
 *  - Zero-WebView native Jetpack Compose Canvas progress bar (Downloads, Details, Playlists, Android Player)
 *  - Color-synced Android download notification tint
 *  - Robolectric unit tests verifying parity with `vdm1.html`
 */
object VdmProgressPalette {
    const val ASSET_PATH = "vdm_progress_bar/vdm1.html"
    const val ASSET_URL = "file:///android_asset/vdm_progress_bar/vdm1.html"
    const val INACTIVE_BAR_HEX = "#7B7B7E"

    // Exact tight bounding-box constants from vdm1.html
    const val VIEW_WIDTH = 900f
    const val BAR_H = 14f
    const val BAR_R = BAR_H / 2f              // 7f
    const val THUMB_R = 22f
    const val RING_W = 5f
    const val HALO_SPREAD = 14f
    const val BAR_TOP = 37f
    const val BAR_Y = BAR_TOP + BAR_R         // 44f
    const val VIEW_HEIGHT = BAR_Y + THUMB_R + 12f // 78f
    const val GAP_RIGHT = 13f
    const val ASPECT_RATIO = VIEW_WIDTH / VIEW_HEIGHT // 900 / 78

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

    data class HslColor(val h: Float, val s: Float, val l: Float)

    data class BlendedColor(
        val r: Float,
        val g: Float,
        val b: Float,
        val argb: Int,
        val hex: String,
        val hsl: HslColor,
    )

    /** Smoothstep easing `t^2 * (3 - 2t)` matching vdm1.html. */
    fun smoothstep(t: Float): Float {
        val c = t.coerceIn(0f, 1f)
        return c * c * (3f - 2f * c)
    }

    /** Matches `Math.min(20, Math.floor(c / 5) + 1)` from vdm1.html. */
    fun stepForPercent(percent: Float): Int {
        val c = percent.coerceIn(0f, 100f)
        return minOf(20, floor(c / 5f).toInt() + 1)
    }

    /**
     * 64-bit safe progress fraction `[0.0..1.0]` for arbitrarily large (>8 GB / >40 GB) downloads.
     * Returns `null` when total size / segment count is unknown.
     */
    fun computeProgressFraction(
        bytesDownloaded: Long,
        totalBytes: Long,
        segmentsDone: Int = 0,
        segmentsTotal: Int = 0,
        isHls: Boolean = false,
        completed: Boolean = false,
    ): Double? = when {
        completed -> 1.0
        isHls && segmentsTotal > 0 ->
            (segmentsDone.coerceAtLeast(0).toDouble() / segmentsTotal.toDouble()).coerceIn(0.0, 1.0)
        totalBytes > 0L ->
            (bytesDownloaded.coerceAtLeast(0L).toDouble() / totalBytes.toDouble()).coerceIn(0.0, 1.0)
        else -> null
    }

    /** 64-bit safe permille `[0..1000]` for Android notifications without Long*1000 overflow risk. */
    fun computeProgressPermille(bytesDownloaded: Long, totalBytes: Long): Int {
        if (totalBytes <= 0L) return -1
        val ratio = (bytesDownloaded.coerceAtLeast(0L).toDouble() / totalBytes.toDouble()).coerceIn(0.0, 1.0)
        return (ratio * 1000.0).roundToInt().coerceIn(0, 1000)
    }

    /** Returns full blended RGB/ARGB/hex/HSL color matching `getBlendedColor(pct)` from vdm1.html. */
    fun blendedColor(percent: Float): BlendedColor {
        val c = percent.coerceIn(0f, 100f)
        val pos = (c / 100f) * (HEX_PALETTE.size - 1)
        val i0 = floor(pos).toInt().coerceIn(0, HEX_PALETTE.lastIndex)
        val i1 = minOf(HEX_PALETTE.lastIndex, i0 + 1)
        val t = smoothstep(pos - i0)
        val a = parseHexRgb(HEX_PALETTE[i0])
        val b = parseHexRgb(HEX_PALETTE[i1])
        val r = a.first + (b.first - a.first) * t
        val g = a.second + (b.second - a.second) * t
        val bl = a.third + (b.third - a.third) * t
        val ri = r.roundToInt().coerceIn(0, 255)
        val gi = g.roundToInt().coerceIn(0, 255)
        val bi = bl.roundToInt().coerceIn(0, 255)
        val argb = (0xFF shl 24) or (ri shl 16) or (gi shl 8) or bi
        val hex = String.format(java.util.Locale.US, "#%06X", argb and 0xFFFFFF)
        return BlendedColor(
            r = r,
            g = g,
            b = bl,
            argb = argb,
            hex = hex,
            hsl = rgbToHsl(r, g, bl),
        )
    }

    /** Returns ARGB Int color blended with the exact smoothstep logic of vdm1.html. */
    fun blendedColorArgb(percent: Float): Int = blendedColor(percent).argb

    /** Returns uppercase `#RRGGBB` matching vdm1.html's `getBlendedColor(pct).hex`. */
    fun blendedHex(percent: Float): String = blendedColor(percent).hex

    fun rgbToHsl(rIn: Float, gIn: Float, bIn: Float): HslColor {
        val r = (rIn / 255f).coerceIn(0f, 1f)
        val g = (gIn / 255f).coerceIn(0f, 1f)
        val b = (bIn / 255f).coerceIn(0f, 1f)
        val maxC = max(r, max(g, b))
        val minC = min(r, min(g, b))
        val l = (maxC + minC) / 2f
        var h = 0f
        var s = 0f
        if (maxC != minC) {
            val d = maxC - minC
            s = if (l > 0.5f) d / (2f - maxC - minC) else d / (maxC + minC)
            h = when (maxC) {
                r -> ((g - b) / d + (if (g < b) 6f else 0f)) * 60f
                g -> ((b - r) / d + 2f) * 60f
                else -> ((r - g) / d + 4f) * 60f
            }
        }
        return HslColor(h = h, s = s * 100f, l = l * 100f)
    }

    /** Converts HSL (h: 0..360, s: 0..100, l: 0..100, a: 0..1) into packed ARGB Int. */
    fun hslaToArgb(hIn: Float, sIn: Float, lIn: Float, aIn: Float = 1f): Int {
        val h = ((hIn % 360f) + 360f) % 360f
        val s = (sIn / 100f).coerceIn(0f, 1f)
        val l = (lIn / 100f).coerceIn(0f, 1f)
        val a = (aIn.coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
        val c = (1f - abs(2f * l - 1f)) * s
        val x = c * (1f - abs(((h / 60f) % 2f) - 1f))
        val m = l - c / 2f
        val (r1, g1, b1) = when {
            h < 60f -> Triple(c, x, 0f)
            h < 120f -> Triple(x, c, 0f)
            h < 180f -> Triple(0f, c, x)
            h < 240f -> Triple(0f, x, c)
            h < 300f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        val r = ((r1 + m) * 255f).roundToInt().coerceIn(0, 255)
        val g = ((g1 + m) * 255f).roundToInt().coerceIn(0, 255)
        val b = ((b1 + m) * 255f).roundToInt().coerceIn(0, 255)
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }

    /** Pure Kotlin hex parser so unit tests work cleanly without Android stubs. */
    fun parseHexRgb(hex: String): Triple<Int, Int, Int> {
        val clean = hex.removePrefix("#")
        val n = clean.toInt(16)
        return Triple((n shr 16) and 0xFF, (n shr 8) and 0xFF, n and 0xFF)
    }
}
