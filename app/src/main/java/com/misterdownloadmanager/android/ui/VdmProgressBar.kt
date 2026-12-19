package com.misterdownloadmanager.android.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

private data class DomeSpec(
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

// Exact 5 silky Gaussian wave domes copied verbatim from vdm1.html
private val VDM_SILKY_DOMES = listOf(
    DomeSpec(0.44f, 0.19f, 1.05f, 2.35f, 0.3f, 0.17f, 29f, 8f, -34f, -2f, 0.38f, additive = false),
    DomeSpec(0.62f, 0.22f, 1.28f, 2.85f, 2.1f, 0.20f, 25f, 2f, 6f, 4f, 0.92f, additive = false),
    DomeSpec(0.30f, 0.24f, 0.98f, 2.55f, 4.0f, 0.21f, 18f, -4f, 0f, 30f, 0.82f, additive = false),
    DomeSpec(0.52f, 0.26f, 1.48f, 3.15f, 1.4f, 0.16f, 21f, 16f, 8f, 14f, 0.86f, additive = false),
    DomeSpec(0.56f, 0.27f, 1.72f, 3.55f, 3.3f, 0.15f, 19f, 34f, 10f, 22f, 0.92f, additive = true),
)

private val InactiveBarColor = Color(0xFF7B7B7E)

/**
 * Zero-WebView, 100% transparent native Jetpack Compose Canvas 1:1 port of `vdm1.html`.
 *
 * Uses the exact tight `900 x 78` bounding box, 20-color smoothstep palette, 5 Gaussian silky
 * wave domes (clipped cleanly above BAR_TOP with zero crest cropping), luminous radial halo,
 * glossy 3D sphere (no white ring), and specular glint — with ZERO opaque background rectangle,
 * card, pill, or scrim anywhere underneath.
 */
@Composable
fun VdmTransparentProgressBar(
    progressPercent: Float,
    isActive: Boolean,
    modifier: Modifier = Modifier,
    interactive: Boolean = false,
    onSeekRatio: ((ratio: Float, finished: Boolean) -> Unit)? = null,
) {
    val clampedPct = progressPercent.coerceIn(0f, 100f)
    val shouldAnimate = isActive && clampedPct < 100f
    val latestOnSeek by rememberUpdatedState(onSeekRatio)

    var wavePhase by remember { mutableFloatStateOf(0f) }
    var smoothAmp by remember { mutableFloatStateOf(if (shouldAnimate) 1.08f else 0f) }
    val domePath = remember { Path() }

    // Run frame loop ONLY while actively downloading/muxing/playing so idle lists cost zero GPU/CPU
    LaunchedEffect(shouldAnimate) {
        if (shouldAnimate) {
            var lastNanos = 0L
            while (true) {
                withFrameNanos { frameNanos ->
                    val dt = if (lastNanos == 0L) {
                        0.016f
                    } else {
                        ((frameNanos - lastNanos) / 1_000_000_000.0).toFloat().coerceIn(0f, 0.1f)
                    }
                    lastNanos = frameNanos
                    smoothAmp += (1.08f - smoothAmp) * min(1f, dt * 10f)
                    wavePhase += dt * 2.15f
                }
            }
        } else {
            // Smoothly settle waves flat when paused/completed, then stop ticking
            if (smoothAmp > 0.01f) {
                var lastNanos = 0L
                while (smoothAmp > 0.01f) {
                    withFrameNanos { frameNanos ->
                        val dt = if (lastNanos == 0L) {
                            0.016f
                        } else {
                            ((frameNanos - lastNanos) / 1_000_000_000.0).toFloat().coerceIn(0f, 0.1f)
                        }
                        lastNanos = frameNanos
                        smoothAmp += (0f - smoothAmp) * min(1f, dt * 10f)
                    }
                }
            }
            smoothAmp = 0f
        }
    }

    val seekModifier = if (interactive && onSeekRatio != null) {
        Modifier
            .heightIn(min = 48.dp)
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    val ratio = ratioFromPixelX(offset.x, size.width.toFloat(), size.height.toFloat())
                    latestOnSeek?.invoke(ratio, true)
                }
            }
            .pointerInput(Unit) {
                var lastRatio = 0f
                detectHorizontalDragGestures(
                    onDragStart = { start ->
                        lastRatio = ratioFromPixelX(start.x, size.width.toFloat(), size.height.toFloat())
                        latestOnSeek?.invoke(lastRatio, false)
                    },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        lastRatio = ratioFromPixelX(change.position.x, size.width.toFloat(), size.height.toFloat())
                        latestOnSeek?.invoke(lastRatio, false)
                    },
                    onDragEnd = {
                        latestOnSeek?.invoke(lastRatio, true)
                    },
                    onDragCancel = {
                        latestOnSeek?.invoke(lastRatio, true)
                    },
                )
            }
    } else {
        Modifier
    }

    // Keep timeline geometry consistently LTR in both English & Arabic RTL locales
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Canvas(
            modifier = modifier
                .fillMaxWidth()
                .aspectRatio(VdmProgressPalette.ASPECT_RATIO)
                .then(seekModifier)
                // Offscreen layer keeps BlendMode.Plus additive dome strictly transparent over video
                .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                .semantics {
                    progressBarRangeInfo = ProgressBarRangeInfo(clampedPct / 100f, 0f..1f)
                },
        ) {
            if (size.width <= 1f || size.height <= 1f) return@Canvas
            val vw = VdmProgressPalette.VIEW_WIDTH
            val vh = VdmProgressPalette.VIEW_HEIGHT
            val scale = min(size.width / vw, size.height / vh)
            val offsetX = (size.width - vw * scale) * 0.5f
            val offsetY = (size.height - vh * scale) * 0.5f

            withTransform({
                translate(left = offsetX, top = offsetY)
                scale(scaleX = scale, scaleY = scale, pivot = Offset.Zero)
            }) {
                drawVdmBarScene(
                    progress = clampedPct,
                    wavePhase = wavePhase,
                    ampFactor = smoothAmp,
                    domePath = domePath,
                )
            }
        }
    }
}

