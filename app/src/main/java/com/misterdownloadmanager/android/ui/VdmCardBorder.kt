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
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.misterdownloadmanager.android.engine.AppOperatingModeManager
import com.misterdownloadmanager.android.engine.OperatingMode
import kotlinx.coroutines.delay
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
private const val CARD_BORDER_FRAME_DELAY_MS: Long = CARD_BORDER_FRAME_INTERVAL_NS / 1_000_000L
private const val MAX_WAVE_SAMPLES = 111

private class BorderRenderCache {
    var keyW = -1f
    var keyH = -1f
    var keyCr = -1f
    var keyPad = -1f
    var keyPct = -1f
    var keyBarH = -1f
    var keySphereR = -1f
    var keyHaloR = -1f
    var keyGapPx = -1f

    val activePath = Path()
    val inactivePath = Path()
    val domePath = Path()
    var hasActivePath = false
    var hasInactivePath = false

    var approxPerim = 1f
    var pNorm = 0f
    var backFrac = 0f
    var headX = 0f
    var headY = 0f

    var col: VdmProgressPalette.BlendedColor = VdmJewelPalette.blendedColor(0f)
    var accentColor: Color = Color(col.argb)
    var sheenColor: Color = Color.Transparent
    var glowColor: Color = Color.Transparent
    var haloBrush: Brush? = null
    var sphereBrush: Brush? = null
    var glintBrush: Brush? = null

    // Reusable primitive buffers for wave sampling (zero per-frame heap allocations)
    var waveBackFrac = -1f
    var waveSteps = -1
    var waveW = -1f
    var waveH = -1f
    var waveCr = -1f
    var wavePad = -1f
    val wavePx = FloatArray(MAX_WAVE_SAMPLES)
    val wavePy = FloatArray(MAX_WAVE_SAMPLES)
    val waveNx = FloatArray(MAX_WAVE_SAMPLES)
    val waveNy = FloatArray(MAX_WAVE_SAMPLES)

    fun ensureStatic(
        cardW: Float,
        cardH: Float,
        cr: Float,
        padPx: Float,
        pct: Float,
        barH: Float,
        sphereR: Float,
        haloR: Float,
        gapPx: Float,
    ) {
        if (
            cardW == keyW &&
            cardH == keyH &&
            cr == keyCr &&
            padPx == keyPad &&
            pct == keyPct &&
            barH == keyBarH &&
            sphereR == keySphereR &&
            haloR == keyHaloR &&
            gapPx == keyGapPx
        ) return

        keyW = cardW
        keyH = cardH
        keyCr = cr
        keyPad = padPx
        keyPct = pct
        keyBarH = barH
        keySphereR = sphereR
        keyHaloR = haloR
        keyGapPx = gapPx

        col = VdmJewelPalette.blendedColor(pct)
        accentColor = Color(col.argb)
        sheenColor = Color(VdmProgressPalette.hslaToArgb(col.hsl.h + 10f, 100f, 74f, 0.28f))
        glowColor = accentColor.copy(alpha = 0.34f)
        pNorm = (pct / 100f).coerceIn(0f, 1f)
        approxPerim = VdmJewelPalette.approxPerimeter(cardW, cardH, cr).coerceAtLeast(1f)
        val gapFrac = (sphereR + gapPx) / approxPerim
        backFrac = max(0f, pNorm - (sphereR * 0.65f) / approxPerim)

        val inactiveStart = pNorm + gapFrac
        val inactiveEnd = if (pNorm < 0.985f) 1f - (sphereR * 0.2f) / approxPerim else 1f - gapFrac
        hasInactivePath = pNorm < 0.992f && inactiveEnd > inactiveStart + 0.005f
        if (hasInactivePath) {
            fillPerimeterPath(inactivePath, inactiveStart, inactiveEnd, padPx, padPx, cardW, cardH, cr)
        }

        hasActivePath = pNorm > 0.002f
        if (hasActivePath) {
            fillPerimeterPath(activePath, 0f, pNorm, padPx, padPx, cardW, cardH, cr)
        }

        val head = VdmJewelPalette.sampleRoundedRectAt(pNorm, padPx, padPx, cardW, cardH, cr)
        headX = head.x
        headY = head.y
        val center = Offset(headX, headY)

        val rgbBase = Color(
            red = (col.r / 255f).coerceIn(0f, 1f),
            green = (col.g / 255f).coerceIn(0f, 1f),
            blue = (col.b / 255f).coerceIn(0f, 1f),
        )
        val innerHaloFrac = ((sphereR * 0.55f) / haloR).coerceIn(0f, 0.8f)
        haloBrush = Brush.radialGradient(
            colorStops = arrayOf(
                0f to rgbBase.copy(alpha = 0.88f),
                innerHaloFrac to rgbBase.copy(alpha = 0.65f),
                (innerHaloFrac + (1f - innerHaloFrac) * 0.45f) to rgbBase.copy(alpha = 0.30f),
                1f to rgbBase.copy(alpha = 0f),
            ),
            center = center,
            radius = haloR,
        )

        val sphereFocal = Offset(headX - sphereR * 0.32f, headY - sphereR * 0.36f)
        val stop0 = Color(VdmProgressPalette.hslaToArgb(col.hsl.h + 12f, 100f, 94f, 1f))
        val stop1 = Color(VdmProgressPalette.hslaToArgb(col.hsl.h + 4f, 100f, min(82f, col.hsl.l + 18f), 1f))
        val stop3 = Color(VdmProgressPalette.hslaToArgb(col.hsl.h - 6f, 100f, max(24f, col.hsl.l - 18f), 1f))
        sphereBrush = Brush.radialGradient(
            colorStops = arrayOf(
                0f to stop0,
                0.28f to stop1,
                0.72f to accentColor,
                1f to stop3,
            ),
            center = sphereFocal,
            radius = sphereR * 1.25f,
        )

        val glintCenter = Offset(headX - sphereR * 0.35f, headY - sphereR * 0.38f)
        glintBrush = Brush.radialGradient(
            colorStops = arrayOf(
                0f to Color.White.copy(alpha = 0.94f),
                0.45f to Color.White.copy(alpha = 0.30f),
                1f to Color.White.copy(alpha = 0f),
            ),
            center = glintCenter,
            radius = sphereR * 0.44f,
        )
    }

