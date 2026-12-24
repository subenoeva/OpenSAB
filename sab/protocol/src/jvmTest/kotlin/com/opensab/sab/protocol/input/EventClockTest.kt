package com.opensab.sab.protocol.input

import com.opensab.sab.protocol.assignment.FunctionId
import kotlin.test.Test
import kotlin.test.assertTrue

class EventClockTest {
    @Test
    fun defaultsRemainOnTheAndroidRenderAndWallClocks() {
        val start = System.nanoTime()
        val before = System.currentTimeMillis()
        val press = HandlebarEvent.ButtonPressed(FunctionId.SELECT)
        val selection = HandlebarEvent.ItemSelected(2, 45, start)
        val mode = HandlebarEvent.ModeChanged(DashboardMode.HU_MODE)
        val after = System.currentTimeMillis()
        val end = System.nanoTime()

        assertTrue(press.pressedAt in start..end)
        for (event in listOf(press, selection, mode)) {
            assertTrue(event.timestamp in before..after)
        }
    }
}
