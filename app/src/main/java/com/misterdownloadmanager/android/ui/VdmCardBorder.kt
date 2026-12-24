package com.misterdownloadmanager.android.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

private data class BorderWaveLayer(
    val spacingDp: Float,
    val sigmaDp: Float,
    val heightDp: Float,
    val speedDp: Float,
    val pulseFreq: Float,
    val phase: Float,
    val hShift: Float,
    val sShift: Float,
    val lShift: Float,
    val alpha: Float,
    val additive: Boolean,
)

// Exact 5 continuous fixed-arc-length silky wave layers matching vdmbig.html
// Scaled proportionally to crisp Android dp so waves NEVER stretch past 25%, 50%, or 75% corners!
private val BORDER_WAVE_LAYERS = listOf(
    BorderWaveLayer(spacingDp = 82f, sigmaDp = 20f, heightDp = 6.2f, speedDp = 19f,  pulseFreq = 2.15f, phase = 0.2f, hShift = 6f,  sShift = 0f, lShift = -4f, alpha = 0.54f, additive = false),
    BorderWaveLayer(spacingDp = 71f, sigmaDp = 18f, heightDp = 5.4f, speedDp = -14f, pulseFreq = 2.55f, phase = 1.9f, hShift = 2f,  sShift = 2f, lShift = 2f,  alpha = 0.82f, additive = false),
    BorderWaveLayer(spacingDp = 90f, sigmaDp = 19f, heightDp = 4.6f, speedDp = 12f,  pulseFreq = 2.35f, phase = 3.7f, hShift = -4f, sShift = 2f, lShift = 8f,  alpha = 0.62f, additive = false),
    BorderWaveLayer(spacingDp = 62f, sigmaDp = 14f, heightDp = 4.9f, speedDp = -21f, pulseFreq = 2.95f, phase = 1.1f, hShift = 12f, sShift = 2f, lShift = 6f,  alpha = 0.72f, additive = true),
    BorderWaveLayer(spacingDp = 54f, sigmaDp = 12f, heightDp = 4.1f, speedDp = 23f,  pulseFreq = 3.35f, phase = 2.8f, hShift = 18f, sShift = 2f, lShift = 10f, alpha = 0.68f, additive = true),
)

private val InactiveBorderColor = Color(0xFF7B7B7E)

/**
 * Purely decorative, zero-WebView adaptive Jetpack Compose `Canvas` port of `vdmbig.html`.
 *
 * Wraps ANY card shape (wide, tall, or near-square) using the card's actual rendered `(width, height)`.
 * - Maps progress strictly 25% per side: top -> right -> bottom -> left with smooth corner tangents.
 * - Renders zero text/percentages/numbers on the border itself.
 * - Animates silky waves ONLY when [isActive] && [progressPercent] < 100f; paused/queued/completed/failed
 *   cards freeze cleanly with `amp = 0` and zero continuous frame loop overhead.
 * - Leaves compact outer breathing padding so waves & glowing sphere halo never clip or overlap neighbors.
 */
internal const val CARD_BORDER_FRAME_INTERVAL_NS: Long = 33_333_333L // ~30 fps cap

