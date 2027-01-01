package com.opensab.cluster
import com.opensab.cluster.call.BackgroundedCalls
import com.opensab.cluster.call.CallPageProvider
import com.opensab.domain.audio.NoAudioFocus
import com.opensab.cluster.indicators.CallIndicator
import com.opensab.cluster.text.englishClusterText
import com.opensab.domain.call.CallInfo
import com.opensab.domain.call.CallNotificationBus
import com.opensab.domain.call.CallNotificationDriver
import com.opensab.domain.call.CallStatus
import com.opensab.domain.call.DefaultCallManager
import com.opensab.domain.call.RecordingTelecomAdapter
import com.opensab.domain.call.callBusWithShade
import com.opensab.domain.settings.InboundCallMode
import com.opensab.sab.protocol.projection.ActiveIndicator
import com.opensab.sab.session.projection.ActiveIndicatorsPublisher
import com.opensab.sab.session.projection.RecordingScreenProjector
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * "Do not take my screen", which is what [InboundCallMode.IGNORE] means.
 *
 * The mode belongs here and nowhere else. A call that does not interrupt still **is** a call: the
 * PHONE bit stays lit and the carousel entry stays open, because those belong to the status bar
 * translator (`CallIndicator`, which never reads the mode) and to the root menu, not to the
 * interrupt stack.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CallInterruptSourceTest {

    private val testScope = TestScope(UnconfinedTestDispatcher())

    private val ringing = CallInfo(
        callerName = "Ana",
        callerNumber = "+34600000000",
        status = CallStatus.RINGING
    )

    @Test
    fun anIncomingCallDoesNotClaimTheScreenWhenModeIsIgnore() = testScope.runTest {
        val activeCall = MutableStateFlow<CallInfo?>(null)
        val source = CallInterruptSource(
            activeCall = activeCall,
            mode = MutableStateFlow(InboundCallMode.IGNORE),
            backgrounded = BackgroundedCalls()
        ) { CallPageProvider(activeCall, englishClusterText, RecordingTelecomAdapter(), volumeSource = null) }

        val seen = mutableListOf<PageProvider?>()
        val job = backgroundScope.launch { source.interrupting.collect { seen += it } }
        runCurrent()

        activeCall.value = ringing
        runCurrent()

        assertNull("mode is IGNORE: the call must not take the screen", seen.last())
        job.cancel()
    }

    /**
     * The half people forget. "Do not take my screen" is not "pretend there is no call": the rider
     * still has to see the handset on the status bar, and the bit is `CallIndicator`'s, lit from the
     * same call flow, not the interrupt stack's.
     */
    @Test
    fun theCallStillLightsThePhoneBitWhenModeIsIgnore() = testScope.runTest {
        val projector = RecordingScreenProjector()
        val bus = CallNotificationBus()
        val callManager = DefaultCallManager(bus, NoAudioFocus)
        callManager.start(backgroundScope)
        CallIndicator(callManager.activeCall, ActiveIndicatorsPublisher(projector)).start(backgroundScope)
        runCurrent()

        val source = CallInterruptSource(
            activeCall = callManager.activeCall,
            mode = MutableStateFlow(InboundCallMode.IGNORE),
            backgrounded = BackgroundedCalls()
        ) { CallPageProvider(callManager.activeCall, englishClusterText, callManager, volumeSource = null) }

        val seen = mutableListOf<PageProvider?>()
        val job = backgroundScope.launch { source.interrupting.collect { seen += it } }
        runCurrent()

        CallNotificationDriver(bus).post(callerName = "Ana", callerNumber = "+34600000000")
        runCurrent()

        assertNull("the screen stays the rider's", seen.last())
        assertEquals(
            "but the handset lights up all the same",
            listOf(ActiveIndicator.PHONE.bit),
            projector.indicatorMasks
        )

        job.cancel()
        callManager.stop()
    }

    @Test
    fun switchingFromIgnoreToAlertClaimsTheScreenForACallAlreadyRinging() = testScope.runTest {
        val activeCall = MutableStateFlow<CallInfo?>(null)
        val mode = MutableStateFlow(InboundCallMode.IGNORE)
        val source = CallInterruptSource(activeCall = activeCall, mode = mode, backgrounded = BackgroundedCalls()) {
            CallPageProvider(activeCall, englishClusterText, RecordingTelecomAdapter(), volumeSource = null)
        }

        val seen = mutableListOf<PageProvider?>()
        val job = backgroundScope.launch { source.interrupting.collect { seen += it } }
        runCurrent()

        activeCall.value = ringing
        runCurrent()
        assertNull(seen.last())

        mode.value = InboundCallMode.ALERT
        runCurrent()

        assertTrue(
            "the call is still ringing, so switching to ALERT has to hand the screen over",
            seen.last() is CallPageProvider
        )
        job.cancel()
    }

    /** With ALERT, nothing changed: this is the behaviour the whole engine already had. */
    @Test
    fun aCallTakesTheScreenWhenModeIsAlert() = testScope.runTest {
        val activeCall = MutableStateFlow<CallInfo?>(null)
        val source = CallInterruptSource(
            activeCall = activeCall,
            mode = MutableStateFlow(InboundCallMode.ALERT),
            backgrounded = BackgroundedCalls()
        ) { CallPageProvider(activeCall, englishClusterText, RecordingTelecomAdapter(), volumeSource = null) }

        val seen = mutableListOf<PageProvider?>()
        val job = backgroundScope.launch { source.interrupting.collect { seen += it } }
        runCurrent()

        activeCall.value = ringing
        runCurrent()

        assertTrue(seen.last() is CallPageProvider)
        job.cancel()
    }


    @Test
    fun waitsForDelayedIgnorePreference() = testScope.runTest {
        val mode = kotlinx.coroutines.flow.MutableSharedFlow<InboundCallMode>()
        val source = CallInterruptSource(MutableStateFlow(ringing), mode, BackgroundedCalls(), { error("unexpected call") })
        val seen = mutableListOf<PageProvider?>()
        backgroundScope.launch { source.interrupting.collect { seen += it } }
        runCurrent()
        org.junit.Assert.assertTrue(seen.isEmpty())
        mode.emit(InboundCallMode.IGNORE)
        runCurrent()
        org.junit.Assert.assertEquals(listOf<PageProvider?>(null), seen)
    }

    private val ana = CallInfo("Ana", "+34600000000", CallStatus.ACTIVE, id = 1L)

    /** What [calls] claims, with [backgrounded] sent away. */
    private inner class Claim(
        calls: StateFlow<CallInfo?>,
        private val backgrounded: BackgroundedCalls,
        mode: Flow<InboundCallMode> = MutableStateFlow(InboundCallMode.ALERT)
    ) {
        private val seen = mutableListOf<PageProvider?>()

        init {
            val source = CallInterruptSource(calls, mode, backgrounded) {
                CallPageProvider(calls, englishClusterText, RecordingTelecomAdapter(), volumeSource = null, backgrounded)
            }
            testScope.backgroundScope.launch { source.interrupting.collect { seen += it } }
            testScope.runCurrent()
        }

        fun assertClaims(why: String) {
            testScope.runCurrent()
            assertTrue(why, seen.last() is CallPageProvider)
        }

        fun assertClaimsNothing(why: String) {
            testScope.runCurrent()
            assertNull(why, seen.last())
        }
    }

    @Test
    fun aCallSentAwayStopsClaimingForAsLongAsItKeepsItsId() = testScope.runTest {
        val activeCall = MutableStateFlow<CallInfo?>(ana)
        val backgrounded = BackgroundedCalls()
        val claim = Claim(activeCall, backgrounded)
        claim.assertClaims("up and in sight")

        backgrounded.send(ana)
        claim.assertClaimsNothing("sent away")
        for (changed in listOf(ana.copy(callerName = "Leo"), ana.copy(endFailed = true), ana.copy(isKnownById = true))) {
            activeCall.value = changed
            claim.assertClaimsNothing("the same id")
        }

        activeCall.value = ana.copy(id = 2L)
        claim.assertClaims("another call")
    }

    private fun TestScope.managerOver(bus: CallNotificationBus): DefaultCallManager =
        DefaultCallManager(bus, NoAudioFocus).also {
            it.start(backgroundScope)
            runCurrent()
        }

    @Test
    fun aNoticeOfItsOwnKeepsTheCallAwayWhateverItsName() = testScope.runTest {
        val bus = CallNotificationBus()
        val calls = managerOver(bus)
        val phone = CallNotificationDriver(bus)
        val backgrounded = BackgroundedCalls()
        val claim = Claim(calls.activeCall, backgrounded)
        phone.post("Ana", callType = 2, key = "one")
        claim.assertClaims("up and in sight")
        val sentAway = calls.activeCall.value!!

        backgrounded.send(sentAway)
        phone.post("Ana, Leo", callType = 2, key = "one")
        runCurrent()

        assertEquals("Ana, Leo", calls.activeCall.value?.callerName)
        assertEquals(sentAway.id, calls.activeCall.value?.id)
        claim.assertClaimsNothing("the same call under another name")
        calls.stop()
    }

    @Test
    fun aSharedNoticeThatChangesItsNameIsAnotherCall() = testScope.runTest {
        val bus = callBusWithShade()
        val calls = managerOver(bus)
        val phone = CallNotificationDriver(bus)
        val backgrounded = BackgroundedCalls()
        val claim = Claim(calls.activeCall, backgrounded)
        for ((name, callType) in listOf("Ana" to 2, "Luis" to 1, "Ana" to 2)) {
            phone.post(name, callType = callType, key = "one")
            runCurrent()
        }
        claim.assertClaims("up and in sight")
        val sentAway = calls.activeCall.value
        assertNotNull(sentAway)

        backgrounded.send(sentAway!!)
        claim.assertClaimsNothing("sent away")
        phone.post("Ana 2", callType = 2, key = "one")
        runCurrent()

        assertNotEquals(sentAway.id, calls.activeCall.value?.id)
        claim.assertClaims("nothing says it is the same call")
        calls.stop()
    }

    @Test
    fun aRingingCallClaimsEvenIfItsIdIsRemembered() = testScope.runTest {
        val activeCall = MutableStateFlow<CallInfo?>(ana)
        val backgrounded = BackgroundedCalls()
        val claim = Claim(activeCall, backgrounded)

        backgrounded.send(ana)
        claim.assertClaimsNothing("sent away")
        activeCall.value = ana.copy(status = CallStatus.RINGING)

        claim.assertClaims("it has to be answered")
    }

    @Test
    fun goingThroughIgnoreDoesNotBringItBack() = testScope.runTest {
        val mode = MutableStateFlow(InboundCallMode.ALERT)
        val backgrounded = BackgroundedCalls()
        val claim = Claim(MutableStateFlow(ana), backgrounded, mode)
        claim.assertClaims("up and in sight")

        backgrounded.send(ana)
        for (next in listOf(InboundCallMode.IGNORE, InboundCallMode.ALERT)) {
            mode.value = next
            claim.assertClaimsNothing("$next")
        }
    }
}
