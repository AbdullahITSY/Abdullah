package com.misterdownloadmanager.android.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

private data class CardBarDomeSpec(
    val baseCenter: Float,
    val swing: Float,
    val freq: Float,
    val pulseFreq: Float,
    val phase: Float,
    val width: Float,
    val height: Float,
    val hShift: Float,
    val sShift: Float,
    val lShift: Float,
    val alpha: Float,
    val additive: Boolean,
)

// Exact 5 silky Gaussian wave domes copied verbatim from attached vdm1_e3d42fb6.html (900 x 88, top + bottom waves)
private val CARD_BAR_DOMES = listOf(
    CardBarDomeSpec(0.44f, 0.19f, 1.05f, 2.35f, 0.3f, 0.17f, 29f, 6f,  0f, -4f, 0.54f, additive = false),
    CardBarDomeSpec(0.62f, 0.22f, 1.28f, 2.85f, 2.1f, 0.20f, 25f, 2f,  2f,  2f, 0.82f, additive = false),
    CardBarDomeSpec(0.30f, 0.24f, 0.98f, 2.55f, 4.0f, 0.21f, 18f, -4f, 2f,  8f, 0.62f, additive = true),
    CardBarDomeSpec(0.52f, 0.26f, 1.48f, 3.15f, 1.4f, 0.16f, 21f, 12f, 2f,  6f, 0.72f, additive = true),
    CardBarDomeSpec(0.56f, 0.27f, 1.72f, 3.55f, 3.3f, 0.15f, 19f, 18f, 2f, 10f, 0.68f, additive = true),
)

private val CardBarInactiveColor = Color(0xFF7B7B7E)

/**
 * Zero-WebView, 100% transparent native Jetpack Compose `Canvas` port of the newly attached
 * `vdm1_e3d42fb6.html` (`900 x 88`, symmetric top + bottom silky waves, dark emerald `#029751`
 * -> deep indigo `#020C97` jewel palette, thin liquid-glass specular sheen).
 *
 * Used strictly on Download Cards, Playlist Group Cards, and Download Details Sheet.
 * Leaves the Android & Web Video Players' existing progress bars completely untouched.
 */
internal const val CARD_BAR_FRAME_INTERVAL_NS: Long = 33_333_333L // ~30 fps cap
private const val CARD_BAR_FRAME_DELAY_MS: Long = CARD_BAR_FRAME_INTERVAL_NS / 1_000_000L

private class CardBarRenderCache {
    var keyPct = -1f
    val domePath = Path()
    var col: VdmProgressPalette.BlendedColor = VdmJewelPalette.blendedColor(0f)
    var accentColor: Color = Color(col.argb)
    var sheenColor: Color = Color.Transparent
    var thumbX = 0f
    var outerHaloR = 0f
    var sphereR = 0f
    var haloBrush: Brush? = null
    var sphereBrush: Brush? = null
    var glintBrush: Brush? = null

