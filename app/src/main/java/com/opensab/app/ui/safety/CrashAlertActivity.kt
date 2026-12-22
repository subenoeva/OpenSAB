package com.opensab.app.ui.safety

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.opensab.app.R
import com.opensab.app.source.safety.CrashAlertText
import com.opensab.app.theme.OpenSABTheme
import com.opensab.cluster.safety.AlertRunId
import com.opensab.cluster.safety.AlertSnapshot
import com.opensab.cluster.safety.CrashAlertController
import com.opensab.cluster.safety.CrashAlertState
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * The crash countdown over the lock screen, opened by the notification's full-screen intent.
 *
 * It only shows [CrashAlertController.alert] and asks it to cancel the one shown. Leaving it cancels
 * nothing: the notification is still there. It closes itself when there is no alert.
 */
@AndroidEntryPoint
class CrashAlertActivity : ComponentActivity() {

    @Inject
    lateinit var controller: CrashAlertController

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // From API 27 the manifest says it.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }
        enableEdgeToEdge()
        setContent {
            val alert by controller.alert.collectAsStateWithLifecycle()
            LaunchedEffect(alert) { if (alert.state is CrashAlertState.Idle) finish() }
            OpenSABTheme {
                CrashAlertScreen(alert) { runId, isSimulation ->
                    controller.cancelIfCurrent(runId, simulationOnly = isSimulation)
                }
            }
        }
    }

    companion object {
        fun intent(context: Context): Intent = Intent(context, CrashAlertActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    }
}

/**
 * [onCancel] gets the run whose button was pressed. The button belongs to that run: its ticks do not
 * disturb a press in progress, and a press that began on one alert dies with it if another takes its
 * place under the finger.
 */
@Composable
internal fun CrashAlertScreen(alert: AlertSnapshot, onCancel: (runId: AlertRunId, isSimulation: Boolean) -> Unit) {
    val state = alert.state
    val runId = alert.runId
    val context = LocalContext.current
    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier.safeDrawingPadding().padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (state !is CrashAlertState.Idle) {
                Text(
                    text = CrashAlertText.title(context, state),
                    style = MaterialTheme.typography.headlineMedium,
                    textAlign = TextAlign.Center,
                )
                if (state is CrashAlertState.Countdown) {
                    Text(text = "${state.secondsRemaining}", style = MaterialTheme.typography.displayLarge)
                }
                Text(
                    text = CrashAlertText.body(context, state),
                    style = MaterialTheme.typography.titleMedium,
                    textAlign = TextAlign.Center,
                )
            }
            if (runId != null && state.isCancellable) {
                key(runId) {
                    Button(
                        onClick = { onCancel(runId, state.isSimulationState()) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError,
                        ),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.crash_alert_cancel),
                            style = MaterialTheme.typography.headlineMedium,
                        )
                    }
                }
            }
        }
    }
}
