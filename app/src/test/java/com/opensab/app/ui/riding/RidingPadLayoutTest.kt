package com.opensab.app.ui.riding

import androidx.compose.ui.unit.dp
import com.opensab.cluster.mirror.MirrorAction
import com.opensab.cluster.mirror.MirrorActionToken
import com.opensab.cluster.mirror.MirrorSlot
import com.opensab.sab.protocol.assignment.FunctionId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RidingPadLayoutTest {

    private fun action(token: MirrorActionToken, slot: MirrorSlot) = MirrorAction(token, FunctionId.SELECT, slot)

    private val pause = action(MirrorActionToken.PAUSE, MirrorSlot.PRIMARY)
    private val next = action(MirrorActionToken.NEXT_TRACK, MirrorSlot.RIGHT)
    private val back = action(MirrorActionToken.GO_BACK, MirrorSlot.LEFT)
    private val down = action(MirrorActionToken.VOLUME_DOWN, MirrorSlot.DOWN)
    private val mute = action(MirrorActionToken.VOLUME_MUTE, MirrorSlot.LEFT)
    private val up = action(MirrorActionToken.VOLUME_UP, MirrorSlot.UP)

    private val music = RidingPad(pause, listOf(next), listOf(down, mute, up))

    private fun cells(vararg actions: MirrorAction) = actions.map { PadCell.Do(it) }

    @Test
    fun `an ordinary phone fits both rows at full size`() {
        for ((width, height) in listOf(380.dp to 500.dp, 440.dp to 300.dp)) {
            val layout = ridingPadLayoutOf(music, width, height, fontScale = 1f)

            assertEquals(listOf(cells(pause, next)), layout.main)
            assertEquals(cells(down, mute, up), layout.volumeRow)
            assertEquals(184.dp, layout.mainHeight + layout.volumeHeight + PadGap)
        }
    }

    @Test
    fun `both rows shrink before the volume moves away`() {
        val fits = ridingPadLayoutOf(music, 380.dp, 183.dp, fontScale = 1f)
        assertEquals(76.dp, fits.mainHeight)
        assertEquals(64.dp, fits.volumeHeight)
        assertEquals(cells(down, mute, up), fits.volumeRow)

        val tooShort = ridingPadLayoutOf(music, 380.dp, 151.dp, fontScale = 1f)
        assertEquals(emptyList<PadCell>(), tooShort.volumeRow)
        assertEquals(listOf(cells(pause, next) + PadCell.Volume), tooShort.main)
        assertEquals(listOf(cells(down, mute, up) + PadCell.Back), tooShort.volumePages)
    }

    @Test
    fun `actions that do not fit go behind More and every page has a way on`() {
        val pad = RidingPad(pause, listOf(back, next), listOf(down, mute, up))
        val layout = ridingPadLayoutOf(pad, 230.dp, 90.dp, fontScale = 1f)

        val reachable = (layout.main + layout.volumePages).flatten().filterIsInstance<PadCell.Do>().map { it.action }
        assertEquals(setOf(pause, back, next, down, mute, up), reachable.toSet())
        assertEquals(cells(pause) + PadCell.More, layout.main.first())
        assertTrue((layout.main + layout.volumePages).all { it.last() == PadCell.More || it.last() == PadCell.Back })
        assertTrue(PadCell.Volume in layout.main.flatten())
    }

    @Test
    fun `no button is ever under 64 dp on either side`() {
        for (width in 150..900 step 25) for (height in 64..400 step 12) for (scale in listOf(1f, 1.3f, 2f)) {
            val layout = ridingPadLayoutOf(music, width.dp, height.dp, scale)
            for (row in layout.main + layout.volumePages + listOf(layout.volumeRow)) {
                if (row.isNotEmpty()) assertTrue(padCellWidth(width.dp, row.size) >= 64.dp)
            }
            assertTrue(layout.mainHeight >= 64.dp && layout.volumeHeight >= 64.dp)
            val used = layout.mainHeight + if (layout.volumeRow.isEmpty()) 0.dp else PadGap + layout.volumeHeight
            assertTrue("$width x $height", used <= height.dp)
        }
    }

    @Test
    fun `empty rows are not reserved`() {
        val volumeOnly = ridingPadLayoutOf(RidingPad(null, emptyList(), listOf(mute)), 380.dp, 400.dp, 1f)
        assertEquals(emptyList<List<PadCell>>(), volumeOnly.main)
        assertEquals(cells(mute), volumeOnly.volumeRow)
        assertFalse(volumeOnly.isEmpty)
        assertTrue(ridingPadLayoutOf(RidingPad(null, emptyList(), emptyList()), 380.dp, 400.dp, 1f).isEmpty)
    }

    // --- The window of a list ---

    private val rows = RowMetrics(folded = 74.dp, focused = 116.dp, gap = 10.dp)

    @Test
    fun `the window holds whole rows around the cursor`() {
        assertEquals(1..5, rows.windowOn(size = 7, selected = 3, height = 452.dp))
        assertEquals(2..5, rows.windowOn(size = 7, selected = 3, height = 451.dp))
        assertEquals(0..4, rows.windowOn(size = 7, selected = 0, height = 452.dp))
        assertEquals(2..6, rows.windowOn(size = 7, selected = 6, height = 452.dp))
        assertEquals(0..2, rows.windowOn(size = 3, selected = 1, height = 900.dp))
    }

    @Test
    fun `the row under the cursor is there however small the window`() {
        assertEquals(3..3, rows.windowOn(size = 7, selected = 3, height = 10.dp))
    }

    @Test
    fun `stepping through the list skips no entry in either direction`() {
        for (selected in 0 until 20) for (height in 60..600 step 45) {
            val seen = mutableSetOf<Int>()
            var window = rows.windowOn(20, selected, height.dp)
            seen += window
            while (window.last < 19) {
                val following = rows.windowFrom(window.last + 1, 20, selected, height.dp)
                assertEquals(window.last + 1, following.first)
                window = following
                seen += window
            }
            while (window.first > 0) {
                val previous = rows.windowUpTo(window.first - 1, 20, selected, height.dp)
                assertEquals(window.first - 1, previous.last)
                window = previous
                seen += window
            }
            assertEquals((0 until 20).toSet(), seen)
        }
    }

    @Test
    fun `an empty list and a cursor out of range are harmless`() {
        assertTrue(rows.windowOn(size = 0, selected = 0, height = 400.dp).isEmpty())
        assertEquals(0, rows.windowOn(size = 3, selected = 9, height = 400.dp).first)
    }

    // --- Holding ---

    @Test
    fun `a hold is complete at 600 ms and not one before`() {
        assertEquals(1L, holdRemaining(downAt = 1_000, now = 1_599))
        assertEquals(0L, holdRemaining(downAt = 1_000, now = 1_600))
        assertEquals(0L, holdRemaining(downAt = 1_000, now = 9_000))
    }
}