@Composable
fun VdmGlowingBorderCardContainer(
    progressPercent: Float,
    isActive: Boolean,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 18.dp,
    outerPadding: Dp = 10.dp,
    content: @Composable BoxScope.() -> Unit,
) {
    val clampedPct = progressPercent.coerceIn(0f, 100f)
    val shouldAnimate = isActive && clampedPct < 100f

    var wavePhase by remember { mutableFloatStateOf(0f) }
    var smoothAmp by remember { mutableFloatStateOf(if (shouldAnimate) 1.05f else 0f) }
    val strokePath = remember { Path() }
    val domePath = remember { Path() }

    // Animate strictly on actively downloading/muxing cards, capped to ~30 fps with zero offscreen GPU layer
    LaunchedEffect(shouldAnimate) {
        if (shouldAnimate) {
            var lastStepNanos = 0L
            while (true) {
                withFrameNanos { frameNanos ->
                    if (lastStepNanos == 0L || frameNanos - lastStepNanos >= CARD_BORDER_FRAME_INTERVAL_NS) {
                        val dt = if (lastStepNanos == 0L) {
                            0.033f
                        } else {
                            ((frameNanos - lastStepNanos) / 1_000_000_000.0).toFloat().coerceIn(0f, 0.1f)
                        }
                        lastStepNanos = frameNanos
                        smoothAmp += (1.05f - smoothAmp) * min(1f, dt * 10f)
                        wavePhase += dt * 2.15f
                    }
                }
            }
        } else {
            if (smoothAmp > 0.01f) {
                var lastStepNanos = 0L
                while (smoothAmp > 0.01f) {
                    withFrameNanos { frameNanos ->
                        if (lastStepNanos == 0L || frameNanos - lastStepNanos >= CARD_BORDER_FRAME_INTERVAL_NS) {
                            val dt = if (lastStepNanos == 0L) {
                                0.033f
                            } else {
                                ((frameNanos - lastStepNanos) / 1_000_000_000.0).toFloat().coerceIn(0f, 0.1f)
                            }
                            lastStepNanos = frameNanos
                            smoothAmp += (0f - smoothAmp) * min(1f, dt * 10f)
                        }
                    }
                }
            }
            smoothAmp = 0f
        }
    }

    val outerDirection = LocalLayoutDirection.current
    // Draw border perimeter strictly LTR (top L->R, right T->B, bottom R->L, left B->T)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .drawBehind {
                drawGlowingRoundedRectBorder(
                    progressPercent = clampedPct,
                    cornerRadiusPx = cornerRadius.toPx(),
                    padPx = outerPadding.toPx(),
                    wavePhase = wavePhase,
                    ampFactor = smoothAmp,
                    strokePath = strokePath,
                    domePath = domePath,
                )
            }
            .padding(outerPadding),
    ) {
        CompositionLocalProvider(LocalLayoutDirection provides outerDirection) {
            content()
        }
    }
}