    fun ensureStatic(progress: Float) {
        if (progress == keyPct) return
        keyPct = progress

        val vw = VdmJewelPalette.CARD_BAR_VIEW_WIDTH
        val barY = VdmJewelPalette.CARD_BAR_Y
        val thumbR = VdmJewelPalette.CARD_BAR_THUMB_R
        val ringW = VdmJewelPalette.CARD_BAR_RING_W
        val haloSpread = VdmJewelPalette.CARD_BAR_HALO_SPREAD

        col = VdmJewelPalette.blendedColor(progress)
        accentColor = Color(col.argb)
        sheenColor = Color(VdmProgressPalette.hslaToArgb(col.hsl.h + 10f, 100f, 74f, 0.28f))
        val thumbMinX = thumbR
        val thumbMaxX = vw - thumbR
        thumbX = thumbMinX + (progress / 100f) * (thumbMaxX - thumbMinX)

        outerHaloR = thumbR + haloSpread
        val innerHaloFrac = ((thumbR - 6f) / outerHaloR).coerceIn(0f, 0.9f)
        val rgbBase = Color(
            red = (col.r / 255f).coerceIn(0f, 1f),
            green = (col.g / 255f).coerceIn(0f, 1f),
            blue = (col.b / 255f).coerceIn(0f, 1f),
        )
        haloBrush = Brush.radialGradient(
            colorStops = arrayOf(
                0f to rgbBase.copy(alpha = 0.85f),
                innerHaloFrac to rgbBase.copy(alpha = 0.85f),
                (innerHaloFrac + (1f - innerHaloFrac) * 0.42f) to rgbBase.copy(alpha = 0.36f),
                1f to rgbBase.copy(alpha = 0f),
            ),
            center = Offset(thumbX, barY),
            radius = outerHaloR,
        )

        sphereR = thumbR - ringW / 2f
        val sphereFocal = Offset(thumbX - sphereR * 0.32f, barY - sphereR * 0.36f)
        val stop0 = Color(VdmProgressPalette.hslaToArgb(col.hsl.h + 12f, 100f, 92f, 1f))
        val stop1 = Color(
            VdmProgressPalette.hslaToArgb(
                col.hsl.h + 4f,
                min(100f, col.hsl.s + 14f),
                min(78f, col.hsl.l + 18f),
                1f,
            ),
        )
        val stop3 = Color(
            VdmProgressPalette.hslaToArgb(
                col.hsl.h - 6f,
                min(100f, col.hsl.s + 8f),
                max(18f, col.hsl.l - 18f),
                1f,
            ),
        )
        sphereBrush = Brush.radialGradient(
            colorStops = arrayOf(
                0f to stop0,
                0.28f to stop1,
                0.72f to accentColor,
                1f to stop3,
            ),
            center = sphereFocal,
            radius = sphereR * 1.28f,
        )

        val glintCenter = Offset(thumbX - sphereR * 0.35f, barY - sphereR * 0.38f)
        glintBrush = Brush.radialGradient(
            colorStops = arrayOf(
                0f to Color.White.copy(alpha = 0.92f),
                0.45f to Color.White.copy(alpha = 0.28f),
                1f to Color.White.copy(alpha = 0f),
            ),
            center = glintCenter,
            radius = sphereR * 0.42f,
        )
    }
}

@Composable
fun VdmCardProgressBar(
    progressPercent: Float,
    isActive: Boolean,
    modifier: Modifier = Modifier,
) {
    val operatingMode by AppOperatingModeManager.mode.collectAsStateWithLifecycle()
    val clampedPct = progressPercent.coerceIn(0f, 100f)
    val shouldAnimate = isActive && clampedPct < 100f && operatingMode == OperatingMode.NORMAL_MODE

    var wavePhase by remember { mutableFloatStateOf(0f) }
    var smoothAmp by remember { mutableFloatStateOf(if (shouldAnimate) 1.08f else 0f) }
    val renderCache = remember { CardBarRenderCache() }

    LaunchedEffect(shouldAnimate, operatingMode) {
        if (shouldAnimate) {
            var lastStepNanos = System.nanoTime()
            while (true) {
                delay(CARD_BAR_FRAME_DELAY_MS)
                val now = System.nanoTime()
                val dt = ((now - lastStepNanos) / 1_000_000_000.0).toFloat().coerceIn(0.001f, 0.1f)
                lastStepNanos = now
                smoothAmp += (1.08f - smoothAmp) * min(1f, dt * 10f)
                wavePhase += dt * 2.15f
            }
        } else if (operatingMode != OperatingMode.NORMAL_MODE) {
            smoothAmp = 0f
        } else {
            if (smoothAmp > 0.01f) {
                var lastStepNanos = System.nanoTime()
                while (smoothAmp > 0.01f) {
                    delay(CARD_BAR_FRAME_DELAY_MS)
                    val now = System.nanoTime()
                    val dt = ((now - lastStepNanos) / 1_000_000_000.0).toFloat().coerceIn(0.001f, 0.1f)
                    lastStepNanos = now
                    smoothAmp += (0f - smoothAmp) * min(1f, dt * 10f)
                }
            }
            smoothAmp = 0f
        }
    }

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Canvas(
            modifier = modifier
                .fillMaxWidth()
                .aspectRatio(VdmJewelPalette.CARD_BAR_ASPECT_RATIO)
                .semantics {
                    progressBarRangeInfo = ProgressBarRangeInfo(clampedPct / 100f, 0f..1f)
                },
        ) {
            if (size.width <= 1f || size.height <= 1f) return@Canvas
            val vw = VdmJewelPalette.CARD_BAR_VIEW_WIDTH
            val vh = VdmJewelPalette.CARD_BAR_VIEW_HEIGHT
            val scale = min(size.width / vw, size.height / vh)
            val offsetX = (size.width - vw * scale) * 0.5f
            val offsetY = (size.height - vh * scale) * 0.5f

            withTransform({
                translate(left = offsetX, top = offsetY)
                scale(scaleX = scale, scaleY = scale, pivot = Offset.Zero)
            }) {
                drawCardBarScene(
                    progress = clampedPct,
                    wavePhase = wavePhase,
                    ampFactor = smoothAmp,
                    cache = renderCache,
                )
            }
        }
    }
}

