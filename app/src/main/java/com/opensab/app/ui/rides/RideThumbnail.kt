package com.opensab.app.ui.rides

import androidx.compose.foundation.layout.Spacer
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import com.opensab.app.ui.rides.map.RouteGeometry
import com.opensab.domain.geo.LatLon

/** The [lines] of a ride's preview from its summary, drawn without opening its track. */
@Composable
fun RideThumbnail(lines: List<List<LatLon>>, modifier: Modifier = Modifier) {
    val line = MaterialTheme.colorScheme.primary
    val halo = Color.Black.copy(alpha = 0.35f)
    // Fitted once per size: a list scrolling past redraws the cached path, never refits it.
    Spacer(
        modifier.drawWithCache {
            if (lines.isEmpty()) return@drawWithCache onDrawBehind {}
            val margin = size.minDimension * 0.16f
            val projection = RouteGeometry.fit(lines.flatten(), size.width, size.height, margin)
            val screen = lines.map { it.map(projection::project) }
            val path = Path().apply {
                for (points in screen) {
                    moveTo(points[0].x, points[0].y)
                    for (i in 1 until points.size) lineTo(points[i].x, points[i].y)
                }
            }
            val stroke = size.minDimension * 0.055f
            val haloStroke = Stroke(width = stroke * 1.9f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            val lineStroke = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round)
            val dot = size.minDimension * 0.06f
            val start = screen.first().first().let { Offset(it.x, it.y) }
            val end = screen.last().last().let { Offset(it.x, it.y) }
            onDrawBehind {
                drawPath(path, halo, style = haloStroke)
                drawPath(path, line, style = lineStroke)
                drawCircle(Color.White, radius = dot * 1.35f, center = start)
                drawCircle(Color(0xFF00C853), radius = dot, center = start)
                drawCircle(Color.White, radius = dot * 1.35f, center = end)
                drawCircle(Color(0xFFE53935), radius = dot, center = end)
            }
        },
    )
}