private fun DrawScope.drawGlowingRoundedRectBorder(
    progressPercent: Float,
    cornerRadiusPx: Float,
    padPx: Float,
    wavePhase: Float,
    ampFactor: Float,
    strokePath: Path,
    domePath: Path,
) {
    val cardW = size.width - padPx * 2f
    val cardH = size.height - padPx * 2f
    if (cardW <= 8f || cardH <= 8f) return

    val barH = 4.5.dp.toPx()
    val halfW = barH * 0.5f
    val sphereR = 5.8.dp.toPx()
    val haloR = 12.5.dp.toPx()
    val gapPx = 4.5.dp.toPx()
    val cr = min(cornerRadiusPx, min(cardW, cardH) * 0.42f)

    val col = VdmJewelPalette.blendedColor(progressPercent)
    val accentColor = Color(col.argb)
    val sheenColor = Color(VdmProgressPalette.hslaToArgb(col.hsl.h + 10f, 100f, 74f, 0.28f))
    val glowColor = accentColor.copy(alpha = 0.34f)
    val pNorm = (progressPercent / 100f).coerceIn(0f, 1f)
    val approxPerim = VdmJewelPalette.approxPerimeter(cardW, cardH, cr).coerceAtLeast(1f)
    val gapFrac = (sphereR + gapPx) / approxPerim
    val backFrac = max(0f, pNorm - (sphereR * 0.65f) / approxPerim)

    // 1. Continuous fixed-dp-size silky waves spanning 0% -> sphere on outer (+1) and inner (-1) edges
    if (backFrac > 0.01f && ampFactor > 0.01f) {
        drawBorderWaveTrain(
            pEnd = backFrac,
            approxPerim = approxPerim,
            rx = padPx,
            ry = padPx,
            cardW = cardW,
            cardH = cardH,
            cr = cr,
            halfW = halfW,
            col = col,
            timePhase = wavePhase,
            ampFactor = ampFactor,
            dir = 1f,
            phaseShift = 0f,
            domePath = domePath,
        )
        drawBorderWaveTrain(
            pEnd = backFrac,
            approxPerim = approxPerim,
            rx = padPx,
            ry = padPx,
            cardW = cardW,
            cardH = cardH,
            cr = cr,
            halfW = halfW,
            col = col,
            timePhase = wavePhase,
            ampFactor = ampFactor,
            dir = -1f,
            phaseShift = 1.85f,
            domePath = domePath,
        )
    }

    // 2. Inactive grey track with crisp gap after the glowing sphere
    val inactiveStart = pNorm + gapFrac
    val inactiveEnd = if (pNorm < 0.985f) 1f - (sphereR * 0.2f) / approxPerim else 1f - gapFrac
    if (pNorm < 0.992f && inactiveEnd > inactiveStart + 0.005f) {
        strokePerimeterRange(
            pStart = inactiveStart,
            pEnd = inactiveEnd,
            rx = padPx,
            ry = padPx,
            cardW = cardW,
            cardH = cardH,
            cr = cr,
            color = InactiveBorderColor.copy(alpha = 0.72f),
            lineWidth = barH * 0.85f,
            path = strokePath,
        )
    }

    // 3. Active deep glowing border stroke + soft outer aura + thin liquid-glass specular sheen
    if (pNorm > 0.002f) {
        strokePerimeterRange(
            pStart = 0f,
            pEnd = pNorm,
            rx = padPx,
            ry = padPx,
            cardW = cardW,
            cardH = cardH,
            cr = cr,
            color = glowColor,
            lineWidth = barH + 5.dp.toPx(),
            path = strokePath,
        )
        strokePerimeterRange(
            pStart = 0f,
            pEnd = pNorm,
            rx = padPx,
            ry = padPx,
            cardW = cardW,
            cardH = cardH,
            cr = cr,
            color = accentColor,
            lineWidth = barH,
            path = strokePath,
        )
        strokePerimeterRange(
            pStart = 0f,
            pEnd = pNorm,
            rx = padPx,
            ry = padPx,
            cardW = cardW,
            cardH = cardH,
            cr = cr,
            color = sheenColor,
            lineWidth = 1.3.dp.toPx(),
            path = strokePath,
        )
    }

    // 4. Orbiting glowing glossy 3D sphere (no white ring)
    val head = VdmJewelPalette.sampleRoundedRectAt(pNorm, padPx, padPx, cardW, cardH, cr)
    val rgbBase = Color(
        red = (col.r / 255f).coerceIn(0f, 1f),
        green = (col.g / 255f).coerceIn(0f, 1f),
        blue = (col.b / 255f).coerceIn(0f, 1f),
    )
    val innerHaloFrac = ((sphereR * 0.55f) / haloR).coerceIn(0f, 0.8f)
    drawCircle(
        brush = Brush.radialGradient(
            colorStops = arrayOf(
                0f to rgbBase.copy(alpha = 0.88f),
                innerHaloFrac to rgbBase.copy(alpha = 0.65f),
                (innerHaloFrac + (1f - innerHaloFrac) * 0.45f) to rgbBase.copy(alpha = 0.30f),
                1f to rgbBase.copy(alpha = 0f),
            ),
            center = Offset(head.x, head.y),
            radius = haloR,
        ),
        radius = haloR,
        center = Offset(head.x, head.y),
    )

    val sphereFocal = Offset(head.x - sphereR * 0.32f, head.y - sphereR * 0.36f)
    val stop0 = Color(VdmProgressPalette.hslaToArgb(col.hsl.h + 12f, 100f, 94f, 1f))
    val stop1 = Color(VdmProgressPalette.hslaToArgb(col.hsl.h + 4f, 100f, min(82f, col.hsl.l + 18f), 1f))
    val stop3 = Color(VdmProgressPalette.hslaToArgb(col.hsl.h - 6f, 100f, max(24f, col.hsl.l - 18f), 1f))
    drawCircle(
        brush = Brush.radialGradient(
            colorStops = arrayOf(
                0f to stop0,
                0.28f to stop1,
                0.72f to accentColor,
                1f to stop3,
            ),
            center = sphereFocal,
            radius = sphereR * 1.25f,
        ),
        radius = sphereR,
        center = Offset(head.x, head.y),
    )

    val glintCenter = Offset(head.x - sphereR * 0.35f, head.y - sphereR * 0.38f)
    drawCircle(
        brush = Brush.radialGradient(
            colorStops = arrayOf(
                0f to Color.White.copy(alpha = 0.94f),
                0.45f to Color.White.copy(alpha = 0.30f),
                1f to Color.White.copy(alpha = 0f),
            ),
            center = glintCenter,
            radius = sphereR * 0.44f,
        ),
        radius = sphereR,
        center = Offset(head.x, head.y),
    )
}

