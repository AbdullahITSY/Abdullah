package com.misterdownloadmanager.android.ui.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.misterdownloadmanager.android.R
import kotlin.math.roundToInt

/**
 * Pro Audio DSP & Player Settings Drawer matching the exact blueprint layout.
 * All controls enforce >= 48.dp touch targets and zero OEM Dolby Atmos APIs.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VdmProAudioDrawer(
    dspState: AudioDspState,
    currentSpeed: Float,
    subtitleOffsetMs: Long,
    onDspChange: (AudioDspState) -> Unit,
    onSelectSpeed: (Float) -> Unit,
    onLoadSubtitle: () -> Unit,
    onAdjustSubtitleOffset: (Long) -> Unit,
    onResetSubtitleOffset: () -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = VdmLiquidGlassTokens.GlassBgElevated,
            border = VdmLiquidGlassTokens.GlassBorderStrong,
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .padding(vertical = 18.dp)
                .testTag("pro_audio_drawer"),
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.dsp_drawer_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                    )
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("close_pro_audio_drawer"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = stringResource(R.string.btn_dismiss),
                            tint = Color.White,
                        )
                    }
                }

                // Software Dolby Atmos card
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color.White.copy(alpha = 0.06f),
                    border = VdmLiquidGlassTokens.GlassBorder,
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(R.string.dsp_atmos_label),
                                style = MaterialTheme.typography.labelLarge,
                                color = Color.White,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Switch(
                                checked = dspState.atmosEnabled,
                                onCheckedChange = { enabled ->
                                    onDspChange(dspState.copy(atmosEnabled = enabled))
                                },
                                modifier = Modifier.testTag("dsp_atmos_switch"),
                            )
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            AtmosProfile.entries.forEach { profile ->
                                FilterChip(
                                    selected = dspState.atmosProfile == profile,
                                    onClick = { onDspChange(dspState.copy(atmosProfile = profile)) },
                                    label = { Text(profile.displayName) },
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("atmos_profile_${profile.name.lowercase()}"),
                                )
                            }
                        }
                    }
                }

                // Volume Boost 0% - 200% (with brickwall tanh limiter)
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color.White.copy(alpha = 0.06f),
                    border = VdmLiquidGlassTokens.GlassBorder,
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = stringResource(R.string.dsp_volume_boost),
                                style = MaterialTheme.typography.labelLarge,
                                color = Color.White,
                            )
                            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                Text(
                                    text = "${dspState.volumeBoostPercent}%",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = VdmLiquidGlassTokens.AccentEmerald,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }
                        Slider(
                            value = dspState.volumeBoostPercent.toFloat(),
                            onValueChange = {
                                onDspChange(dspState.copy(volumeBoostPercent = it.roundToInt()))
                            },
                            valueRange = 0f..200f,
                            colors = SliderDefaults.colors(
                                thumbColor = Color.White,
                                activeTrackColor = VdmLiquidGlassTokens.AccentEmerald,
                            ),
                            modifier = Modifier.testTag("dsp_volume_boost_slider"),
                        )
                    }
                }

                // 5-Band Software Biquad Equalizer
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color.White.copy(alpha = 0.06f),
                    border = VdmLiquidGlassTokens.GlassBorder,
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = stringResource(R.string.dsp_eq_title),
                                style = MaterialTheme.typography.labelLarge,
                                color = Color.White,
                            )
                            Text(
                                text = dspState.eqPreset.displayName,
                                style = MaterialTheme.typography.labelMedium,
                                color = VdmLiquidGlassTokens.AccentEmerald,
                            )
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            EqPreset.entries.forEach { preset ->
                                FilterChip(
                                    selected = dspState.eqPreset == preset,
                                    onClick = {
                                        val nextBands = if (preset == EqPreset.CUSTOM) {
                                            dspState.eqBandsDb
                                        } else {
                                            preset.gainsDb.toList()
                                        }
                                        onDspChange(dspState.copy(eqPreset = preset, eqBandsDb = nextBands))
                                    },
                                    label = { Text(preset.displayName) },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                )
                            }
                        }
                        AudioDspState.BAND_LABELS.forEachIndexed { idx, label ->
                            val db = dspState.eqBandsDb.getOrElse(idx) { 0f }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color.White.copy(alpha = 0.78f),
                                        modifier = Modifier.padding(end = 4.dp),
                                    )
                                }
                                Slider(
                                    value = db,
                                    onValueChange = { v ->
                                        val next = dspState.eqBandsDb.toMutableList()
                                        if (idx in next.indices) {
                                            next[idx] = v.roundToInt().toFloat()
                                            onDspChange(dspState.copy(eqPreset = EqPreset.CUSTOM, eqBandsDb = next))
                                        }
                                    },
                                    valueRange = -12f..12f,
                                    modifier = Modifier.weight(1f),
                                    colors = SliderDefaults.colors(
                                        thumbColor = Color.White,
                                        activeTrackColor = VdmLiquidGlassTokens.AccentIndigo,
                                    ),
                                )
                                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                    Text(
                                        text = "${if (db > 0) "+" else ""}${db.roundToInt()}dB",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = VdmLiquidGlassTokens.AccentEmerald,
                                    )
                                }
                            }
                        }
                    }
                }

                // Speed chips
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color.White.copy(alpha = 0.06f),
                    border = VdmLiquidGlassTokens.GlassBorder,
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.player_speed),
                            style = MaterialTheme.typography.labelLarge,
                            color = Color.White,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f).forEach { spd ->
                                FilterChip(
                                    selected = kotlin.math.abs(currentSpeed - spd) < 0.02f,
                                    onClick = { onSelectSpeed(spd) },
                                    label = { Text("${spd}x") },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                )
                            }
                        }
                    }
                }

                // Subtitle Controls
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color.White.copy(alpha = 0.06f),
                    border = VdmLiquidGlassTokens.GlassBorder,
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.player_subtitles),
                            style = MaterialTheme.typography.labelLarge,
                            color = Color.White,
                        )
                        Button(
                            onClick = onLoadSubtitle,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                        ) {
                            Text(stringResource(R.string.player_load_external_subtitle))
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            OutlinedButton(
                                onClick = { onAdjustSubtitleOffset(-500L) },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) { Text("-0.5s") }
                            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                Text(
                                    text = "${if (subtitleOffsetMs >= 0) "+" else ""}${subtitleOffsetMs / 1000.0}s",
                                    color = Color.White,
                                )
                            }
                            OutlinedButton(
                                onClick = { onAdjustSubtitleOffset(500L) },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) { Text("+0.5s") }
                        }
                        OutlinedButton(
                            onClick = onResetSubtitleOffset,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                        ) {
                            Text(stringResource(R.string.player_sub_sync_reset))
                        }
                    }
                }

                Spacer(Modifier.height(4.dp))
            }
        }
    }
}