    fun ensureWaveSamples(pEnd: Float, steps: Int, padPx: Float, cardW: Float, cardH: Float, cr: Float) {
        if (
            waveBackFrac == pEnd &&
            waveSteps == steps &&
            waveW == cardW &&
            waveH == cardH &&
            waveCr == cr &&
            wavePad == padPx
        ) return

        waveBackFrac = pEnd
        waveSteps = steps
        waveW = cardW
        waveH = cardH
        waveCr = cr
        wavePad = padPx

        for (i in 0..steps) {
            val pt = VdmJewelPalette.sampleRoundedRectAt(
                p = (pEnd * i) / steps.toFloat(),
                rx = padPx,
                ry = padPx,
                cardW = cardW,
                cardH = cardH,
                cornerRadius = cr,
            )
            wavePx[i] = pt.x
            wavePy[i] = pt.y
            waveNx[i] = pt.nx
            waveNy[i] = pt.ny
        }
    }
}

private fun fillPerimeterPath(
    path: Path,
    pStart: Float,
    pEnd: Float,
    rx: Float,
    ry: Float,
    cardW: Float,
    cardH: Float,
    cr: Float,
) {
    path.reset()
    val steps = max(16, ((pEnd - pStart) * 120f).roundToInt())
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
}

@Composable
fun VdmGlowingBorderCardContainer(
    progressPercent: Float,
    isActive: Boolean,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 18.dp,
    outerPadding: Dp = 10.dp,
    content: @Composable BoxScope.() -> Unit,
) {
    val operatingMode by AppOperatingModeManager.mode.collectAsStateWithLifecycle()
    val clampedPct = progressPercent.coerceIn(0f, 100f)
    val shouldAnimate = isActive && clampedPct < 100f && operatingMode == OperatingMode.NORMAL_MODE

    var wavePhase by remember { mutableFloatStateOf(0f) }
    var smoothAmp by remember { mutableFloatStateOf(if (shouldAnimate) 1.05f else 0f) }
    val renderCache = remember { BorderRenderCache() }

    // Animate strictly on actively downloading/muxing cards in NORMAL_MODE at ~30 fps
    // without waking the 120Hz Choreographer. Freeze immediately on Movie Focus Mode.
    LaunchedEffect(shouldAnimate, operatingMode) {
        if (shouldAnimate) {
            var lastStepNanos = System.nanoTime()
            while (true) {
                delay(CARD_BORDER_FRAME_DELAY_MS)
                val now = System.nanoTime()
                val dt = ((now - lastStepNanos) / 1_000_000_000.0).toFloat().coerceIn(0.001f, 0.1f)
                lastStepNanos = now
                smoothAmp += (1.05f - smoothAmp) * min(1f, dt * 10f)
                wavePhase += dt * 2.15f
            }
        } else if (operatingMode != OperatingMode.NORMAL_MODE) {
            smoothAmp = 0f
        } else {
            if (smoothAmp > 0.01f) {
                var lastStepNanos = System.nanoTime()
                while (smoothAmp > 0.01f) {
                    delay(CARD_BORDER_FRAME_DELAY_MS)
                    val now = System.nanoTime()
                    val dt = ((now - lastStepNanos) / 1_000_000_000.0).toFloat().coerceIn(0.001f, 0.1f)
                    lastStepNanos = now
                    smoothAmp += (0f - smoothAmp) * min(1f, dt * 10f)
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
                    cache = renderCache,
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
    cache: BorderRenderCache,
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

    cache.ensureStatic(
        cardW = cardW,
        cardH = cardH,
        cr = cr,
        padPx = padPx,
        pct = progressPercent,
        barH = barH,
        sphereR = sphereR,
        haloR = haloR,
        gapPx = gapPx,
    )

    // 1. Continuous fixed-dp-size silky waves spanning 0% -> sphere on outer (+1) and inner (-1) edges
    val backFrac = cache.backFrac
    if (backFrac > 0.01f && ampFactor > 0.01f) {
        val spanPx = backFrac * cache.approxPerim
        if (spanPx >= 8.dp.toPx()) {
            val stepPx = 6.dp.toPx().coerceAtLeast(4f)
            val steps = max(24, min(MAX_WAVE_SAMPLES - 1, (spanPx / stepPx).roundToInt()))
            cache.ensureWaveSamples(backFrac, steps, padPx, cardW, cardH, cr)

            drawBorderWaveTrain(
                steps = steps,
                spanPx = spanPx,
                halfW = halfW,
                col = cache.col,
                timePhase = wavePhase,
                ampFactor = ampFactor,
                dir = 1f,
                phaseShift = 0f,
                cache = cache,
            )
            drawBorderWaveTrain(
                steps = steps,
                spanPx = spanPx,
                halfW = halfW,
                col = cache.col,
                timePhase = wavePhase,
                ampFactor = ampFactor,
                dir = -1f,
                phaseShift = 1.85f,
                cache = cache,
            )
        }
    }

    // 2. Inactive grey track with crisp gap after the glowing sphere (cached Path)
    if (cache.hasInactivePath) {
        drawPath(
            path = cache.inactivePath,
            color = InactiveBorderColor.copy(alpha = 0.72f),
            style = Stroke(width = barH * 0.85f, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }

    // 3. Active deep glowing border stroke + soft outer aura + thin liquid-glass specular sheen (cached Path)
    if (cache.hasActivePath) {
        drawPath(
            path = cache.activePath,
            color = cache.glowColor,
            style = Stroke(width = barH + 5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
        drawPath(
            path = cache.activePath,
            color = cache.accentColor,
            style = Stroke(width = barH, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
        drawPath(
            path = cache.activePath,
            color = cache.sheenColor,
            style = Stroke(width = 1.3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }

    // 4. Orbiting glowing glossy 3D sphere (cached Brushes)
    val center = Offset(cache.headX, cache.headY)
    cache.haloBrush?.let { brush ->
        drawCircle(brush = brush, radius = haloR, center = center)
    }
    cache.sphereBrush?.let { brush ->
        drawCircle(brush = brush, radius = sphereR, center = center)
    }
    cache.glintBrush?.let { brush ->
        drawCircle(brush = brush, radius = sphereR, center = center)
    }
}

private fun DrawScope.drawBorderWaveTrain(
    steps: Int,
    spanPx: Float,
    halfW: Float,
    col: VdmProgressPalette.BlendedColor,
    timePhase: Float,
    ampFactor: Float,
    dir: Float,
    phaseShift: Float,
    cache: BorderRenderCache,
) {
    val baseOffset = dir * (halfW - 0.5f)
    val tPhase = timePhase + phaseShift
    val taperStartPx = 14.dp.toPx()
    val taperEndPx = 12.dp.toPx()
    val domePath = cache.domePath
    val wavePx = cache.wavePx
    val wavePy = cache.wavePy
    val waveNx = cache.waveNx
    val waveNy = cache.waveNy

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
            val x = wavePx[i] + waveNx[i] * rOff
            val y = wavePy[i] + waveNy[i] * rOff
            if (i == 0) domePath.moveTo(x, y) else domePath.lineTo(x, y)
        }
        for (i in steps downTo 0) {
            domePath.lineTo(wavePx[i] + waveNx[i] * baseOffset, wavePy[i] + waveNy[i] * baseOffset)
        }
        domePath.close()

        drawPath(
            path = domePath,
            color = fillColor,
            blendMode = if (layer.additive) BlendMode.Plus else BlendMode.SrcOver,
        )
    }
}