/**
 * Convenience alias matching previous callers — now 100% WebView-free and 100% transparent.
 */
@Composable
fun VdmAnimatedProgressBar(
    progressPercent: Float,
    isActive: Boolean,
    modifier: Modifier = Modifier,
    interactive: Boolean = false,
    onSeekRatio: ((ratio: Float, finished: Boolean) -> Unit)? = null,
) {
    VdmTransparentProgressBar(
        progressPercent = progressPercent,
        isActive = isActive,
        modifier = modifier,
        interactive = interactive,
        onSeekRatio = onSeekRatio,
    )
}

/**
 * Static transparent variant of the exact same `vdm1.html` geometry for paused, queued, failed,
 * and completed rows (zero frame animation overhead, zero WebView, 100% transparent).
 */
@Composable
fun VdmStaticProgressBar(
    progressPercent: Float,
    modifier: Modifier = Modifier,
) {
    VdmTransparentProgressBar(
        progressPercent = progressPercent,
        isActive = false,
        modifier = modifier,
        interactive = false,
        onSeekRatio = null,
    )
}

private fun ratioFromPixelX(px: Float, boxWidth: Float, boxHeight: Float): Float {
    val vw = VdmProgressPalette.VIEW_WIDTH
    val vh = VdmProgressPalette.VIEW_HEIGHT
    val thumbR = VdmProgressPalette.THUMB_R
    val scale = min(max(1f, boxWidth) / vw, max(1f, boxHeight) / vh)
    val drawW = vw * scale
    val offsetX = (boxWidth - drawW) * 0.5f
    val vx = (px - offsetX) / max(0.001f, scale)
    val thumbMinX = thumbR
    val thumbMaxX = vw - thumbR
    return ((vx - thumbMinX) / (thumbMaxX - thumbMinX)).coerceIn(0f, 1f)
}

