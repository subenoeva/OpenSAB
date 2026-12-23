package com.opensab.app.ui.safety

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.opensab.app.source.safety.CrashAlertScreens
import com.opensab.app.theme.OpenSABTheme
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.cluster.safety.CrashAlertController
import com.opensab.cluster.safety.CrashAlertState
import com.opensab.sab.session.SabSessions
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.flow.combine

/**
 * The crash countdown over the lock screen, opened by the notification's full-screen intent.
 *
 * It only shows [CrashAlertController.alert], as [SosEmergencyOverlay] does in the app. Leaving it cancels
 * nothing: the notification is still there. It closes itself when there is no alert.
 */
@AndroidEntryPoint
class CrashAlertActivity : ComponentActivity() {

    @Inject
    lateinit var controller: CrashAlertController

    @Inject
    lateinit var screens: CrashAlertScreens

    @Inject
    lateinit var sabSessions: SabSessions

    @Inject
    lateinit var projectionMirror: ProjectionMirror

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
        val handlebar = combine(sabSessions.state, projectionMirror.state, ::isHandlebarHeard)
        setContent {
            val handlebarHeard by handlebar.collectAsStateWithLifecycle(initialValue = false)
            val alert by controller.alert.collectAsStateWithLifecycle()
            TellAlertIsInFront(screens, alert)
            LaunchedEffect(alert) { if (alert.state is CrashAlertState.Idle) finish() }
            OpenSABTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = SosBackground) {
                    SosEmergencyOverlay(
                        alert = alert,
                        handlebarHeard = handlebarHeard,
                        onCancel = { runId, isSimulation -> controller.cancelIfCurrent(runId, simulationOnly = isSimulation) },
                        onDismiss = { runId -> controller.dismissIfCurrent(runId) },
                    )
                }
            }
        }
    }

    companion object {
        fun intent(context: Context): Intent = Intent(context, CrashAlertActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    }
}
