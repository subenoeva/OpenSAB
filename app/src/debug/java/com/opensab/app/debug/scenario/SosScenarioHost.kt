package com.opensab.app.debug.scenario

import android.os.SystemClock
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.opensab.app.R
import com.opensab.app.ui.common.AlertDialog
import com.opensab.app.ui.safety.SosHost
import com.opensab.cluster.safety.CrashAlertController
import com.opensab.domain.audio.NoCuePlayer
import com.opensab.domain.message.SmsSendResult
import com.opensab.domain.message.SmsSender
import com.opensab.domain.safety.CrashAlertSettings
import kotlinx.coroutines.delay

/**
 * How a real alert ends, over a dialog that is being edited. [id] is the `screen` extra of
 * `DebugGalleryActivity`. The controller is the real one and the SMS is not: [result] is all there is.
 */
enum class SosScenario(val id: String, internal val result: SmsSendResult) {
    SENT("sos_sent", SmsSendResult.SENT),
    RETRYING("sos_retrying", SmsSendResult.FAILED),
    UNCONFIRMED("sos_unconfirmed", SmsSendResult.UNCERTAIN);

    companion object {
        fun byId(id: String): SosScenario? = entries.find { it.id == id }
    }
}

@Composable
fun SosScenarioHost(scenario: SosScenario) {
    val controller = viewModel { SosHolder(scenario) }.controller
    val alert by controller.alert.collectAsStateWithLifecycle()
    SosHost(
        alert = alert,
        handlebarHeard = false,
        onCancel = { runId, isSimulation -> controller.cancelIfCurrent(runId, simulationOnly = isSimulation) },
        onDismiss = { runId -> controller.dismissIfCurrent(runId) },
    ) {
        var text by rememberSaveable { mutableStateOf("Edited before the alert") }
        AlertDialog(
            onDismissRequest = {},
            title = { Text(scenario.id) },
            text = { OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth()) },
            confirmButton = {
                TextButton(onClick = { controller.startCountdown() }) { Text(stringResource(R.string.crash_alert_title)) }
            },
        )
    }
}

/** Keeps the alert across the Activity a rotation recreates, as the application does with the real one. */
private class SosHolder(scenario: SosScenario) : ViewModel() {
    val controller = CrashAlertController(
        alertScope = viewModelScope,
        smsSender = object : SmsSender {
            override suspend fun send(recipientNumber: String, text: String) = false
            override suspend fun send(
                recipientNumber: String,
                text: String,
                tryCommit: () -> Boolean,
                onDispatchRejected: () -> Unit,
            ): SmsSendResult {
                if (!tryCommit()) return SmsSendResult.FAILED
                delay(SENDING_MILLIS)
                if (scenario.result == SmsSendResult.FAILED) onDispatchRejected()
                return scenario.result
            }
        },
        cuePlayer = NoCuePlayer,
        clockMillis = SystemClock::elapsedRealtime,
        currentSettings = { CrashAlertSettings(enabled = true, emergencyContactPhone = "000", countdownSeconds = 15) },
    )

    private companion object {
        /** Long enough to look at the screen that has no button. */
        const val SENDING_MILLIS = 6_000L
    }
}
