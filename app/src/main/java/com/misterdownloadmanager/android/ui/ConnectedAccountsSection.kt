package com.misterdownloadmanager.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ManageAccounts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.misterdownloadmanager.android.R
import com.misterdownloadmanager.android.auth.AccountProvider
import com.misterdownloadmanager.android.auth.ConnectedAccountUiState
import com.misterdownloadmanager.android.ui.theme.LocalVdmColors

@Composable
fun ConnectedAccountsCompactStrip(
    accounts: List<ConnectedAccountUiState>,
    onOpenAccountsDialog: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val vdmColors = LocalVdmColors.current
    val resolvedAccounts = if (accounts.isNotEmpty()) {
        accounts
    } else {
        AccountProvider.entries.map { ConnectedAccountUiState(provider = it) }
    }
    val connectedCount = resolvedAccounts.count { it.isConnected }

    Surface(
        onClick = onOpenAccountsDialog,
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .testTag("downloads_accounts_strip"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.ManageAccounts,
                contentDescription = stringResource(R.string.accounts_section_title),
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = stringResource(R.string.accounts_strip_title),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                resolvedAccounts.forEach { state ->
                    val dotColor = if (state.isConnected) {
                        vdmColors.success
                    } else {
                        MaterialTheme.colorScheme.outline
                    }
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = if (state.isConnected) {
                            vdmColors.success.copy(alpha = 0.12f)
                        } else {
                            MaterialTheme.colorScheme.surfaceContainer
                        },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(dotColor),
                            )
                            Text(
                                text = state.provider.displayName,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (state.isConnected) {
                                    vdmColors.success
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
            Text(
                text = if (connectedCount > 0) {
                    stringResource(R.string.accounts_summary_connected, connectedCount, resolvedAccounts.size)
                } else {
                    stringResource(R.string.btn_connect)
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
        }
    }
}

@Composable
fun ConnectedAccountsQuickDialog(
    accounts: List<ConnectedAccountUiState>,
    onSignInViaBrowser: (AccountProvider) -> Unit,
    onConnectOAuth: (AccountProvider) -> Unit,
    onDisconnect: (AccountProvider) -> Unit,
    onDismiss: () -> Unit,
) {
    val resolvedAccounts = if (accounts.isNotEmpty()) {
        accounts
    } else {
        AccountProvider.entries.map { ConnectedAccountUiState(provider = it) }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.accounts_section_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                resolvedAccounts.forEachIndexed { idx, state ->
                    if (idx > 0) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                    ConnectedAccountProviderRow(
                        state = state,
                        onSignInViaBrowser = { onSignInViaBrowser(state.provider) },
                        onConnectOAuth = { onConnectOAuth(state.provider) },
                        onDisconnect = { onDisconnect(state.provider) },
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("accounts_dialog_close_button"),
            ) {
                Text(stringResource(R.string.btn_dismiss))
            }
        },
    )
}

@Composable
fun ConnectedAccountProviderRow(
    state: ConnectedAccountUiState,
    onSignInViaBrowser: () -> Unit,
    onConnectOAuth: () -> Unit,
    onDisconnect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val vdmColors = LocalVdmColors.current
    val providerTitle = when (state.provider) {
        AccountProvider.GOOGLE -> stringResource(R.string.account_google)
        AccountProvider.FACEBOOK -> stringResource(R.string.account_facebook)
        AccountProvider.INSTAGRAM -> stringResource(R.string.account_instagram)
    }
    val statusText = when {
        state.isOAuthConnected && state.hasBrowserSession ->
            stringResource(
                R.string.account_status_oauth_browser,
                state.accountLabel ?: stringResource(R.string.account_connected),
            )
        state.isOAuthConnected -> stringResource(R.string.account_status_oauth)
        state.hasBrowserSession -> {
            val hint = state.accountLabel
            if (!hint.isNullOrBlank()) {
                stringResource(R.string.account_status_browser_hint, hint)
            } else {
                stringResource(R.string.account_status_browser)
            }
        }
        else -> stringResource(R.string.account_not_connected)
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = providerTitle,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (state.isConnected) vdmColors.success else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (state.isConnected) {
                Spacer(Modifier.width(8.dp))
                OutlinedButton(
                    onClick = onDisconnect,
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                    ),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("${state.provider.id}_disconnect_button"),
                ) {
                    Text(
                        text = stringResource(R.string.btn_disconnect),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        if (!state.isConnected) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onSignInViaBrowser,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("${state.provider.id}_browser_signin_button"),
                ) {
                    Text(
                        text = stringResource(R.string.btn_sign_in_browser),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (state.oauthConfiguredInSecrets) {
                    OutlinedButton(
                        onClick = onConnectOAuth,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("${state.provider.id}_oauth_button"),
                    ) {
                        Text(
                            text = stringResource(R.string.btn_connect_oauth),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}
