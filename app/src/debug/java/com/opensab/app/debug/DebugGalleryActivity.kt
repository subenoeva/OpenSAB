package com.opensab.app.debug

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import com.opensab.app.debug.scenario.MotoJourney
import com.opensab.app.debug.scenario.MotoJourneyHost
import com.opensab.app.debug.scenario.SosScenario
import com.opensab.app.debug.scenario.SosScenarioHost
import com.opensab.app.debug.scenario.UiScenario
import com.opensab.app.debug.scenario.UiScenarioHost
import com.opensab.app.debug.setup.SetupPrototype
import com.opensab.app.debug.setup.SetupPrototypeHost
import com.opensab.app.theme.OpenSABTheme
import com.opensab.app.ui.common.BodyStyleIconGrid
import com.opensab.app.ui.preview.PreviewMockData
import com.opensab.app.ui.scan.ClusterQuestionDialog
import com.opensab.app.ui.settings.VehicleProfileDialog

/**
 * Shows one composable on a real device, for the screens a Preview cannot put on an emulator.
 * Picked by the `screen` extra: `icons`, `cluster_question`, `profile_dialog`, `setup` (the assistant for
 * somebody new), `setup_update` (with settings already changed), `moto_journey`, a
 * [UiScenario.id] or a [SosScenario.id]. The journey moves with the `step` extra of a later intent to the same activity,
 * which is the name of a [MotoJourney.Step].
 */
class DebugGalleryActivity : ComponentActivity() {

    private val journey by viewModels<MotoJourney>()
    private val setup by viewModels<SetupPrototype>()

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(EXTRA_STEP)?.let { journey.perform(MotoJourney.Step.valueOf(it.uppercase())) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val screen = intent.getStringExtra(EXTRA_SCREEN) ?: SCREEN_ICONS
        setContent {
            OpenSABTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    when (screen) {
                        SCREEN_ICONS -> BodyStyleIconGrid(modifier = Modifier.safeDrawingPadding())
                        SCREEN_CLUSTER_QUESTION -> ClusterQuestionDialog(onAnswer = {}, onDismiss = {})
                        SCREEN_PROFILE_DIALOG -> VehicleProfileDialog(
                            vehicle = PreviewMockData.sampleVehicle1,
                            onSave = {},
                            onDismiss = {}
                        )
                        SCREEN_SETUP, SCREEN_SETUP_UPDATE -> {
                            val isUpdate = screen == SCREEN_SETUP_UPDATE
                            setup.start(isUpdate, intent.getIntExtra(EXTRA_PAGE, 0))
                            SetupPrototypeHost(setup, isUpdate, onClose = ::finish)
                        }
                        SCREEN_MOTO_JOURNEY -> MotoJourneyHost(journey)
                        else -> {
                            val scenario = UiScenario.byId(screen)
                            val sos = SosScenario.byId(screen)
                            when {
                                scenario != null -> UiScenarioHost(scenario)
                                sos != null -> SosScenarioHost(sos)
                                else -> Text("Unknown screen: $screen", modifier = Modifier.safeDrawingPadding())
                            }
                        }
                    }
                }
            }
        }
    }

    companion object {
        const val EXTRA_SCREEN = "screen"
        const val EXTRA_PAGE = "page"
        const val EXTRA_STEP = "step"
        const val SCREEN_MOTO_JOURNEY = "moto_journey"
        const val SCREEN_SETUP = "setup"
        const val SCREEN_SETUP_UPDATE = "setup_update"
        const val SCREEN_ICONS = "icons"
        const val SCREEN_CLUSTER_QUESTION = "cluster_question"
        const val SCREEN_PROFILE_DIALOG = "profile_dialog"
    }
}
