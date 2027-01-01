package com.opensab.app.ui.dashboard

import com.opensab.app.R
import com.opensab.app.ui.preview.PreviewMockData
import com.opensab.cluster.mirror.MirrorContent
import com.opensab.cluster.mirror.MirrorDelivery
import com.opensab.cluster.mirror.MirrorPage
import com.opensab.cluster.mirror.MirrorPopUp
import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.mirror.MirrorStrip
import com.opensab.cluster.safety.AlertRunId
import com.opensab.domain.call.CallStatus
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.session.ConnectionStep
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.projection.PopUpFunction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionPresentationTest {

    private val connected = SabSessionState.Connected(PreviewMockData.sampleVehicle1, PreviewMockData.sampleSession1)

    private fun projecting(
        delivery: MirrorDelivery = MirrorDelivery.Confirmed,
        trail: List<String> = emptyList(),
        content: MirrorContent = MirrorContent.Lines,
        alertRun: AlertRunId? = null,
    ) = MirrorState.Projecting(
        page = MirrorPage("Page", null, emptyList(), ColorId.BLUE, emptyList(), content, alertRun),
        trail = trail,
        delivery = delivery,
    )

    private val deliveries = listOf(
        MirrorDelivery.InFlight, MirrorDelivery.Confirmed, MirrorDelivery.HandoverUnconfirmed,
        MirrorDelivery.Rejected(status = 2, errorPosition = null), MirrorDelivery.TimedOut,
    )

    private val mirrors = listOf(
        MirrorState.Idle,
        MirrorState.ClusterOwnsScreen(),
        MirrorState.ClusterOwnsScreen(handoverPending = true),
        MirrorState.ClusterOwnsScreen(grantOverdue = true),
    ) + deliveries.map { projecting(it) }

    @Test
    fun theStatusIsThatOfTheLink() {
        assertEquals(R.string.dashboard_status_connected, sessionStatusOf(connected))
        for (session in listOf(SabSessionState.Disconnected, SabSessionState.Error(IllegalStateException()))) {
            assertEquals(R.string.dashboard_status_disconnected, sessionStatusOf(session))
        }
        for (step in ConnectionStep.entries) assertEquals(step.labelRes(), sessionStatusOf(SabSessionState.Connecting(step)))
    }

    @Test
    fun everyStageOfAConnectionHasItsOwnWords() {
        assertEquals(ConnectionStep.entries.size, ConnectionStep.entries.map { it.labelRes() }.toSet().size)
    }

    @Test
    fun gettingTheLinkBackIsNotWordedAsAFailedConnection() {
        assertEquals(R.string.dashboard_step_recovering_link, ConnectionStep.RECOVERING_LINK.labelRes())
        assertNotEquals(ConnectionStep.WAITING_TO_RETRY.labelRes(), ConnectionStep.RECOVERING_LINK.labelRes())
    }

    @Test
    fun onlyWhatCannotWaitInterrupts() {
        fun popUp(function: PopUpFunction) = projecting().copy(popUp = MirrorPopUp("p", "Hi", function, emptyList()))
        fun call(status: CallStatus) = projecting(content = MirrorContent.Call("Alice", "1", status))

        assertTrue(projecting(alertRun = AlertRunId("a")).isInterruption)
        assertTrue(popUp(PopUpFunction.CALL).isInterruption)
        assertTrue(call(CallStatus.RINGING).isInterruption)
        assertTrue(call(CallStatus.ACTIVE).isInterruption)
        assertFalse(call(CallStatus.DISCONNECTED).isInterruption)
        assertFalse(popUp(PopUpFunction.VOICE_INPUT).isInterruption)
        for (mirror in mirrors) assertFalse(mirror.isInterruption)
        for (function in PopUpFunction.IDLE_STRIPS) {
            assertFalse("$function", projecting().copy(strip = MirrorStrip("Hi", function)).isInterruption)
        }
    }
}
