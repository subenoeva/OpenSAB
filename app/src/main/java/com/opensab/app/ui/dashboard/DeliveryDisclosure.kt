package com.opensab.app.ui.dashboard

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.opensab.app.R
import com.opensab.app.ui.dashboard.mirror.color
import com.opensab.app.ui.motion.isMotionReduced
import com.opensab.app.ui.motion.motionOf
import com.opensab.app.ui.motion.unfoldSpec

/**
 * How the link is doing, and on a touch what became of the last page. A new session starts folded:
 * [sessionGeneration] is which one it is.
 */
@Composable
internal fun DeliveryDisclosure(status: SessionStatus, sessionGeneration: Long, modifier: Modifier = Modifier) {
    val reduced = isMotionReduced()
    var open by remember(sessionGeneration) { mutableStateOf(false) }
    val detail = status.detail
    val folding = stringResource(if (open) R.string.vehicle_telemetry_open else R.string.vehicle_telemetry_closed)
    val touch = if (detail == null) {
        Modifier
    } else {
        Modifier.clickable(role = Role.Button) { open = !open }.semantics { stateDescription = folding }
    }
    Column(modifier) {
        Row(
            modifier = Modifier.fillMaxWidth().then(touch).heightIn(min = 64.dp).padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Spacer(Modifier.size(10.dp).background(status.tone.color(), CircleShape))
            Text(
                text = stringResource(status.textRes),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            if (detail != null) {
                key(sessionGeneration) { Chevron(open, reduced) }
            }
        }
        // Another session starts folded, and does not fold what the last one left open.
        if (detail != null) key(sessionGeneration) {
            AnimatedVisibility(
                visible = open,
                enter = if (reduced) EnterTransition.None else expandVertically(unfoldSpec(IntSize.VisibilityThreshold)),
                exit = if (reduced) ExitTransition.None else shrinkVertically(unfoldSpec(IntSize.VisibilityThreshold)),
            ) {
                Column(
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(stringResource(detail.textRes), style = MaterialTheme.typography.bodyMedium)
                    if (detail.trail.isNotEmpty()) {
                        val separator = stringResource(R.string.mirror_state_trail_separator)
                        Text(
                            text = detail.trail.map { stringResource(it) }.joinToString(separator),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Chevron(open: Boolean, reduced: Boolean) {
    val turn = animateFloatAsState(if (open) 180f else 0f, motionOf(reduced, unfoldSpec()), label = "delivery chevron")
    Icon(Icons.Default.ExpandMore, contentDescription = null, modifier = Modifier.graphicsLayer { rotationZ = turn.value })
}
