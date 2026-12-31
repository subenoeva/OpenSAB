package com.opensab.cluster.call

import com.opensab.cluster.ClusterHandoverCoordinator
import com.opensab.cluster.KeyClaim
import com.opensab.cluster.PopUpBand
import com.opensab.cluster.PopUpPress
import com.opensab.cluster.text.englishClusterText
import com.opensab.domain.call.CallInfo
import com.opensab.domain.call.CallStatus
import com.opensab.domain.call.TelecomAdapter
import com.opensab.domain.settings.InboundCallMode
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.input.HandlebarEvent
import com.opensab.sab.protocol.projection.IconId
import com.opensab.sab.session.input.ScreenGrant
import com.opensab.sab.session.input.ScreenHold
import com.opensab.sab.session.projection.PopUpButton
import com.opensab.sab.session.projection.PopUpContent
import com.opensab.sab.session.projection.PopUpFunction
import com.opensab.sab.session.vehicle.VehicleCapabilities
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CallPopUpSourceTest {

    private class Shown(val content: PopUpContent, val onPress: PopUpPress)

    private class Rig(private val scope: TestScope, bits: Set<Int> = ALL, grant: ScreenGrant = ScreenGrant.NONE) :
        PopUpBand, TelecomAdapter, ClusterHandoverCoordinator {
        val call = MutableStateFlow<CallInfo?>(null)
        val mode = MutableStateFlow(InboundCallMode.ALERT)
        val hold = MutableStateFlow(ScreenHold(grant))
        val opening = MutableStateFlow(false)
        val capabilities = MutableStateFlow(VehicleCapabilities(declaredCapabilities = bits))

        /** Every popup shown, with a null for each one withdrawn. */
        val history = mutableListOf<Shown?>()
        val shows get() = history.filterNotNull()
        val up get() = history.lastOrNull()
        var claim: KeyClaim? = null
        val accepted = mutableListOf<CallInfo>()
        val rejected = mutableListOf<CallInfo>()
        val asked = mutableListOf<Long>()

        val source = CallPopUpSource(call, mode, hold, opening, capabilities, this, this, this, englishClusterText)

        fun start(ringing: CallInfo? = null) = apply {
            call.value = ringing
            source.start(scope.backgroundScope)
            scope.runCurrent()
        }

        fun <T> set(flow: MutableStateFlow<T>, value: T) {
            flow.value = value
            scope.runCurrent()
        }

        fun grant(grant: ScreenGrant) = set(hold, hold.value.movedTo(grant))

        fun press(key: FunctionId, on: PopUpPress = up!!.onPress): Boolean =
            on.take(HandlebarEvent.ButtonPressed(key)).also { scope.runCurrent() }

        override fun show(function: PopUpFunction, content: PopUpContent, onPress: PopUpPress?) {
            assertEquals(PopUpFunction.CALL, function)
            history += Shown(content, onPress!!)
        }

        override fun withdraw(function: PopUpFunction) {
            assertEquals(PopUpFunction.CALL, function)
            if (up != null) history += null
        }

        override fun claimKeys(function: PopUpFunction, claim: KeyClaim?) {
            assertEquals(PopUpFunction.CALL, function)
            this.claim = claim
        }

        override val currentCall get() = call
        override fun acceptCall(shown: CallInfo) { accepted += shown }
        override fun rejectCall(shown: CallInfo) { rejected += shown }
        override fun endCall(shown: CallInfo) = error("No popup hangs up")
        override suspend fun requestClusterHandover(): Result<Unit> = error("That one belongs to the button of the app")

        /** As slow as a cluster that never answers. */
        override suspend fun requestForCall(callId: Long): Result<Unit> {
            asked += callId
            awaitCancellation()
        }
    }

    private val ana = ringing("Ana", "600", id = 1)

    @Test
    fun aRingingCallInHuModeIsShown() = runTest {
        val rig = Rig(this).start(ana)

        assertEquals(
            PopUpContent(
                text = "Ana",
                background = ColorId.GREY_LIGHT,
                icon = IconId.IC_NONE,
                left = PopUpButton(IconId.POPUP_HANGUP, ColorId.NEGATIVE),
                right = PopUpButton(IconId.POPUP_CALL, ColorId.POSITIVE)
            ),
            rig.shows.single().content
        )
        assertEquals(emptyList<Long>(), rig.asked)
    }

    @Test
    fun itSaysTheNameTheNumberOrIncomingCall() {
        val cases = listOf(
            ringing("Ana", "600") to "Ana",
            ringing("", "600") to "600",
            ringing("", "") to "Incoming call",
            ringing("\u200E", "600") to "600",
            ringing("\u200E ", "\u202A\u202C") to "Incoming call"
        )
        for ((call, text) in cases) runTest {
            assertEquals(text, Rig(this).start(call).shows.single().content.text)
        }
    }

    @Test
    fun itIsWithdrawnWhenItStopsRinging() {
        for (after in listOf(null, ana.copy(status = CallStatus.ACTIVE), ana.copy(status = CallStatus.DISCONNECTED))) runTest {
            val rig = Rig(this).start(ana)
            rig.set(rig.call, after)
            assertNull("$after", rig.up)
        }
    }

    @Test
    fun itIsWithdrawnWhenThePageCanBeSeen() = runTest {
        val rig = Rig(this).start(ana)
        rig.grant(ScreenGrant.CONFIRMED)
        assertNull(rig.up)

        rig.grant(ScreenGrant.NONE)
        assertSame("the same call is the same popup", rig.shows.first().onPress, rig.up?.onPress)
    }

    @Test
    fun itIsWithdrawnWhenCallsAreIgnored() = runTest {
        val rig = Rig(this).start(ana)
        rig.set(rig.mode, InboundCallMode.IGNORE)
        assertNull(rig.up)
    }

    @Test
    fun itIsWithdrawnWhenTheSessionStops() = runTest {
        val rig = Rig(this).start(ana)
        rig.source.stop()
        assertNull(rig.up)
    }

    @Test
    fun aClusterWithPopUpsAndNoPagesShowsItWithTheScreenGrantedToo() {
        for (grant in listOf(ScreenGrant.CONFIRMED, ScreenGrant.ASSUMED)) runTest {
            assertEquals("$grant", 1, Rig(this, NO_PAGES, grant).start(ana).history.size)
        }
        runTest {
            val rig = Rig(this, NO_PAGES).start(ana)
            val before = rig.up!!.onPress
            rig.grant(ScreenGrant.CONFIRMED)
            assertFalse("never withdrawn", null in rig.history)
            assertSame(before, rig.up?.onPress)
        }
    }

    @Test
    fun itClaimsSelectAndBackOnlyWhereThePageCannotBeSeen() = runTest {
        val rig = Rig(this, NO_PAGES)
        rig.opening.value = true
        rig.start()
        val claim = rig.claim!!
        assertEquals(setOf(FunctionId.SELECT, FunctionId.BACK), claim.keys)
        assertFalse(claim.isActive())
        // Read there and then, with nothing having run in between.
        rig.call.value = ana
        assertTrue(claim.isActive())
        rig.call.value = ana.copy(status = CallStatus.ACTIVE)
        assertFalse(claim.isActive())

        rig.set(rig.call, ana)
        rig.set(rig.opening, false)
        rig.press(FunctionId.BACK)
        assertTrue("turned down and ringing", claim.isActive())
        assertSame("the same from one call to the next", claim, rig.claim)

        rig.set(rig.mode, InboundCallMode.IGNORE)
        assertNull(rig.claim)
        rig.set(rig.mode, InboundCallMode.ALERT)
        assertNotNull(rig.claim)
        for (bits in listOf(setOf(0x01), NO_POPUPS, ALL, emptySet())) {
            rig.set(rig.capabilities, VehicleCapabilities(declaredCapabilities = bits))
            assertNull("$bits", rig.claim)
            rig.set(rig.capabilities, VehicleCapabilities(declaredCapabilities = NO_PAGES))
            assertNotNull(rig.claim)
        }
        rig.source.stop()
        assertNull(rig.claim)
    }

    @Test
    fun aClusterWithPagesUsesItsPageOnceGranted() {
        for (bits in listOf(ALL, emptySet())) runTest {
            val rig = Rig(this, bits, ScreenGrant.CONFIRMED).start(ana)
            assertEquals("$bits", 0, rig.shows.size)
            assertEquals("$bits", emptyList<Long>(), rig.asked)
        }
    }

    @Test
    fun anAnsweredOrTurnedDownCallIsNotShownAgain() {
        for (key in listOf(FunctionId.SELECT, FunctionId.BACK)) runTest {
            val rig = Rig(this).start(ana)
            rig.press(key)
            assertNull("$key", rig.up)

            rig.set(rig.call, ana.copy(answerFailed = true, endFailed = true))
            rig.source.stop()
            rig.start(ana)
            assertEquals("$key", 1, rig.shows.size)
        }
    }

    @Test
    fun selectAnswersAndAsksForTheScreenOnce() = runTest {
        val rig = Rig(this).start(ana)
        assertTrue(rig.press(FunctionId.SELECT))

        assertEquals(listOf(ana), rig.accepted)
        assertEquals(listOf(1L), rig.asked)
        assertEquals(emptyList<CallInfo>(), rig.rejected)
    }

    @Test
    fun backTurnsItDownAndAsksForNothing() = runTest {
        val rig = Rig(this).start(ana)
        assertTrue(rig.press(FunctionId.BACK))

        assertEquals(listOf(ana), rig.rejected)
        assertEquals(emptyList<Long>(), rig.asked)
        assertEquals(emptyList<CallInfo>(), rig.accepted)
    }

    @Test
    fun aSecondPressIsTakenAndDoesNothing() = runTest {
        val rig = Rig(this).start(ana)
        val onPress = rig.up!!.onPress
        rig.press(FunctionId.SELECT)

        assertTrue(rig.press(FunctionId.SELECT, onPress))
        assertTrue(rig.press(FunctionId.BACK, onPress))
        assertEquals(1, rig.accepted.size + rig.rejected.size)
        assertEquals(1, rig.asked.size)
    }

    @Test
    fun otherKeysAreNotItsOwn() = runTest {
        val rig = Rig(this).start(ana)
        for (key in listOf(FunctionId.NEXT, FunctionId.MENU, FunctionId.VOLUME_UP)) assertFalse("$key", rig.press(key))
        assertNotNull(rig.up)
    }

    @Test
    fun aPressForACallThatIsOverIsNotTaken() = runTest {
        val rig = Rig(this).start(ana)
        val onPress = rig.up!!.onPress
        for (now in listOf(null, ana.copy(status = CallStatus.ACTIVE), ringing("Ana", "600", id = 2))) {
            rig.call.value = now
            assertFalse("$now", rig.press(FunctionId.SELECT, onPress))
        }
        assertEquals(emptyList<CallInfo>(), rig.accepted)
    }

    @Test
    fun theNextCallFromTheSamePersonNeedsItsOwnConfirmation() = runTest {
        val rig = Rig(this).start(ana)
        rig.set(rig.call, ana.copy(id = 2))

        assertEquals(2, rig.shows.size)
        assertEquals(rig.shows[0].content, rig.shows[1].content)
        assertNotSame(rig.shows[0].onPress, rig.shows[1].onPress)
    }

    @Test
    fun itWaitsForTheOpeningToEnd() = runTest {
        val rig = Rig(this)
        rig.opening.value = true
        rig.start(ana)
        assertEquals(0, rig.shows.size)

        rig.set(rig.opening, false)
        assertEquals(1, rig.shows.size)
    }

    @Test
    fun withoutPopUpsItAsksForTheScreenOnce() {
        for (bits in listOf(setOf(0x01), NO_POPUPS)) {
            runTest {
                val rig = Rig(this, bits).start(ana)
                rig.set(rig.call, ana.copy(answerFailed = true))
                assertEquals("$bits", listOf(1L), rig.asked)
                assertEquals("$bits", 0, rig.shows.size)

                rig.set(rig.call, ana.copy(id = 2))
                assertEquals("the first request never got an answer", listOf(1L, 2L), rig.asked)
            }
            runTest {
                val rig = Rig(this, bits)
                rig.mode.value = InboundCallMode.IGNORE
                rig.start(ana)
                assertEquals("$bits", emptyList<Long>(), rig.asked)
            }
        }
    }

    private companion object {
        val ALL = setOf(0x01, 0x02, 0x04)
        val NO_PAGES = setOf(0x01, 0x02)
        val NO_POPUPS = setOf(0x01, 0x04)

        fun ringing(name: String, number: String, id: Long = 1) =
            CallInfo(name, number, CallStatus.RINGING, timestamp = 0, id = id)
    }
}
