package com.opensab.app.ui.dashboard.mirror

import androidx.compose.ui.graphics.Color
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.projection.ActiveIndicator
import org.junit.Assert.assertEquals
import org.junit.Test

class MirrorVisualsTest {

    @Test
    fun aColourIsTheOneTheClusterReceived() {
        ColorId.entries.forEach { id ->
            val (red, green, blue) = id.defaultRgb
            assertEquals(id.name, Color(red, green, blue), id.toComposeColor())
        }
    }

    @Test
    fun everyIndicatorHasItsOwnWords() {
        assertEquals(ActiveIndicator.entries.size, ActiveIndicator.entries.map { it.labelRes() }.toSet().size)
    }
}
