package com.opensab.app.ui.safety

import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.view.DisplayCutout
import android.view.RoundedCorner
import android.view.View
import android.view.WindowManager
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path as OutlinePath
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toIntSize

/** One value for each corner, as they are on the screen in any language. */
internal data class Corners<T>(val topLeft: T, val topRight: T, val bottomRight: T, val bottomLeft: T)

/** What the camera takes from one side: it starts [from] pixels away from the edge, and is over at [depth]. */
internal data class SideCutout(val from: Int, val depth: Int)

/** What the phone says of its own shape. All of it may be missing, and then the frame guesses. */
internal data class ScreenShape(
    val window: IntRect? = null,
    val display: IntRect? = null,
    /** Null or zero where the phone does not say. */
    val radii: Corners<Int?> = Corners(null, null, null, null),
    val left: SideCutout? = null,
    val top: SideCutout? = null,
    val right: SideCutout? = null,
    val bottom: SideCutout? = null,
)

/**
 * The line of the frame, along its middle.
 *
 * It keeps [SosFrameGap] away from the edge all the way round, corners included, because the glass may be
 * rounder than what the phone says. A corner has the curve of the screen only when it is one of the
 * screen: that of a split window, or one whose side makes way for the camera, has [SosFrameRadius]. So has
 * one the phone says nothing of, and it is round enough to clear the roundest phones. That curve would
 * cross the clock and the icons of a status bar, [statusBar] pixels high, so it then goes under them.
 */
internal fun sosFrameLine(size: IntSize, shape: ScreenShape, statusBar: Int, density: Density): RoundRect = with(density) {
    val gap = SosFrameGap.toPx()
    val half = SosFrameWidth.toPx() / 2
    fun inset(cutout: SideCutout?) = if (cutout == null || cutout.from > gap + 2 * half) 0f else cutout.depth.toFloat()
    val left = inset(shape.left)
    val right = inset(shape.right)
    val bottom = inset(shape.bottom)
    val camera = inset(shape.top)

    val window = shape.window?.takeIf { it.size == size }
    val display = shape.display
    fun known(said: Int?, isOfTheScreen: (IntRect, IntRect) -> Boolean): Int? =
        said?.takeIf { it > 0 && window != null && display != null && isOfTheScreen(window, display) }
    val topLeft = known(shape.radii.topLeft) { w, d -> left + camera == 0f && w.left == d.left && w.top == d.top }
    val topRight = known(shape.radii.topRight) { w, d -> right + camera == 0f && w.right == d.right && w.top == d.top }
    val bottomRight = known(shape.radii.bottomRight) { w, d -> right + bottom == 0f && w.right == d.right && w.bottom == d.bottom }
    val bottomLeft = known(shape.radii.bottomLeft) { w, d -> left + bottom == 0f && w.left == d.left && w.bottom == d.bottom }
    val top = if (topLeft != null && topRight != null) 0f else maxOf(camera, statusBar.toFloat())
    fun curve(known: Int?, moved: Boolean = false): CornerRadius {
        val outer = if (known != null && !moved) known - gap else SosFrameRadius.toPx()
        return CornerRadius((outer - half).coerceAtLeast(0f))
    }
    RoundRect(
        left = left + gap + half,
        top = top + gap + half,
        right = size.width - right - gap - half,
        bottom = size.height - bottom - gap - half,
        topLeftCornerRadius = curve(topLeft, moved = top > 0f),
        topRightCornerRadius = curve(topRight, moved = top > 0f),
        bottomRightCornerRadius = curve(bottomRight),
        bottomLeftCornerRadius = curve(bottomLeft),
    )
}

/** Only paint: it takes no room, and nothing that goes wrong with it keeps the alert from being there. */
@Composable
internal fun Modifier.sosFrame(): Modifier {
    val view = LocalView.current
    val statusBars = WindowInsets.statusBars
    return drawBehind {
        // Read as it is drawn: by then the window has its insets, and a rotation draws again.
        val line = sosFrameLine(size.toIntSize(), screenShapeOf(view), statusBars.getTop(this), this)
        drawPath(
            path = OutlinePath().apply { addRoundRect(line) },
            color = SosFrameColor,
            style = Stroke(SosFrameWidth.toPx()),
        )
    }
}

private fun screenShapeOf(view: View): ScreenShape = runCatching {
    val insets = view.rootWindowInsets
    if (insets == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return ScreenShape()
    val shape = insets.displayCutout?.let { cutoutShape(it, view.rootView.width, view.rootView.height) } ?: ScreenShape()
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) shape else shape.withCorners(view, insets)
}.getOrDefault(ScreenShape())

@RequiresApi(Build.VERSION_CODES.S)
private fun ScreenShape.withCorners(view: View, insets: android.view.WindowInsets): ScreenShape {
    val windows = view.context.getSystemService(WindowManager::class.java)
    fun radius(position: Int) = insets.getRoundedCorner(position)?.radius
    return copy(
        window = windows.currentWindowMetrics.bounds.toIntRect(),
        display = windows.maximumWindowMetrics.bounds.toIntRect(),
        radii = Corners(
            topLeft = radius(RoundedCorner.POSITION_TOP_LEFT),
            topRight = radius(RoundedCorner.POSITION_TOP_RIGHT),
            bottomRight = radius(RoundedCorner.POSITION_BOTTOM_RIGHT),
            bottomLeft = radius(RoundedCorner.POSITION_BOTTOM_LEFT),
        ),
    )
}

/** A hole in the screen has glass around it, but its rectangle goes to the edge: from API 31 its outline tells. */
@RequiresApi(Build.VERSION_CODES.P)
private fun cutoutShape(cutout: DisplayCutout, width: Int, height: Int): ScreenShape {
    val outline = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) cutout.cutoutPath else null
    fun seen(side: Rect): RectF {
        val seen = RectF(side)
        if (outline == null) return seen
        val path = Path().apply { addRect(seen, Path.Direction.CW) }
        path.op(outline, Path.Op.INTERSECT)
        if (!path.isEmpty) path.computeBounds(seen, true)
        return seen
    }
    var shape = ScreenShape()
    // Before API 29 it does not say which side each one is on.
    val sides = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        listOf(cutout.boundingRectLeft, cutout.boundingRectTop, cutout.boundingRectRight, cutout.boundingRectBottom)
    } else {
        val all = cutout.boundingRects
        listOf(
            all.firstOrNull { cutout.safeInsetLeft > 0 && it.left == 0 },
            all.firstOrNull { cutout.safeInsetTop > 0 && it.top == 0 },
            all.firstOrNull { cutout.safeInsetRight > 0 && it.right == width },
            all.firstOrNull { cutout.safeInsetBottom > 0 && it.bottom == height },
        )
    }.map { side -> side?.takeUnless { it.isEmpty } }
    sides[0]?.let { shape = shape.copy(left = SideCutout(seen(it).left.toInt(), cutout.safeInsetLeft)) }
    sides[1]?.let { shape = shape.copy(top = SideCutout(seen(it).top.toInt(), cutout.safeInsetTop)) }
    sides[2]?.let { shape = shape.copy(right = SideCutout((width - seen(it).right).toInt(), cutout.safeInsetRight)) }
    sides[3]?.let { shape = shape.copy(bottom = SideCutout((height - seen(it).bottom).toInt(), cutout.safeInsetBottom)) }
    return shape
}

private fun Rect.toIntRect() = IntRect(left, top, right, bottom)

internal val SosFrameWidth = 4.dp
internal val SosFrameGap = 3.dp
internal val SosFrameRadius = 40.dp
private val SosFrameColor = Color(0xFFDC2626)
