package com.opensab.app.ui.safety

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

class SosFrameTest {

    private val density = Density(2.625f)
    private val gap = SosFrameGap.value * density.density
    private val half = SosFrameWidth.value * density.density / 2
    private val portrait = IntSize(1080, 2400)
    private val landscape = IntSize(2400, 1080)

    private fun radii(all: Int?) = Corners(all, all, all, all)
    private fun wholeScreen(size: IntSize, radii: Corners<Int?>) =
        IntRect(0, 0, size.width, size.height).let { ScreenShape(window = it, display = it, radii = radii) }

    private fun line(size: IntSize, shape: ScreenShape, statusBar: Int = 0) = sosFrameLine(size, shape, statusBar, density)
    private fun RoundRect.corners() = listOf(topLeftCornerRadius, topRightCornerRadius, bottomRightCornerRadius, bottomLeftCornerRadius)
    private fun guessed() = CornerRadius(SosFrameRadius.value * density.density - half)

    /** The outer edge of the top left corner of the line, from one straight side to the other. */
    private fun RoundRect.outerTopLeft(): List<Offset> {
        val radius = topLeftCornerRadius.x
        val center = Offset(left + radius, top + radius)
        return (0..90 step 5).map { degrees ->
            val angle = PI + degrees * PI / 180
            Offset(center.x + (radius + half) * cos(angle).toFloat(), center.y + (radius + half) * sin(angle).toFloat())
        }
    }

    /** How far inside a glass whose corner has [radius] the nearest point is. */
    private fun List<Offset>.clearanceIn(radius: Float) = minOf { point ->
        if (point.x < radius && point.y < radius) radius - hypot(radius - point.x, radius - point.y) else minOf(point.x, point.y)
    }

    @Test
    fun `the frame keeps the same distance to the curve of the screen all the way round`() {
        for (size in listOf(portrait, landscape)) {
            val frame = line(size, wholeScreen(size, Corners(47, 47, 48, 48)))

            for (point in frame.outerTopLeft()) assertEquals(gap, listOf(point).clearanceIn(47f), 0.1f)
            assertEquals(48 - gap - half, frame.bottomRightCornerRadius.x, 0.01f)
            assertEquals(gap + half, frame.left, 0.01f)
            assertEquals(size.width - gap - half, frame.right, 0.01f)
            assertEquals(size.height - gap - half, frame.bottom, 0.01f)
        }
    }

    /** The glass of a Pixel 7 is a little rounder than the 47 pixels it says. */
    @Test
    fun `it is not cut on a screen rounder than it says`() {
        val corner = line(portrait, wholeScreen(portrait, radii(47))).outerTopLeft()

        assertTrue(corner.clearanceIn(55f) > gap / 2)
        assertTrue(corner.clearanceIn(47 + 7 * density.density) > 0f)
    }

    @Test
    fun `a phone that does not say its corners gets some that clear the roundest ones`() {
        for (shape in listOf(ScreenShape(), wholeScreen(portrait, radii(null)), wholeScreen(portrait, radii(0)))) {
            val frame = line(portrait, shape)

            assertTrue(frame.corners().all { it == guessed() })
            for (dp in listOf(0, 18, 38, 50)) assertTrue("$dp dp", frame.outerTopLeft().clearanceIn(dp * density.density) > 0f)
        }
    }

    /** A curve nobody measured would go through the clock. One that follows the screen goes round it. */
    @Test
    fun `it goes under the status bar only where the top corners are a guess`() {
        val guess = line(portrait, wholeScreen(portrait, radii(null)), statusBar = 63)
        assertEquals(63 + gap + half, guess.top, 0.01f)

        val follows = wholeScreen(portrait, radii(47))
        assertEquals(line(portrait, follows), line(portrait, follows, statusBar = 63))

        val oneCorner = line(portrait, wholeScreen(portrait, Corners(47, null, 47, 47)), statusBar = 63)
        assertEquals(63 + gap + half, oneCorner.top, 0.01f)
        assertEquals("no longer in the corner of the screen", guessed(), oneCorner.topLeftCornerRadius)
    }

    /** Whatever the system says of the corners by the divider, they are not corners of the glass. */
    @Test
    fun `a split window follows only the corners of the screen it is in`() {
        val shape = ScreenShape(window = IntRect(0, 0, 1080, 1190), display = IntRect(0, 0, 1080, 2400), radii = radii(80))

        val frame = line(IntSize(1080, 1190), shape)

        val own = CornerRadius(80 - gap - half)
        assertEquals(listOf(own, own, guessed(), guessed()), frame.corners())
    }

    @Test
    fun `an alert that does not fill its window trusts no corner`() =
        assertTrue(line(IntSize(1080, 2000), wholeScreen(portrait, radii(80))).corners().all { it == guessed() })

    @Test
    fun `a hole that leaves room for the line is not in its way`() {
        val whole = wholeScreen(portrait, radii(47))
        assertEquals(line(portrait, whole), line(portrait, whole.copy(top = SideCutout(from = 34, depth = 136))))
    }

    @Test
    fun `a side with the camera on its way goes under it, and its corners with it`() {
        val notch = SideCutout(from = 0, depth = 100)

        val frame = line(portrait, wholeScreen(portrait, radii(47)).copy(top = notch))
        assertEquals(100 + gap + half, frame.top, 0.01f)
        assertEquals(gap + half, frame.left, 0.01f)
        val own = CornerRadius(47 - gap - half)
        assertEquals(listOf(guessed(), guessed(), own, own), frame.corners())

        val turned = line(landscape, wholeScreen(landscape, radii(47)).copy(left = notch))
        assertEquals(100 + gap + half, turned.left, 0.01f)
        assertEquals(listOf(guessed(), own, own, guessed()), turned.corners())
    }

    /** The words and the button start at twelve or more from the same edges. */
    @Test
    fun `the frame stays out of the margin of the content`() = assertTrue(SosFrameGap.value + SosFrameWidth.value < 12f)
}
