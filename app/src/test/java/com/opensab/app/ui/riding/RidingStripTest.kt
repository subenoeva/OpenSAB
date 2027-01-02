package com.opensab.app.ui.riding

import com.opensab.cluster.garage.GarageReference
import com.opensab.cluster.mirror.MirrorAction
import com.opensab.cluster.mirror.MirrorActionToken
import com.opensab.cluster.mirror.MirrorPage
import com.opensab.cluster.mirror.MirrorPopUp
import com.opensab.cluster.mirror.MirrorPurpose
import com.opensab.cluster.mirror.MirrorSlot
import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.mirror.MirrorStrip
import com.opensab.cluster.safety.AlertRunId
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.session.projection.PopUpFunction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RidingStripTest {

    private val strip = MirrorStrip("42.3 km", PopUpFunction.RIDE_SUMMARY)
    private val open = MirrorAction(MirrorActionToken.OPEN, FunctionId.SELECT, MirrorSlot.PRIMARY)
    private val page = MirrorPage("Page", "Title", emptyList(), ColorId.BLUE, listOf(open))
    private val shown = MirrorState.Projecting(page, mount = "page", strip = strip)

    private fun MirrorState.Projecting.inSight(short: Boolean = false) = stripInSight(mount, short)

    @Test
    fun itStaysOutOfTheWay() {
        assertEquals(strip, shown.inSight())
        assertNull("no room", shown.inSight(short = true))
        assertNull(shown.copy(popUp = MirrorPopUp("p", "Hi", PopUpFunction.VOICE_INPUT, emptyList())).inSight())
        assertNull(shown.copy(page = page.copy(alertRun = AlertRunId("a"))).inSight())
        for (reference in listOf(GarageReference(), null)) {
            val door = open.copy(purpose = MirrorPurpose.TriggerGarage(reference))
            assertNull("beside a door", shown.copy(page = page.copy(actions = listOf(door))).inSight())
        }
    }

    @Test
    fun aPageOnItsWayOutHasNoStrip() {
        assertNull(shown.stripInSight(drawn = "the one before", short = false))
        assertEquals(strip, shown.stripInSight(drawn = "page", short = false))

        val without = shown.copy(strip = null)
        for (drawn in listOf("the one before", "page")) assertNull(drawn, without.stripInSight(drawn, short = false))
    }
}