private fun DrawScope.strokePerimeterRange(
    pStart: Float,
    pEnd: Float,
    rx: Float,
    ry: Float,
    cardW: Float,
    cardH: Float,
    cr: Float,
    color: Color,
    lineWidth: Float,
    path: Path,
) {
    if (pEnd <= pStart + 0.001f) return
    val steps = max(16, ((pEnd - pStart) * 120f).roundToInt())
    path.reset()
    for (i in 0..steps) {
        val pt = VdmJewelPalette.sampleRoundedRectAt(
            p = pStart + ((pEnd - pStart) * i) / steps.toFloat(),
            rx = rx,
            ry = ry,
            cardW = cardW,
            cardH = cardH,
            cornerRadius = cr,
        )
        if (i == 0) path.moveTo(pt.x, pt.y) else path.lineTo(pt.x, pt.y)
    }
    drawPath(
        path = path,
        color = color,
        style = Stroke(width = lineWidth, cap = StrokeCap.Round, join = StrokeJoin.Round),
    )
}

private fun DrawScope.drawBorderWaveTrain(
    pEnd: Float,
    approxPerim: Float,
    rx: Float,
    ry: Float,
    cardW: Float,
    cardH: Float,
    cr: Float,
    halfW: Float,
    col: VdmProgressPalette.BlendedColor,
    timePhase: Float,
    ampFactor: Float,
    dir: Float,
    phaseShift: Float,
    domePath: Path,
) {
    val spanPx = pEnd * approxPerim
    if (spanPx < 8.dp.toPx()) return

    val baseOffset = dir * (halfW - 0.5f)
    val tPhase = timePhase + phaseShift
    val stepPx = 6.dp.toPx().coerceAtLeast(4f)
    val steps = max(24, min(110, (spanPx / stepPx).roundToInt()))
    val pts = Array(steps + 1) { i ->
        VdmJewelPalette.sampleRoundedRectAt(
            p = (pEnd * i) / steps.toFloat(),
            rx = rx,
            ry = ry,
            cardW = cardW,
            cardH = cardH,
            cornerRadius = cr,
        )
    }
    val taperStartPx = 14.dp.toPx()
    val taperEndPx = 12.dp.toPx()

    for (layer in BORDER_WAVE_LAYERS) {
        val spacingPx = layer.spacingDp.dp.toPx().coerceAtLeast(16f)
        val sigmaPx = layer.sigmaDp.dp.toPx().coerceAtLeast(4f)
        val heightPx = layer.heightDp.dp.toPx()
        val shift = tPhase * layer.speedDp.dp.toPx()
        val globalPulse = 0.55f + 0.45f * sin(tPhase * layer.pulseFreq + layer.phase)

        val fillColor = Color(
            VdmProgressPalette.hslaToArgb(
                col.hsl.h + layer.hShift,
                col.hsl.s + layer.sShift,
                col.hsl.l + layer.lShift,
                layer.alpha * (0.64f + 0.36f * globalPulse),
            ),
        )

        domePath.reset()
        for (i in 0..steps) {
            val distPx = (i.toFloat() / steps.toFloat()) * spanPx
            val distFromEndPx = spanPx - distPx
            val edgeStart = VdmJewelPalette.smoothstep(min(1f, distPx / taperStartPx))
            val edgeEnd = VdmJewelPalette.smoothstep(min(1f, distFromEndPx / taperEndPx))
            val env = edgeStart * edgeEnd

            val phasePx = distPx - shift + layer.phase * spacingPx
            var localMod = ((phasePx % spacingPx) + spacingPx) % spacingPx
            localMod -= spacingPx * 0.5f
            val k = floor(phasePx / spacingPx)
            val domePulse = 0.52f + 0.48f * sin(tPhase * layer.pulseFreq + k * 1.7f + layer.phase)

            val z = localMod / sigmaPx
            val bell = exp(-(z * z * 1.25f).toDouble()).toFloat()
            val h = heightPx * ampFactor * domePulse * bell * env
            val rOff = baseOffset + dir * h
            val pt = pts[i]
            val x = pt.x + pt.nx * rOff
            val y = pt.y + pt.ny * rOff
            if (i == 0) domePath.moveTo(x, y) else domePath.lineTo(x, y)
        }
        for (i in steps downTo 0) {
            val pt = pts[i]
            domePath.lineTo(pt.x + pt.nx * baseOffset, pt.y + pt.ny * baseOffset)
        }
        domePath.close()

        drawPath(
            path = domePath,
            color = fillColor,
            blendMode = if (layer.additive) BlendMode.Plus else BlendMode.SrcOver,
        )
    }
}
