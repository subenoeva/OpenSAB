package com.opensab.app.ui.garage

import android.content.res.Configuration
import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Garage
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.opensab.app.R
import com.opensab.app.theme.OpenSABTheme
import com.opensab.app.theme.SignalBlueLight
import com.opensab.app.ui.common.LocalSosShown
import com.opensab.app.ui.common.OpenSabCard
import com.opensab.app.ui.riding.SafeHoldButton
import com.opensab.cluster.garage.GarageReference
import com.opensab.cluster.garage.GarageStatus
import com.opensab.cluster.garage.GarageView

/** The garage on the dashboard: which action, the button that is held and what became of it. */
@Composable
internal fun GarageHoldCard(
    panel: GaragePanel,
    onChoose: (id: String) -> Unit,
    onConfirm: (GarageView) -> Unit,
    modifier: Modifier = Modifier,
    severalFingers: () -> Boolean = { false },
    clock: () -> Long = SystemClock::elapsedRealtime
) {
    OpenSabCard(modifier) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                text = stringResource(R.string.cluster_header_garage),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() }
            )
            if (panel.choices.isNotEmpty()) {
                if (panel.choices.none { it.chosen }) {
                    Text(stringResource(R.string.garage_choose), style = MaterialTheme.typography.bodyLarge)
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    panel.choices.forEach { choice ->
                        key(choice.id) {
                            FilterChip(
                                selected = choice.chosen,
                                onClick = { onChoose(choice.id) },
                                label = { Text(listOfNotNull(nameOf(choice.name), choice.number).joinToString(" ")) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                    }
                }
            }
            // The result takes the place of the button until there is another one, so nothing on the screen
            // jumps from under the finger, and then it goes above it.
            panel.feedback?.let {
                Box(if (panel.offer == null) Modifier.heightIn(min = 128.dp) else Modifier, Alignment.CenterStart) {
                    GarageFeedbackText(it, MaterialTheme.typography.titleMedium)
                }
            }
            panel.offer?.let { offer ->
                offer.radiusMeters?.let {
                    Text(
                        text = stringResource(R.string.settings_garage_geofence_badge, it),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                GarageHoldButton(offer, onConfirm, severalFingers = severalFingers, clock = clock)
            }
        }
    }
}

/**
 * Sends [offer] once it has been held for [GARAGE_HOLD_MILLIS]. The finger has to come down on the
 * same offer that goes out: another one, turning the phone, an alert or another window on top make it
 * another button, however short they are.
 */
@Composable
internal fun GarageHoldButton(
    offer: GarageView,
    onConfirm: (GarageView) -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 96.dp,
    severalFingers: () -> Boolean = { false },
    clock: () -> Long = SystemClock::elapsedRealtime
) {
    val covered = LocalSosShown.current || !LocalWindowInfo.current.isWindowFocused
    val name = nameOf(offer.name)
    key(offer.reference, LocalConfiguration.current.orientation, covered) {
        SafeHoldButton(
            label = stringResource(R.string.garage_hold, name),
            confirmLabel = stringResource(R.string.garage_confirm, name),
            icon = Icons.Filled.Garage,
            color = SignalBlueLight,
            onHeld = { _, _ -> onConfirm(offer) },
            about = offer.reference,
            holdMillis = GARAGE_HOLD_MILLIS,
            interrupted = { covered || severalFingers() },
            clock = clock,
            modifier = modifier.fillMaxWidth().height(height)
        )
    }
}

/** Said aloud too: nothing else tells the rider how it went. */
@Composable
internal fun GarageFeedbackText(feedback: GarageFeedback, style: TextStyle, modifier: Modifier = Modifier) {
    Text(
        text = stringResource(R.string.garage_outcome, nameOf(feedback.name), stringResource(feedback.outcome.labelRes)),
        style = style,
        fontWeight = FontWeight.Bold,
        modifier = modifier.semantics { liveRegion = LiveRegionMode.Polite }
    )
}

@Composable
private fun nameOf(name: String): String = name.ifBlank { stringResource(R.string.cluster_header_garage) }

@Preview(name = "Light", showBackground = true)
@Preview(name = "Dark", uiMode = Configuration.UI_MODE_NIGHT_YES, showBackground = true)
@Preview(name = "Large font", widthDp = 360, fontScale = 2f, locale = "de", showBackground = true)
@Composable
private fun GarageHoldCardPreview() {
    OpenSABTheme {
        GarageHoldCard(
            panel = GaragePanel(
                offer = GarageView(GarageReference(), "Door", 150, GarageStatus.READY),
                choices = listOf(GarageChoice("a", "Door", null, true), GarageChoice("b", "Street gate", null, false)),
                feedback = GarageFeedback("Door", GarageOutcome.UNCERTAIN)
            ),
            onChoose = {},
            onConfirm = {}
        )
    }
}
