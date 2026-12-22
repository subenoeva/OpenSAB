package com.opensab.app.ui.common

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.opensab.app.theme.SignalGreenDark
import com.opensab.app.theme.SignalGreenLight

/** Shared geometry tokens for OpenSAB's cockpit / telemetry UI. */
object OpenSabShapes {
    val Card: Shape = RoundedCornerShape(20.dp)
    val Banner: Shape = RoundedCornerShape(16.dp)
    val Control: Shape = RoundedCornerShape(14.dp)
}

/** Semantic "connected / OK" green adapted to the active theme's background luminance. */
val ColorScheme.signalGreen: Color
    get() = if (background.luminance() < 0.5f) SignalGreenDark else SignalGreenLight

@Composable
fun openSabBorder(alpha: Float = 0.30f): BorderStroke =
    BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = alpha))

/**
 * Standard 20 dp cockpit card used across Rides, Settings, Scan, Dashboard, Permissions and
 * Sessions so every screen shares the same surface hierarchy and hairline border.
 */
@Composable
fun OpenSabCard(
    modifier: Modifier = Modifier,
    elevated: Boolean = false,
    containerColor: Color = if (elevated) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surfaceContainer,
    border: BorderStroke = openSabBorder(),
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    if (onClick != null) {
        Surface(
            onClick = onClick,
            modifier = modifier.fillMaxWidth(),
            shape = OpenSabShapes.Card,
            color = containerColor,
            border = border,
            content = content,
        )
    } else {
        Surface(
            modifier = modifier.fillMaxWidth(),
            shape = OpenSabShapes.Card,
            color = containerColor,
            border = border,
            content = content,
        )
    }
}

/** Unified card section header: primary 18 dp icon + bold onSurface title. */
@Composable
fun OpenSabSectionHeader(
    title: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        trailing?.invoke()
    }
}

/** A missing permission: what it costs and the one button that leads to granting it. */
@Composable
internal fun PermissionNotice(
    title: String,
    body: String,
    action: String,
    onAction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    OpenSabCard(modifier = modifier) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
                text = body,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Button(onClick = onAction, shape = OpenSabShapes.Control) {
                Text(action)
            }
        }
    }
}
