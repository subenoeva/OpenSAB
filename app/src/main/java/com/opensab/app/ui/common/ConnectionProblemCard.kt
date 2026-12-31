package com.opensab.app.ui.common

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.opensab.app.R
import com.opensab.app.ui.dashboard.labelRes
import com.opensab.app.ui.scan.resolved
import com.opensab.sab.session.ConnectionStep
import timber.log.Timber

/** Why a connection nobody was watching failed, and the one thing to do about it. */
@Composable
internal fun ConnectionProblemCard(
    problem: ConnectionProblem,
    onIntent: (ConnectionProblemIntent) -> Unit,
    modifier: Modifier = Modifier
) {
    OpenSabCard(modifier = modifier) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.connection_problem_title, problem.vehicleName),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = { onIntent(ConnectionProblemIntent.Dismiss(problem.attempt)) },
                    modifier = Modifier.size(40.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = stringResource(R.string.cd_dismiss),
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
            Text(
                modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
                text = problem.error.resolved(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (problem.retrying) {
                RetryProgress(problem.step)
            } else {
                when (problem.action) {
                    ConnectionProblemAction.OpenBluetoothSettings -> ActionButton(
                        label = stringResource(R.string.connection_problem_open_bluetooth),
                        onClick = { onIntent(ConnectionProblemIntent.OpenBluetoothSettings) }
                    )
                    ConnectionProblemAction.Retry -> ActionButton(
                        label = stringResource(R.string.connection_problem_retry),
                        onClick = { onIntent(ConnectionProblemIntent.RetryConnection(problem.attempt)) }
                    )
                    ConnectionProblemAction.PairAgain -> ActionButton(
                        label = stringResource(R.string.connection_problem_pair_again),
                        onClick = { onIntent(ConnectionProblemIntent.PairAgain(problem.attempt)) }
                    )
                }
            }
        }
    }
}

@Composable
private fun ActionButton(label: String, onClick: () -> Unit) {
    Button(onClick = onClick, shape = OpenSabShapes.Control) {
        Text(label)
    }
}

@Composable
private fun RetryProgress(step: ConnectionStep?) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
        Text(
            text = stringResource((step ?: ConnectionStep.NEGOTIATING_MTU).labelRes()),
            style = MaterialTheme.typography.bodySmall
        )
    }
}

/** Where the rider removes a motorcycle Android still has paired. */
internal fun Context.openBluetoothSettings() {
    try {
        startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
    } catch (e: ActivityNotFoundException) {
        Timber.w(e, "This phone has no Bluetooth settings screen")
    }
}
