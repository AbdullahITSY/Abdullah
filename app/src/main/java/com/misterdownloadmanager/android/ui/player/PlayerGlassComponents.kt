package com.misterdownloadmanager.android.ui.player

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

/**
 * Exact Soft Liquid Glass design tokens shared identically with the VDM Web Player.
 */
object VdmLiquidGlassTokens {
    val BgObsidian = Color(0xFF060913)
    val BgNavy = Color(0xFF0A1020)
    val AccentIndigo = Color(0xFF7C83FF)
    val AccentEmerald = Color(0xFF34D399)
    val AccentWarn = Color(0xFFFB7185)
    val AccentAmber = Color(0xFFFBBF24)
    val GlassBg = Color(0x5C0E1626) // rgba(14, 22, 38, 0.36)
    val GlassBgElevated = Color(0xCC0A1020)
    val GlassBorder = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f))
    val GlassBorderStrong = BorderStroke(1.dp, Color.White.copy(alpha = 0.26f))
    val ProgressGradient = Brush.horizontalGradient(listOf(AccentIndigo, AccentEmerald))
    val BadgeGradient = Brush.linearGradient(listOf(AccentIndigo, AccentEmerald))
}

@Composable
fun GlassPill(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = VdmLiquidGlassTokens.GlassBg,
        border = VdmLiquidGlassTokens.GlassBorder,
        shadowElevation = 6.dp,
        modifier = modifier,
    ) {
        content()
    }
}

@Composable
fun VdmBadgeChip(modifier: Modifier = Modifier) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .height(26.dp)
            .clip(CircleShape)
            .background(VdmLiquidGlassTokens.BadgeGradient)
            .padding(horizontal = 10.dp),
    ) {
        Text(
            text = "VDM",
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.ExtraBold,
            color = VdmLiquidGlassTokens.BgObsidian,
        )
    }
}

@Composable
fun BatteryStatusGlassChip(
    percent: Int,
    isCharging: Boolean,
    modifier: Modifier = Modifier,
) {
    val isLow = percent in 0..14 && !isCharging
    val pulseAlpha by rememberInfiniteTransition(label = "battery_pulse").animateFloat(
        initialValue = 1f,
        targetValue = if (isLow) 0.55f else 1f,
        animationSpec = infiniteRepeatable(tween(750), RepeatMode.Reverse),
        label = "alpha",
    )
    val bgColor = if (isLow) VdmLiquidGlassTokens.AccentWarn.copy(alpha = 0.20f) else VdmLiquidGlassTokens.AccentEmerald.copy(alpha = 0.18f)
    val fgColor = if (isLow) VdmLiquidGlassTokens.AccentWarn else VdmLiquidGlassTokens.AccentEmerald

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Surface(
            shape = CircleShape,
            color = bgColor,
            modifier = modifier.alpha(pulseAlpha),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
                modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
            ) {
                Text(
                    text = if (isCharging) "$percent% ⚡" else "$percent%",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = fgColor,
                )
            }
        }
    }
}

@Composable
fun LiveIndicatorDot(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(7.dp)
            .clip(CircleShape)
            .background(VdmLiquidGlassTokens.AccentEmerald),
    )
}
