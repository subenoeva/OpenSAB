package com.opensab.cluster.strip

import com.opensab.cluster.LiveScreenPresets
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.projection.IconId
import com.opensab.sab.session.projection.PopUpContent
import com.opensab.sab.session.vehicle.MeasuredCluster
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What tells the strips apart on the measured cluster, which does not paint every icon. */
class IdleStripIconsTest {

    private val painted = MeasuredCluster.SERIES_0536_FW_10_01.popUpIconIds

    @Test
    fun theRideHasAnIconThatIsPainted() {
        assertEquals(
            PopUpContent("42.3 km", ColorId.GREEN, IconId.DA_TURN_MYLOCATION),
            LiveScreenPresets.rideSummaryStrip("42.3 km")
        )
        assertTrue(IconId.DA_TURN_MYLOCATION.id in painted)
    }

    @Test
    fun theMessageIsUnderstoodWithoutItsIcon() {
        assertEquals(PopUpContent("Ana: Hi", ColorId.BLUE, IconId.MESSAGE), LiveScreenPresets.messagePreviewStrip("Ana: Hi"))
        assertFalse("only the background says it is a message", IconId.MESSAGE.id in painted)
    }

    @Test
    fun theSongIsUnderstoodWithoutItsIcon() {
        assertEquals(PopUpContent("Artist · Song", ColorId.ORANGE, IconId.MUSIC), LiveScreenPresets.nowPlayingStrip("Artist · Song"))
        assertFalse("only the background says it is music", IconId.MUSIC.id in painted)
    }
}
