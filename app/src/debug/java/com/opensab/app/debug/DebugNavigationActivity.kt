package com.opensab.app.debug

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import com.opensab.app.debug.scenario.NavigationScenario
import com.opensab.app.debug.scenario.NavigationScenarioHost
import com.opensab.app.theme.OpenSABTheme
import com.opensab.app.ui.navigation.OutsideRequest
import com.opensab.app.ui.riding.keepScreenOnWhile

/**
 * The navigation the app ships, with a motorcycle that does what the [EXTRA_STEP] of each intent says,
 * which is the name of a [NavigationScenario.Step]. [EXTRA_RIDE] does what the notice of a saved ride does.
 */
class DebugNavigationActivity : ComponentActivity() {

    val scenario by viewModels<NavigationScenario>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) follow(intent)
        keepScreenOnWhile(scenario.keepsScreenOn)
        setContent {
            OpenSABTheme {
                Surface(Modifier.fillMaxSize()) { NavigationScenarioHost(scenario, exit = ::finish) }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        follow(intent)
    }

    private fun follow(intent: Intent) {
        intent.getStringExtra(EXTRA_RIDE)?.let { scenario.ask(OutsideRequest.Ride(it)) }
        intent.getStringExtra(EXTRA_STEP)?.let { scenario.perform(NavigationScenario.Step.valueOf(it.uppercase())) }
    }

    companion object {
        const val EXTRA_STEP = "step"
        const val EXTRA_RIDE = "ride"
    }
}