private fun DrawScope.drawCardBarScene(
    progress: Float,
    wavePhase: Float,
    ampFactor: Float,
    cache: CardBarRenderCache,
) {
    val vw = VdmJewelPalette.CARD_BAR_VIEW_WIDTH
    val vh = VdmJewelPalette.CARD_BAR_VIEW_HEIGHT
    val barH = VdmJewelPalette.CARD_BAR_H
    val barR = VdmJewelPalette.CARD_BAR_R
    val barTop = VdmJewelPalette.CARD_BAR_TOP
    val barBottom = VdmJewelPalette.CARD_BAR_BOTTOM
    val barY = VdmJewelPalette.CARD_BAR_Y
    val thumbR = VdmJewelPalette.CARD_BAR_THUMB_R
    val gapRight = VdmJewelPalette.CARD_BAR_GAP_RIGHT

    cache.ensureStatic(progress)
    val col = cache.col
    val accentColor = cache.accentColor
    val trackStart = 0f
    val trackEnd = vw
    val thumbX = cache.thumbX

    // 1. Silky glowing waves flush on BOTH top (dir = -1) and bottom (dir = +1) of active bar
    if (ampFactor > 0.01f) {
        drawCardBarDomes(
            xStart = trackStart + 4f,
            xEnd = thumbX - thumbR + 2f,
            col = col,
            timePhase = wavePhase,
            ampFactor = ampFactor,
            dir = -1f,
            phaseShift = 0f,
            barTop = barTop,
            barBottom = barBottom,
            vh = vh,
            domePath = cache.domePath,
        )
        drawCardBarDomes(
            xStart = trackStart + 4f,
            xEnd = thumbX - thumbR + 2f,
            col = col,
            timePhase = wavePhase,
            ampFactor = ampFactor,
            dir = 1f,
            phaseShift = 1.85f,
            barTop = barTop,
            barBottom = barBottom,
            vh = vh,
            domePath = cache.domePath,
        )
    }

    // 2. Active deep glowing filled bar + subtle liquid-glass specular sheen
    val activeW = max(0f, thumbX - trackStart)
    if (activeW > 0.5f) {
        val rr = min(barR, min(activeW / 2f, barH / 2f))
        drawRoundRect(
            color = accentColor.copy(alpha = 0.28f),
            topLeft = Offset(trackStart, barTop - 4f),
            size = Size(activeW, barH + 8f),
            cornerRadius = CornerRadius(rr + 4f, rr + 4f),
        )
        drawRoundRect(
            color = accentColor,
            topLeft = Offset(trackStart, barTop),
            size = Size(activeW, barH),
            cornerRadius = CornerRadius(rr, rr),
        )
        val sheenW = max(0f, activeW - 8f)
        if (sheenW > 1f) {
            drawRoundRect(
                color = cache.sheenColor,
                topLeft = Offset(trackStart + 4f, barTop + 2.5f),
                size = Size(sheenW, 2.4f),
                cornerRadius = CornerRadius(1.2f, 1.2f),
            )
        }
    }

    // 3. Inactive grey bar with crisp gap after the sphere
    val inactiveStart = thumbX + thumbR + gapRight
    val inactiveW = trackEnd - inactiveStart
    if (inactiveW > 2f) {
        val rr = min(barR, min(inactiveW / 2f, barH / 2f))
        drawRoundRect(
            color = CardBarInactiveColor,
            topLeft = Offset(inactiveStart, barTop),
            size = Size(inactiveW, barH),
            cornerRadius = CornerRadius(rr, rr),
        )
    }

    // 4. Luminous halo glow & 5. Glossy glowing 3D sphere (cached Brushes)
    val sphereCenter = Offset(thumbX, barY)
    cache.haloBrush?.let { brush ->
        drawCircle(brush = brush, radius = cache.outerHaloR, center = sphereCenter)
    }
    cache.sphereBrush?.let { brush ->
        drawCircle(brush = brush, radius = cache.sphereR, center = sphereCenter)
    }
    cache.glintBrush?.let { brush ->
        drawCircle(brush = brush, radius = cache.sphereR, center = sphereCenter)
    }
}

