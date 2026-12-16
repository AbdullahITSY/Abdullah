package com.misterdownloadmanager.android.ui

import android.app.TimePickerDialog
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.misterdownloadmanager.android.Alarms
import com.misterdownloadmanager.android.R
import com.misterdownloadmanager.android.data.DownloadEntity
import com.misterdownloadmanager.android.data.DownloadStatus
import com.misterdownloadmanager.android.data.QueueEntity
import com.misterdownloadmanager.android.ui.theme.LocalVdmColors
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QueuesScreen(
    queues: List<QueueEntity>,
    downloads: List<DownloadEntity>,
    onStartQueue: (String) -> Unit,
    onStopQueue: (String) -> Unit,
    onToggleSchedule: (QueueEntity, Boolean, Int, Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val exactAllowed = Alarms.exactAllowed(context)

    Box(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 840.dp)
                .align(Alignment.TopCenter),
        ) {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.nav_queues),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                ),
            )

            LazyColumn(
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (!exactAllowed) {
                    item {
                        ExactAlarmWarningCard(
                            onGrant = { Alarms.ask(context) },
                        )
                    }
                }

                items(queues, key = { it.id }) { queue ->
                    val queueItems = downloads.filter { it.queueId == queue.id }
                    val pendingCount = queueItems.count { it.status != DownloadStatus.COMPLETED }
                    val runningCount = queueItems.count {
                        it.status == DownloadStatus.RUNNING || it.status == DownloadStatus.MUXING
                    }

                    QueueCard(
                        queue = queue,
                        totalCount = queueItems.size,
                        pendingCount = pendingCount,
                        runningCount = runningCount,
                        onStart = { onStartQueue(queue.id) },
                        onStop = { onStopQueue(queue.id) },
                        onPickTime = {
                            TimePickerDialog(
                                context,
                                R.style.Theme_Mdm_TimePicker,
                                { _, hour, minute ->
                                    onToggleSchedule(queue, true, hour, minute)
                                },
                                queue.startHour,
                                queue.startMinute,
                                true,
                            ).show()
                        },
                        onToggleSchedule = { enabled ->
                            onToggleSchedule(queue, enabled, queue.startHour, queue.startMinute)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun ExactAlarmWarningCard(onGrant: () -> Unit) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.errorContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.WarningAmber,
                contentDescription = stringResource(R.string.exact_alarms_disabled_title),
                tint = MaterialTheme.colorScheme.onErrorContainer,
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.exact_alarms_disabled_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
                Text(
                    text = stringResource(R.string.exact_alarms_disabled_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
            OutlinedButton(
                onClick = onGrant,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("grant_exact_alarm_button"),
            ) {
                Text(stringResource(R.string.btn_allow))
            }
        }
    }
}

@Composable
private fun QueueCard(
    queue: QueueEntity,
    totalCount: Int,
    pendingCount: Int,
    runningCount: Int,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onPickTime: () -> Unit,
    onToggleSchedule: (Boolean) -> Unit,
) {
    val vdmColors = LocalVdmColors.current
    val timeText = String.format(Locale.US, "%02d:%02d", queue.startHour, queue.startMinute)
    val queueTitle = when (queue.id) {
        "main" -> stringResource(R.string.queue_main_name)
        "scheduled" -> stringResource(R.string.queue_night_name)
        else -> queue.name
    }

    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("queue_card_${queue.id}"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = queueTitle,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = stringResource(R.string.queue_counts_summary, totalCount, pendingCount, runningCount),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                if (runningCount > 0 || queue.isActive) {
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = vdmColors.success.copy(alpha = 0.16f),
                    ) {
                        Text(
                            text = stringResource(R.string.queue_running_badge),
                            style = MaterialTheme.typography.labelSmall,
                            color = vdmColors.success,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                OutlinedButton(
                    onClick = onPickTime,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("queue_time_${queue.id}"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Schedule,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.queue_start_at, timeText))
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Alarm,
                        contentDescription = stringResource(R.string.nav_queues),
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Switch(
                        checked = queue.startEnabled,
                        onCheckedChange = onToggleSchedule,
                        modifier = Modifier.testTag("queue_schedule_switch_${queue.id}"),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = onStop,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("stop_queue_${queue.id}"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Stop,
                        contentDescription = stringResource(R.string.btn_stop_queue),
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.btn_stop_queue))
                }

                Button(
                    onClick = onStart,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = vdmColors.go,
                        contentColor = vdmColors.onGo,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("start_queue_${queue.id}"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.PlayArrow,
                        contentDescription = stringResource(R.string.btn_start_queue),
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.btn_start_queue), fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}
