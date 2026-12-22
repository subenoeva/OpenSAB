package com.opensab.app.ui.dashboard

import com.opensab.app.R
import com.opensab.cluster.mirror.MirrorDelivery
import com.opensab.cluster.mirror.MirrorState
import com.opensab.sab.session.ConnectionStep
import org.junit.Assert.assertEquals
import org.junit.Test

class SessionPresentationTest {

    @Test
    fun explainsTheTachometerWhileNothingHasGoneWrong() {
        assertEquals(R.string.mirror_state_cluster_owns_body, MirrorState.ClusterOwnsScreen().bodyRes())
        assertEquals(
            R.string.mirror_state_cluster_owns_body,
            MirrorState.ClusterOwnsScreen(handoverPending = true).bodyRes()
        )
    }

    @Test
    fun suggestsTheDpadOnceAWaitForTheScreenHasRunOut() {
        assertEquals(
            R.string.mirror_state_grant_overdue_body,
            MirrorState.ClusterOwnsScreen(grantOverdue = true).bodyRes()
        )
    }

    /** Asking again after a wait that ran out: the advice was for the previous request. */
    @Test
    fun aNewRequestTakesTheAdviceBack() {
        val askedAgain = MirrorState.ClusterOwnsScreen(handoverPending = true, grantOverdue = true)

        assertEquals(R.string.mirror_state_cluster_owns_body, askedAgain.bodyRes())
        assertEquals(R.string.mirror_state_handover_pending, askedAgain.handoverLabelRes())
    }

    @Test
    fun theButtonOffersTheScreenUntilItIsAskedFor() {
        assertEquals(R.string.mirror_state_request_handover, MirrorState.ClusterOwnsScreen().handoverLabelRes())
        assertEquals(
            R.string.mirror_state_request_handover,
            MirrorState.ClusterOwnsScreen(grantOverdue = true).handoverLabelRes()
        )
    }

    /** Only a confirmed frame may look like success, and an unconfirmed handover is not a failure. */
    @Test
    fun eachOfTheFiveDeliveriesSaysWhatItIs() {
        val expected = mapOf(
            MirrorDelivery.InFlight to DeliveryUi(R.string.mirror_delivery_in_flight, DeliveryTone.PENDING),
            MirrorDelivery.Confirmed to DeliveryUi(R.string.mirror_delivery_confirmed, DeliveryTone.SHOWN),
            MirrorDelivery.HandoverUnconfirmed to
                DeliveryUi(R.string.mirror_delivery_handover_unconfirmed, DeliveryTone.UNSURE),
            MirrorDelivery.Rejected(status = 2, errorPosition = null) to
                DeliveryUi(R.string.mirror_delivery_rejected, DeliveryTone.FAILED),
            MirrorDelivery.TimedOut to DeliveryUi(R.string.mirror_delivery_timed_out, DeliveryTone.FAILED),
        )

        assertEquals(expected, expected.keys.associateWith { it.ui() })
    }

    @Test
    fun everyStageOfAConnectionHasItsOwnWords() {
        assertEquals(ConnectionStep.entries.size, ConnectionStep.entries.map { it.labelRes() }.toSet().size)
    }
}