private fun DrawScope.drawCardBarDomes(
    xStart: Float,
    xEnd: Float,
    col: VdmProgressPalette.BlendedColor,
    timePhase: Float,
    ampFactor: Float,
    dir: Float,
    phaseShift: Float,
    barTop: Float,
    barBottom: Float,
    vh: Float,
    domePath: Path,
) {
    val span = xEnd - xStart
    if (span < 6f || ampFactor < 0.01f) return

    val baseY = if (dir < 0f) barTop else barBottom
    val edgeY = if (dir < 0f) barTop + 1f else barBottom - 1f
    val clipTop = if (dir < 0f) 0f else barBottom - 1f
    val clipBottom = if (dir < 0f) barTop + 1f else vh
    val tPhase = timePhase + phaseShift

    clipRect(left = xStart, top = clipTop, right = xEnd + 2f, bottom = clipBottom) {
        val steps = max(24, min(96, (span / 9f).roundToInt()))
        for (d in CARD_BAR_DOMES) {
            val uCenter = d.baseCenter + sin(tPhase * d.freq + d.phase) * d.swing
            val cx = xStart + uCenter * span
            val sigma = max(24f, span * d.width)
            val pulse = 0.5f + 0.5f * sin(tPhase * d.pulseFreq + d.phase * 1.9f)
            val shapedPulse = 0.22f + 0.95f * pulse.toDouble().pow(1.15).toFloat()
            val peakH = d.height * ampFactor * shapedPulse

            val domeColor = Color(
                VdmProgressPalette.hslaToArgb(
                    col.hsl.h + d.hShift,
                    col.hsl.s + d.sShift,
                    col.hsl.l + d.lShift,
                    d.alpha * (0.62f + 0.38f * pulse),
                ),
            )

            domePath.reset()
            domePath.moveTo(xStart, edgeY)
            for (i in 0..steps) {
                val u = i.toFloat() / steps.toFloat()
                val x = xStart + u * span
                val edgeLeft = VdmJewelPalette.smoothstep(min(1f, u / 0.14f))
                val edgeRight = VdmJewelPalette.smoothstep(min(1f, (1f - u) / 0.12f))
                val env = edgeLeft * edgeRight
                val dist = (x - cx) / sigma
                val bell = exp(-(dist * dist * 1.15f).toDouble()).toFloat()
                val y = baseY + dir * (peakH * bell * env)
                domePath.lineTo(x, y)
            }
            domePath.lineTo(xEnd + 2f, edgeY)
            domePath.close()

            drawPath(
                path = domePath,
                color = domeColor,
                blendMode = if (d.additive) BlendMode.Plus else BlendMode.SrcOver,
            )
        }
    }
}