private fun DrawScope.drawVdmBarScene(
    progress: Float,
    wavePhase: Float,
    ampFactor: Float,
    domePath: Path,
) {
    val vw = VdmProgressPalette.VIEW_WIDTH
    val barH = VdmProgressPalette.BAR_H
    val barR = VdmProgressPalette.BAR_R
    val barTop = VdmProgressPalette.BAR_TOP
    val barY = VdmProgressPalette.BAR_Y
    val thumbR = VdmProgressPalette.THUMB_R
    val ringW = VdmProgressPalette.RING_W
    val haloSpread = VdmProgressPalette.HALO_SPREAD
    val gapRight = VdmProgressPalette.GAP_RIGHT

    val col = VdmProgressPalette.blendedColor(progress)
    val accentColor = Color(col.argb)
    val trackStart = 0f
    val trackEnd = vw
    val thumbMinX = trackStart + thumbR
    val thumbMaxX = trackEnd - thumbR
    val thumbX = thumbMinX + (progress / 100f) * (thumbMaxX - thumbMinX)

    // 1. Silky glowing Gaussian wave domes flush on top of the active bar
    drawSilkyDomes(
        xStart = trackStart + 4f,
        xEnd = thumbX - thumbR + 2f,
        col = col,
        timePhase = wavePhase,
        ampFactor = ampFactor,
        barTop = barTop,
        domePath = domePath,
    )

    // 2. Active filled bar
    val activeW = max(0f, thumbX - trackStart)
    if (activeW > 0.5f) {
        val rr = min(barR, min(activeW / 2f, barH / 2f))
        drawRoundRect(
            color = accentColor,
            topLeft = Offset(trackStart, barTop),
            size = Size(activeW, barH),
            cornerRadius = CornerRadius(rr, rr),
        )
    }

    // 3. Inactive grey bar with crisp gap after the glowing sphere
    val inactiveStart = thumbX + thumbR + gapRight
    val inactiveW = trackEnd - inactiveStart
    if (inactiveW > 2f) {
        val rr = min(barR, min(inactiveW / 2f, barH / 2f))
        drawRoundRect(
            color = InactiveBarColor,
            topLeft = Offset(inactiveStart, barTop),
            size = Size(inactiveW, barH),
            cornerRadius = CornerRadius(rr, rr),
        )
    }

    // 4. Luminous radial halo glow fitted tightly inside the 900x78 bounding box
    val outerHaloR = thumbR + haloSpread
    val innerHaloFrac = ((thumbR - 6f) / outerHaloR).coerceIn(0f, 0.9f)
    val rgbBase = Color(
        red = (col.r / 255f).coerceIn(0f, 1f),
        green = (col.g / 255f).coerceIn(0f, 1f),
        blue = (col.b / 255f).coerceIn(0f, 1f),
    )
    drawCircle(
        brush = Brush.radialGradient(
            colorStops = arrayOf(
                0f to rgbBase.copy(alpha = 0.85f),
                innerHaloFrac to rgbBase.copy(alpha = 0.85f),
                (innerHaloFrac + (1f - innerHaloFrac) * 0.42f) to rgbBase.copy(alpha = 0.36f),
                1f to rgbBase.copy(alpha = 0f),
            ),
            center = Offset(thumbX, barY),
            radius = outerHaloR,
        ),
        radius = outerHaloR,
        center = Offset(thumbX, barY),
    )

    // 5. Glossy 3D sphere (no white ring)
    val sphereR = thumbR - ringW / 2f
    val sphereCenter = Offset(thumbX, barY)
    val sphereFocal = Offset(thumbX - sphereR * 0.32f, barY - sphereR * 0.36f)
    val sphereStop0 = Color(VdmProgressPalette.hslaToArgb(col.hsl.h + 12f, 100f, 92f, 1f))
    val sphereStop1 = Color(
        VdmProgressPalette.hslaToArgb(
            col.hsl.h + 4f,
            min(100f, col.hsl.s + 14f),
            min(78f, col.hsl.l + 18f),
            1f,
        ),
    )
    val sphereStop3 = Color(
        VdmProgressPalette.hslaToArgb(
            col.hsl.h - 6f,
            min(100f, col.hsl.s + 8f),
            max(18f, col.hsl.l - 18f),
            1f,
        ),
    )
    drawCircle(
        brush = Brush.radialGradient(
            colorStops = arrayOf(
                0f to sphereStop0,
                0.28f to sphereStop1,
                0.72f to accentColor,
                1f to sphereStop3,
            ),
            center = sphereFocal,
            radius = sphereR * 1.28f,
        ),
        radius = sphereR,
        center = sphereCenter,
    )

    // Specular glint
    val glintCenter = Offset(thumbX - sphereR * 0.35f, barY - sphereR * 0.38f)
    drawCircle(
        brush = Brush.radialGradient(
            colorStops = arrayOf(
                0f to Color.White.copy(alpha = 0.92f),
                0.45f to Color.White.copy(alpha = 0.28f),
                1f to Color.White.copy(alpha = 0f),
            ),
            center = glintCenter,
            radius = sphereR * 0.42f,
        ),
        radius = sphereR,
        center = sphereCenter,
    )
}

private fun DrawScope.drawSilkyDomes(
    xStart: Float,
    xEnd: Float,
    col: VdmProgressPalette.BlendedColor,
    timePhase: Float,
    ampFactor: Float,
    barTop: Float,
    domePath: Path,
) {
    val span = xEnd - xStart
    if (span < 6f || ampFactor < 0.01f) return

    clipRect(left = xStart, top = 0f, right = xEnd + 2f, bottom = barTop + 1f) {
        val steps = max(48, (span / 4f).roundToInt())
        for (d in VDM_SILKY_DOMES) {
            val uCenter = d.baseCenter + sin(timePhase * d.freq + d.phase) * d.swing
            val cx = xStart + uCenter * span
            val sigma = max(24f, span * d.width)
            val pulse = 0.5f + 0.5f * sin(timePhase * d.pulseFreq + d.phase * 1.9f)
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
            domePath.moveTo(xStart, barTop + 1f)
            for (i in 0..steps) {
                val u = i.toFloat() / steps.toFloat()
                val x = xStart + u * span
                val edgeLeft = VdmProgressPalette.smoothstep(min(1f, u / 0.14f))
                val edgeRight = VdmProgressPalette.smoothstep(min(1f, (1f - u) / 0.12f))
                val env = edgeLeft * edgeRight
                val dist = (x - cx) / sigma
                val bell = exp(-(dist * dist * 1.15f).toDouble()).toFloat()
                val y = barTop - peakH * bell * env
                domePath.lineTo(x, y)
            }
            domePath.lineTo(xEnd + 2f, barTop + 1f)
            domePath.close()

            drawPath(
                path = domePath,
                color = domeColor,
                blendMode = if (d.additive) BlendMode.Plus else BlendMode.SrcOver,
            )
        }
    }
}
