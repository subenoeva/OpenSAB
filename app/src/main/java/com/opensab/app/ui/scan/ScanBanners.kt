package com.opensab.app.ui.scan

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Error
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.unit.dp
import com.opensab.app.R
import com.opensab.app.ui.common.ConnectionProblem
import com.opensab.app.ui.common.ConnectionProblemCard
import com.opensab.app.ui.common.ConnectionProblemIntent
import com.opensab.app.ui.common.OpenSabShapes
import com.opensab.app.ui.common.PermissionNotice

/** What goes above the scan list, first what stops the rider from connecting. */
@Composable
internal fun ScanBanners(
    problem: ConnectionProblem?,
    onProblemIntent: (ConnectionProblemIntent) -> Unit,
    setup: @Composable () -> Unit,
    update: @Composable () -> Unit
) {
    if (problem != null) {
        Spacer(modifier = Modifier.height(8.dp))
        ConnectionProblemCard(problem, onProblemIntent)
    }
    setup()
    update()
}

@Composable
internal fun PermissionsBanner(onGrant: () -> Unit) {
    PermissionNotice(
        title = stringResource(R.string.scan_permissions_banner_title),
        body = stringResource(R.string.scan_permissions_banner_desc),
        action = stringResource(R.string.permission_grant_button),
        onAction = onGrant
    )
}

@Composable
internal fun ErrorBanner(
    message: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    /** Offered under the message when that is where the way out starts. */
    onOpenBluetoothSettings: (() -> Unit)? = null
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = OpenSabShapes.Banner,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.35f)),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.Error,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onErrorContainer
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column {
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                    if (onOpenBluetoothSettings != null) {
                        TextButton(
                            onClick = onOpenBluetoothSettings,
                            colors = ButtonDefaults.textButtonColors(
                                contentColor = MaterialTheme.colorScheme.onErrorContainer
                            )
                        ) {
                            Text(stringResource(R.string.connection_problem_open_bluetooth))
                        }
                    }
                }
            }
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(40.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = stringResource(R.string.cd_dismiss),
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}
