package com.opensab.app.ui.rides.map

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SportsScore
import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * What a marker on a ride's map is, said by its icon and not by a colour: the route is already
 * coloured green to red by its metric, and a legend was needed to tell the dots apart from it.
 * Null for the cursor, which stays a plain dot.
 */
val SceneMarkerKind.icon: ImageVector?
    get() = when (this) {
        SceneMarkerKind.START -> Icons.Rounded.PlayArrow
        SceneMarkerKind.END -> Icons.Rounded.SportsScore
        SceneMarkerKind.STOP -> Icons.Rounded.Pause
        SceneMarkerKind.BOOKMARK -> Icons.Rounded.Bookmark
        SceneMarkerKind.CURSOR -> null
    }

/** How wide a marker of [kind] is drawn: the ends stand out, the stops sit smaller along the way. */
fun SceneMarkerKind.badgeSize(): Dp = if (this == SceneMarkerKind.STOP) 20.dp else 26.dp

/** One painter per marker kind that has an icon, for the engines that draw the badges themselves. */
@Composable
fun rememberMarkerPainters(): Map<SceneMarkerKind, Painter> = buildMap {
    for (kind in SceneMarkerKind.entries) {
        val vector = kind.icon ?: continue
        put(kind, rememberVectorPainter(vector))
    }
}

/** A white disc ringed by a soft shadow, with [painter] in dark ink: legible over streets, imagery and the own trace. */
fun DrawScope.markerBadge(painter: Painter, center: Offset, diameterPx: Float) {
    val radius = diameterPx / 2f
    drawCircle(MARKER_SHADOW, radius + diameterPx * 0.06f, center)
    drawCircle(MARKER_FILL, radius, center)
    drawCircle(MARKER_RING, radius, center, style = Stroke(diameterPx * 0.04f))
    val glyph = diameterPx * 0.64f
    translate(center.x - glyph / 2f, center.y - glyph / 2f) {
        with(painter) { draw(Size(glyph, glyph), colorFilter = ColorFilter.tint(MARKER_INK)) }
    }
}

private val MARKER_FILL = Color.White
private val MARKER_INK = Color(0xFF1B1B1F)
private val MARKER_RING = Color(0x33000000)
private val MARKER_SHADOW = Color(0x40000000)
