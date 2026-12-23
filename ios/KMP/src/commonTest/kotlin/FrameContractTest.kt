package com.opensab.sab.protocol.projection

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class FrameContractTest {
    private val left = DisplayAction(DisplaySymbol(1, 2), null, 3)
    private val right = DisplayAction(DisplaySymbol(2, 4), DisplaySymbol(5, 6), 7)
    private val icon = DisplaySymbol(44, 8)
    private val caption = DisplayText("A", 0)

    @Test
    fun popupActionsHaveDistinctWireLengths() {
        fun popup(l: DisplayAction?, r: DisplayAction?) =
            DisplayEncoder.popup(7, 1, icon, caption, l, r)
        val base = byteArrayOf(2, 7, 1, 44, 8, 1, 65, 0)
        val block = byteArrayOf(1, 2, 0, 0, 3)
        assertContentEquals(base, popup(null, null))
        assertContentEquals(base + block + 0.toByte(), popup(left, null))
        assertContentEquals(base + block + byteArrayOf(2, 4, 5, 6, 7), popup(left, right))
        assertFailsWith<IllegalArgumentException> { popup(null, right) }
    }

    @Test
    fun onlyPopupSymbolMayOmitTint() {
        val plain = DisplaySymbol(44)
        assertContentEquals(
            byteArrayOf(2, 7, 1, 44, 1, 65, 0),
            DisplayEncoder.popup(7, 1, plain, caption, null, null)
        )
        assertFailsWith<IllegalArgumentException> {
            DisplayEncoder.live(5, 1, null, 2, null, null, 3, plain, caption, null)
        }
        assertFailsWith<IllegalArgumentException> {
            DisplayEncoder.popup(7, 1, icon, caption, DisplayAction(plain, null, 3), null)
        }
    }

    @Test
    fun liveActionsAndContentKeepTheirOwnSlots() {
        val frame = DisplayEncoder.live(5, 1, null, 2, left, right, 3, icon, caption, null)
        assertContentEquals(
            byteArrayOf(1, 5, 1, 0, 2, 2, 1, 2, 0, 0, 3, 2, 4, 5, 6, 7, 3, 44, 8, 1, 65, 0, 0),
            frame
        )
    }

    @Test
    fun secondLineMovesWithItsTintAndEmptySlotsTakeOneByte() {
        val second = DisplayText("B", 18)
        val menu = DisplayEncoder.menu(1, 1, null, 1, null, icon, null, null, null, null, second)
        assertContentEquals(byteArrayOf(1, 1, 1, 0, 1, 1, 0, 44, 8, 0, 0, 0, 1, 66, 18, 0), menu)
        val live = DisplayEncoder.live(1, 1, null, 1, null, null, 1, null, DisplayText("", 2), second)
        assertContentEquals(byteArrayOf(1, 1, 1, 0, 2, 1, 0, 0, 1, 0, 1, 66, 18, 0), live)
    }

    @Test
    fun normalizationPrecedesTruncation() {
        fun text(n: Int) = DisplayText("a".repeat(n - 2) + "e\u0301x", 4)
        fun field(n: Int) = byteArrayOf(n.toByte()) + ("a".repeat(n - 2) + "é").encodeToByteArray() + 4.toByte()
        val live = DisplayEncoder.live(1, 1, text(30), 1, null, null, 1, null, text(30), text(30))
        assertContentEquals(
            byteArrayOf(1, 1, 1) + field(30) + byteArrayOf(2, 1, 0, 0, 1, 0) + field(30) + field(30),
            live
        )
        assertContentEquals(
            byteArrayOf(2, 1, 1, 0) + field(90),
            DisplayEncoder.popup(1, 1, null, text(90), null, null)
        )
    }

    @Test
    fun maximumScreensFitTheBuffer() {
        val title = DisplayText("x".repeat(1000), 18)
        assertEquals(114, DisplayEncoder.live(255, 18, title, 18, left, right, 18, icon, title, title).size)
        assertEquals(111, DisplayEncoder.menu(255, 18, title, 18, icon, icon, icon, icon, icon, title, title).size)
        assertEquals(107, DisplayEncoder.popup(255, 18, icon, title, left, right).size)
    }

    @Test
    fun invalidIdsAndPaletteSlotsCannotWrap() {
        for (id in listOf(-1, 0, 256)) {
            assertFailsWith<IllegalArgumentException> { DisplayEncoder.request(id) }
            assertFailsWith<IllegalArgumentException> { DisplayEncoder.dismiss(id) }
            assertFailsWith<IllegalArgumentException> { DisplayEncoder.indicators(id, 1) }
        }
        for (id in listOf(-1, 0, 124, 256)) {
            assertFailsWith<IllegalArgumentException> {
                DisplayEncoder.popup(1, 0, DisplaySymbol(id, 1), caption, null, null)
            }
        }
        for (color in listOf(-1, 19, 256)) {
            assertFailsWith<IllegalArgumentException> {
                DisplayEncoder.popup(1, 0, null, DisplayText("X", color), null, null)
            }
        }
    }

    @Test
    fun idsWrapAndIndicatorsPreserveSign() {
        val ids = RequestIdGenerator()
        repeat(510) {
            val id = ids.nextId()
            assertEquals(it % 255 + 1, id)
            assertContentEquals(byteArrayOf(10, id.toByte()), DisplayEncoder.request(id))
            assertContentEquals(byteArrayOf(2, id.toByte(), 0, 0, 0), DisplayEncoder.dismiss(id))
        }
        ids.reset()
        assertEquals(1, ids.nextId())
        assertContentEquals(byteArrayOf(3, -1, -1, -128), DisplayEncoder.indicators(255, -128))
        assertContentEquals(byteArrayOf(3, -1, 0, -128), DisplayEncoder.indicators(255, 128))
    }
}
