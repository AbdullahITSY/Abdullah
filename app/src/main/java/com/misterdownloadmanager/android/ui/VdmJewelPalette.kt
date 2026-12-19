package com.misterdownloadmanager.android.ui

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Shared 20-stop dark radiant liquid-glass jewel palette and exact math helpers from the v0.9.9
 * reference assets:
 *  - `vdmbig.html` (adaptive rounded-rectangle glowing border around EVERY download card)
 *  - `vdm1_e3d42fb6.html` (symmetric 900 x 88 top+bottom wave inner progress bar inside cards)
 *
 * Intentionally separate from [VdmProgressPalette] so neither the Android Video Player nor the
 * Web Video Player UI/assets are altered in any way.
 */
object VdmJewelPalette {
    const val INACTIVE_TRACK_HEX = "#7B7B7E"

    // Exact 900 x 88 symmetric top+bottom wave geometry from vdm1_e3d42fb6.html
    const val CARD_BAR_VIEW_WIDTH = 900f
    const val CARD_BAR_H = 14f
    const val CARD_BAR_R = CARD_BAR_H / 2f                   // 7f
    const val CARD_BAR_THUMB_R = 22f
    const val CARD_BAR_RING_W = 5f
    const val CARD_BAR_HALO_SPREAD = 14f
    const val CARD_BAR_TOP = 37f
    const val CARD_BAR_Y = CARD_BAR_TOP + CARD_BAR_R         // 44f
    const val CARD_BAR_BOTTOM = CARD_BAR_TOP + CARD_BAR_H    // 51f
    const val CARD_BAR_VIEW_HEIGHT = CARD_BAR_BOTTOM + 37f   // 88f
    const val CARD_BAR_GAP_RIGHT = 13f
    const val CARD_BAR_ASPECT_RATIO = CARD_BAR_VIEW_WIDTH / CARD_BAR_VIEW_HEIGHT

    // 20 deep dark radiant liquid-glass jewel shades: Dark Emerald (152.0°) -> Deep Indigo Blue (236.0°)
    val HEX_PALETTE: List<String> = listOf(
        "#029751", //  0% (H=152.0°)
        "#029A5E", //  5% (H=156.4°)
        "#029C6B", // 10% (H=160.8°)
        "#029F79", // 15% (H=165.3°)
        "#02A286", // 20% (H=169.7°)
        "#02A595", // 25% (H=174.1°)
        "#01A8A4", // 30% (H=178.5°)
        "#01A2AA", // 35% (H=182.9°)
        "#0198AD", // 40% (H=187.4°)
        "#018EB0", // 45% (H=191.8°)
        "#0181B0", // 50% (H=196.2°)
        "#0172AD", // 55% (H=200.6°)
        "#0164AA", // 60% (H=205.1°)
        "#0156A8", // 65% (H=209.5°)
        "#0249A5", // 70% (H=213.9°)
        "#023CA2", // 75% (H=218.3°)
        "#022F9F", // 80% (H=222.7°)
        "#02239C", // 85% (H=227.2°)
        "#02179A", // 90% (H=231.6°)
        "#020C97", // 95% (H=236.0°)
    )

    data class PerimeterPoint(
        val x: Float,
        val y: Float,
        val nx: Float,
        val ny: Float,
    )

    fun smoothstep(t: Float): Float = VdmProgressPalette.smoothstep(t)

    fun blendedColor(percent: Float): VdmProgressPalette.BlendedColor {
        val c = percent.coerceIn(0f, 100f)
        val pos = (c / 100f) * (HEX_PALETTE.size - 1)
        val i0 = floor(pos).toInt().coerceIn(0, HEX_PALETTE.lastIndex)
        val i1 = minOf(HEX_PALETTE.lastIndex, i0 + 1)
        val t = smoothstep(pos - i0)
        val a = VdmProgressPalette.parseHexRgb(HEX_PALETTE[i0])
        val b = VdmProgressPalette.parseHexRgb(HEX_PALETTE[i1])
        val r = a.first + (b.first - a.first) * t
        val g = a.second + (b.second - a.second) * t
        val bl = a.third + (b.third - a.third) * t
        val ri = r.roundToInt().coerceIn(0, 255)
        val gi = g.roundToInt().coerceIn(0, 255)
        val bi = bl.roundToInt().coerceIn(0, 255)
        val argb = (0xFF shl 24) or (ri shl 16) or (gi shl 8) or bi
        val hex = String.format(java.util.Locale.US, "#%06X", argb and 0xFFFFFF)
        return VdmProgressPalette.BlendedColor(
            r = r,
            g = g,
            b = bl,
            argb = argb,
            hex = hex,
            hsl = VdmProgressPalette.rgbToHsl(r, g, bl),
        )
    }

    fun blendedHex(percent: Float): String = blendedColor(percent).hex

    /**
     * Adaptive rounded-rectangle perimeter sampler matching `vdmbig.html` exactly:
     *  - `[0.00 -> 0.25]`: Top edge (left -> right, half-corner + straight + half-corner)
     *  - `[0.25 -> 0.50]`: Right edge (top -> bottom)
     *  - `[0.50 -> 0.75]`: Bottom edge (right -> left)
     *  - `[0.75 -> 1.00]`: Left edge (bottom -> top)
     *
     * Adapts smoothly to ANY `(cardW, cardH)` rectangle without hardcoded dimensions.
     */
    fun sampleRoundedRectAt(
        p: Float,
        rx: Float,
        ry: Float,
        cardW: Float,
        cardH: Float,
        cornerRadius: Float,
    ): PerimeterPoint {
        val safeW = cardW.coerceAtLeast(2f)
        val safeH = cardH.coerceAtLeast(2f)
        val cr = min(cornerRadius.coerceAtLeast(1f), min(safeW, safeH) * 0.45f)
        val clamped = p.coerceIn(0f, 1f)
        val sideIdx: Int
        val sFrac: Float
        if (clamped >= 1f) {
            sideIdx = 3
            sFrac = 1f
        } else {
            val scaled = clamped * 4f
            sideIdx = floor(scaled).toInt().coerceIn(0, 3)
            sFrac = (scaled - sideIdx).coerceIn(0f, 1f)
        }
        return sampleSidePoint(sideIdx, sFrac, rx, ry, safeW, safeH, cr)
    }

