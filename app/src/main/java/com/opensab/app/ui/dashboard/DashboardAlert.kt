package com.opensab.app.ui.dashboard

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.opensab.app.R
import com.opensab.app.source.safety.CrashAlertText
import com.opensab.app.ui.common.OpenSabShapes
import com.opensab.cluster.safety.AlertRunId
import com.opensab.cluster.safety.AlertSnapshot

/**
 * A crash alert in place of the dashboard, with the one button that ends it. It comes from the
 * controller and not from the mirror, so it is there whatever the motorcycle is showing.
 *
 * The button is out of the scroll and belongs to the alert it was drawn for. The seconds passing keep
 * it; a finger that came down on another alert, or on what was here before, lifts on nothing.
 */
@Composable
internal fun DashboardAlert(alert: AlertSnapshot, onCancel: (AlertRunId) -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    Column(modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(
            modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = CrashAlertText.title(context, alert.state),
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )
            Text(
                text = CrashAlertText.body(context, alert.state),
                style = MaterialTheme.typography.titleLarge,
                textAlign = TextAlign.Center
            )
        }
        val runId = alert.runId?.takeIf { alert.state.isCancellable }
        if (runId != null) key(runId) {
            Button(
                onClick = { onCancel(runId) },
                shape = OpenSabShapes.Card,
                modifier = Modifier.fillMaxWidth().heightIn(min = 96.dp)
            ) {
                Text(
                    text = stringResource(
                        if (alert.state.isSimulationState()) R.string.riding_cancel_test else R.string.riding_cancel_sos
                    ),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}