    fun approxPerimeter(cardW: Float, cardH: Float, cornerRadius: Float): Float {
        val safeW = cardW.coerceAtLeast(2f)
        val safeH = cardH.coerceAtLeast(2f)
        val cr = min(cornerRadius.coerceAtLeast(1f), min(safeW, safeH) * 0.45f)
        val sideHoriz = (safeW - 2f * cr).coerceAtLeast(0f)
        val sideVert = (safeH - 2f * cr).coerceAtLeast(0f)
        val quarterArc = (0.5 * PI * cr).toFloat()
        return 2f * ((sideHoriz + quarterArc) + (sideVert + quarterArc))
    }

    private fun sampleSidePoint(
        sideIdx: Int,
        sFrac: Float,
        rx: Float,
        ry: Float,
        cardW: Float,
        cardH: Float,
        cr: Float,
    ): PerimeterPoint {
        val s = sFrac.coerceIn(0f, 1f)
        val sideHoriz = (cardW - 2f * cr).coerceAtLeast(0f)
        val sideVert = (cardH - 2f * cr).coerceAtLeast(0f)
        val quarterArc = (0.5 * PI * cr).toFloat()
        val halfArc = quarterArc * 0.5f
        val lenTopTotal = sideHoriz + quarterArc
        val lenSideTotal = sideVert + quarterArc
        val piF = PI.toFloat()

        return when (sideIdx) {
            0 -> {
                val dist = s * lenTopTotal
                when {
                    dist < halfArc -> {
                        val ang = -0.75f * piF + (dist / cr)
                        PerimeterPoint(
                            x = rx + cr + cos(ang) * cr,
                            y = ry + cr + sin(ang) * cr,
                            nx = cos(ang),
                            ny = sin(ang),
                        )
                    }
                    dist <= halfArc + sideHoriz -> {
                        val d = dist - halfArc
                        PerimeterPoint(x = rx + cr + d, y = ry, nx = 0f, ny = -1f)
                    }
                    else -> {
                        val d = dist - halfArc - sideHoriz
                        val ang = -0.5f * piF + (d / cr)
                        PerimeterPoint(
                            x = rx + cardW - cr + cos(ang) * cr,
                            y = ry + cr + sin(ang) * cr,
                            nx = cos(ang),
                            ny = sin(ang),
                        )
                    }
                }
            }
            1 -> {
                val dist = s * lenSideTotal
                when {
                    dist < halfArc -> {
                        val ang = -0.25f * piF + (dist / cr)
                        PerimeterPoint(
                            x = rx + cardW - cr + cos(ang) * cr,
                            y = ry + cr + sin(ang) * cr,
                            nx = cos(ang),
                            ny = sin(ang),
                        )
                    }
                    dist <= halfArc + sideVert -> {
                        val d = dist - halfArc
                        PerimeterPoint(x = rx + cardW, y = ry + cr + d, nx = 1f, ny = 0f)
                    }
                    else -> {
                        val d = dist - halfArc - sideVert
                        val ang = d / cr
                        PerimeterPoint(
                            x = rx + cardW - cr + cos(ang) * cr,
                            y = ry + cardH - cr + sin(ang) * cr,
                            nx = cos(ang),
                            ny = sin(ang),
                        )
                    }
                }
            }
            2 -> {
                val dist = s * lenTopTotal
                when {
                    dist < halfArc -> {
                        val ang = 0.25f * piF + (dist / cr)
                        PerimeterPoint(
                            x = rx + cardW - cr + cos(ang) * cr,
                            y = ry + cardH - cr + sin(ang) * cr,
                            nx = cos(ang),
                            ny = sin(ang),
                        )
                    }
                    dist <= halfArc + sideHoriz -> {
                        val d = dist - halfArc
                        PerimeterPoint(x = rx + cardW - cr - d, y = ry + cardH, nx = 0f, ny = 1f)
                    }
                    else -> {
                        val d = dist - halfArc - sideHoriz
                        val ang = 0.5f * piF + (d / cr)
                        PerimeterPoint(
                            x = rx + cr + cos(ang) * cr,
                            y = ry + cardH - cr + sin(ang) * cr,
                            nx = cos(ang),
                            ny = sin(ang),
                        )
                    }
                }
            }
            else -> {
                val dist = s * lenSideTotal
                when {
                    dist < halfArc -> {
                        val ang = 0.75f * piF + (dist / cr)
                        PerimeterPoint(
                            x = rx + cr + cos(ang) * cr,
                            y = ry + cardH - cr + sin(ang) * cr,
                            nx = cos(ang),
                            ny = sin(ang),
                        )
                    }
                    dist <= halfArc + sideVert -> {
                        val d = dist - halfArc
                        PerimeterPoint(x = rx, y = ry + cardH - cr - d, nx = -1f, ny = 0f)
                    }
                    else -> {
                        val d = dist - halfArc - sideVert
                        val ang = piF + (d / cr)
                        PerimeterPoint(
                            x = rx + cr + cos(ang) * cr,
                            y = ry + cr + sin(ang) * cr,
                            nx = cos(ang),
                            ny = sin(ang),
                        )
                    }
                }
            }
        }
    }
}
