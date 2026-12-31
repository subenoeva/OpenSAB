package com.opensab.cluster

import com.opensab.domain.audio.Cue
import com.opensab.domain.audio.FakeHeadsetPresence
import com.opensab.domain.audio.MockCuePlayer
import com.opensab.sab.protocol.vehicle.DestinationId
import com.opensab.sab.protocol.vehicle.SwitchType
import com.opensab.sab.protocol.vehicle.VehicleInformation
import com.opensab.sab.session.CloseReason
import com.opensab.sab.session.InterruptionOutcome
import com.opensab.sab.session.SabSession
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.closeForTest
import com.opensab.sab.session.SessionOrigin
import com.opensab.sab.session.crypto.SecuritySession
import com.opensab.sab.session.expectRecoveryForTest
import com.opensab.sab.session.markConnectedForTest
import com.opensab.sab.session.vehicle.KnownVehicle
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class SessionAnnouncerTest {

    @Test
    fun cueSessionAnnouncerPlaysLinkUpOnOpened() = runTest {
        val cuePlayer = MockCuePlayer()
        val announcer = CueSessionAnnouncer(cuePlayer, FakeHeadsetPresence(connected = true), settle = Duration.ZERO)
        val session = createSession(backgroundScope.coroutineContext, isConnected = false)

        announcer.announceOpened(session)
        runCurrent()

        assertEquals(listOf(Cue.LINK_UP), cuePlayer.played)
    }

    /**
     * `CUE-UNHEARD`: 4 of 6 LINK_UP sounded on the phone's speaker because the intercom was not on
     * A2DP yet when the session opened. The cue waits for the headset instead.
     */
    @Test
    fun linkUpWaitsForTheHeadsetBeforeSounding() = runTest {
        val cuePlayer = MockCuePlayer()
        val headset = FakeHeadsetPresence(connected = false)
        val session = createSession(backgroundScope.coroutineContext, isConnected = false)

        CueSessionAnnouncer(cuePlayer, headset, settle = Duration.ZERO).announceOpened(session)
        advanceTimeBy(6_000)
        runCurrent()
        assertTrue("got: ${cuePlayer.played}", cuePlayer.played.isEmpty())

        headset.state.value = true
        runCurrent()

        assertEquals(listOf(Cue.LINK_UP), cuePlayer.played)
    }

    @Test
    fun linkUpSoundsWhereThePhoneRoutesItWhenNoHeadsetArrivesInTime() = runTest {
        val cuePlayer = MockCuePlayer()
        val session = createSession(backgroundScope.coroutineContext, isConnected = false)

        CueSessionAnnouncer(cuePlayer, FakeHeadsetPresence(connected = false), settle = Duration.ZERO).announceOpened(session)
        advanceTimeBy(CueSessionAnnouncer.HEADSET_WAIT.inWholeMilliseconds - 1)
        runCurrent()
        assertTrue(cuePlayer.played.isEmpty())

        advanceTimeBy(2)
        runCurrent()

        assertEquals(listOf(Cue.LINK_UP), cuePlayer.played)
    }

    @Test
    fun linkUpIsDroppedWhenTheSessionClosesBeforeTheHeadsetArrives() = runTest {
        val cuePlayer = MockCuePlayer()
        val headset = FakeHeadsetPresence(connected = false)
        val session = createSession(backgroundScope.coroutineContext, isConnected = false)

        CueSessionAnnouncer(cuePlayer, headset, settle = Duration.ZERO).announceOpened(session)
        runCurrent()
        session.closeForTest(CloseReason.LINK_LOST)
        headset.state.value = true
        advanceTimeBy(CueSessionAnnouncer.HEADSET_WAIT.inWholeMilliseconds + 1)
        runCurrent()

        assertTrue(cuePlayer.played.isEmpty())
    }

    @Test
    fun cueSessionAnnouncerPlaysLinkDownOnClosingWhenConnected() = runTest {
        val cuePlayer = MockCuePlayer()
        val announcer = CueSessionAnnouncer(cuePlayer, FakeHeadsetPresence(connected = true), settle = Duration.ZERO)
        val session = createSession(backgroundScope.coroutineContext, isConnected = true)
        announcer.announceOpened(session)
        runCurrent()

        announcer.announceClosing(session)

        assertEquals(listOf(Cue.LINK_UP, Cue.LINK_DOWN), cuePlayer.played)
    }

    /**
     * 2026-10-01 21:11 and 2026-10-08 21:12: the link dropped 6.1 s and 2.3 s after connecting, while
     * LINK_UP was still waiting for the headset. The rider heard "gone" for a link never announced.
     */
    @Test
    fun linkDownStaysSilentWhenTheSessionClosesBeforeItsLinkUp() = runTest {
        val cuePlayer = MockCuePlayer()
        val announcer = CueSessionAnnouncer(cuePlayer, FakeHeadsetPresence(connected = false), settle = Duration.ZERO)
        val session = createSession(backgroundScope.coroutineContext, isConnected = true)

        announcer.announceOpened(session)
        advanceTimeBy(2_300)
        runCurrent()
        announcer.announceClosing(session)
        session.closeForTest(CloseReason.LINK_LOST)
        advanceTimeBy(CueSessionAnnouncer.HEADSET_WAIT.inWholeMilliseconds)
        runCurrent()

        assertTrue("got: ${cuePlayer.played}", cuePlayer.played.isEmpty())
    }

    /**
     * 2026-10-03 13:16: 170 ms after the key-off drop the BTU linked again, the headset was already
     * there, LINK_UP sounded at once and the link died 2.3 s later. Three cues in six seconds for
     * one key-off.
     */
    @Test
    fun aLinkThatDoesNotOutliveTheSettleTimeIsNeverAnnounced() = runTest {
        val cuePlayer = MockCuePlayer()
        val announcer = CueSessionAnnouncer(cuePlayer, FakeHeadsetPresence(connected = true), settle = 3.seconds)
        val session = createSession(backgroundScope.coroutineContext, isConnected = true)

        announcer.announceOpened(session)
        advanceTimeBy(2_300)
        runCurrent()
        announcer.announceClosing(session)
        session.closeForTest(CloseReason.LINK_LOST)
        advanceTimeBy(10_000)
        runCurrent()

        assertTrue("got: ${cuePlayer.played}", cuePlayer.played.isEmpty())
    }

    @Test
    fun aLinkThatSettlesIsAnnouncedAndSoIsItsEnd() = runTest {
        val cuePlayer = MockCuePlayer()
        val announcer = CueSessionAnnouncer(cuePlayer, FakeHeadsetPresence(connected = true), settle = 3.seconds)
        val session = createSession(backgroundScope.coroutineContext, isConnected = true)

        announcer.announceOpened(session)
        advanceTimeBy(2_999)
        runCurrent()
        assertTrue("got: ${cuePlayer.played}", cuePlayer.played.isEmpty())
        advanceTimeBy(2)
        runCurrent()
        assertEquals(listOf(Cue.LINK_UP), cuePlayer.played)

        announcer.announceClosing(session)

        assertEquals(listOf(Cue.LINK_UP, Cue.LINK_DOWN), cuePlayer.played)
    }

    /** The settle time runs alongside the wait for the headset, not after it. */
    @Test
    fun aHeadsetThatArrivesAfterTheSettleTimeIsNotMadeToWaitAgain() = runTest {
        val cuePlayer = MockCuePlayer()
        val headset = FakeHeadsetPresence(connected = false)
        val session = createSession(backgroundScope.coroutineContext, isConnected = true)

        CueSessionAnnouncer(cuePlayer, headset, settle = 3.seconds).announceOpened(session)
        advanceTimeBy(6_000)
        runCurrent()
        headset.state.value = true
        runCurrent()

        assertEquals(listOf(Cue.LINK_UP), cuePlayer.played)
    }

    /** A second session must not inherit the first one's announcement. */
    @Test
    fun theAnnouncementOfOneSessionDoesNotCoverTheNext() = runTest {
        val cuePlayer = MockCuePlayer()
        val announcer = CueSessionAnnouncer(cuePlayer, FakeHeadsetPresence(connected = true), settle = 3.seconds)
        val first = createSession(backgroundScope.coroutineContext, isConnected = true, id = 1L)
        announcer.announceOpened(first)
        advanceTimeBy(3_001)
        runCurrent()
        announcer.announceClosing(first)
        first.closeForTest(CloseReason.LINK_LOST)
        cuePlayer.reset()

        val second = createSession(backgroundScope.coroutineContext, isConnected = true, id = 2L)
        announcer.announceOpened(second)
        advanceTimeBy(1_000)
        runCurrent()
        announcer.announceClosing(second)

        assertTrue("got: ${cuePlayer.played}", cuePlayer.played.isEmpty())
    }

    @Test
    fun cueSessionAnnouncerDoesNotPlayLinkDownOnClosingWhenNotConnected() = runTest {
        val cuePlayer = MockCuePlayer()
        val announcer = CueSessionAnnouncer(cuePlayer, FakeHeadsetPresence(connected = true), settle = Duration.ZERO)
        val session = createSession(backgroundScope.coroutineContext, isConnected = false)

        announcer.announceClosing(session)

        assertTrue(cuePlayer.played.isEmpty())
    }

    /** One announcer through one interruption: session 1 is lost and session 2 may take its place. */
    private inner class Cut(private val test: TestScope) {
        private val cuePlayer = MockCuePlayer()
        private val announcer = CueSessionAnnouncer(cuePlayer, FakeHeadsetPresence(connected = true), settle = 3.seconds)
        private val context = test.backgroundScope.coroutineContext
        private val lost = createSession(context, isConnected = true, id = 1L)
        private val next = createSession(context, isConnected = true, id = 2L)
        val played: List<Cue> get() = cuePlayer.played.toList()

        fun after(time: Duration) {
            test.advanceTimeBy(time)
            test.runCurrent()
        }

        fun open() = announcer.announceOpened(lost)

        suspend fun lose() {
            lost.expectRecoveryForTest()
            announcer.announceClosing(lost)
            lost.closeForTest(CloseReason.LINK_LOST)
            test.runCurrent()
        }

        fun tell(outcome: InterruptionOutcome) {
            announcer.announceInterruption(lost, outcome, next.takeIf { outcome == InterruptionOutcome.RESTORED })
            test.runCurrent()
        }

        fun closeRestored() = announcer.announceClosing(next)
    }

    @Test
    fun aShortCutIsSilentAndTheFinalCloseStillSounds() = runTest {
        val cut = Cut(this)
        cut.open()
        cut.after(10.seconds)
        cut.lose()
        cut.after(4.seconds)
        cut.tell(InterruptionOutcome.RESTORED)
        cut.after(10.seconds)
        assertEquals(listOf(Cue.LINK_UP), cut.played)

        cut.closeRestored()

        assertEquals(listOf(Cue.LINK_UP, Cue.LINK_DOWN), cut.played)
    }

    @Test
    fun losingTheLinkCancelsAPendingLinkUp() = runTest {
        val cut = Cut(this)
        cut.open()
        cut.after(2.seconds)
        cut.lose()
        cut.after(20.seconds)

        assertEquals(emptyList<Cue>(), cut.played)
    }

    @Test
    fun aLinkLostBeforeSettlingNeverSounds() = runTest {
        val cut = Cut(this)
        cut.open()
        cut.after(2.seconds)
        cut.lose()
        cut.after(10.seconds)
        cut.tell(InterruptionOutcome.GRACE_EXPIRED)
        cut.after(50.seconds)
        cut.tell(InterruptionOutcome.ENDED)

        assertEquals(emptyList<Cue>(), cut.played)
    }

    @Test
    fun aLongCutSoundsDownOnceAndUpAgain() = runTest {
        val cut = Cut(this)
        cut.open()
        cut.after(10.seconds)
        cut.lose()
        cut.after(10.seconds)
        cut.tell(InterruptionOutcome.GRACE_EXPIRED)
        assertEquals(listOf(Cue.LINK_UP, Cue.LINK_DOWN), cut.played)
        cut.after(5.seconds)
        cut.tell(InterruptionOutcome.RESTORED)
        cut.after(3.seconds)

        assertEquals(listOf(Cue.LINK_UP, Cue.LINK_DOWN, Cue.LINK_UP), cut.played)
    }

    @Test
    fun aRecoveryThatEndsSoundsDownOnlyOnce() = runTest {
        val cut = Cut(this)
        cut.open()
        cut.after(10.seconds)
        cut.lose()
        cut.after(10.seconds)
        cut.tell(InterruptionOutcome.GRACE_EXPIRED)
        cut.after(50.seconds)
        cut.tell(InterruptionOutcome.ENDED)

        assertEquals(listOf(Cue.LINK_UP, Cue.LINK_DOWN), cut.played)
    }

    @Test
    fun anEndWithinTheGraceSoundsDown() = runTest {
        val cut = Cut(this)
        cut.open()
        cut.after(10.seconds)
        cut.lose()
        cut.after(5.seconds)
        cut.tell(InterruptionOutcome.ENDED)

        assertEquals(listOf(Cue.LINK_UP, Cue.LINK_DOWN), cut.played)
    }

    @Test
    fun aRecoveredLinkThatNeverSettledWaitsLikeANewOne() = runTest {
        val cut = Cut(this)
        cut.open()
        cut.after(2.seconds)
        cut.lose()
        cut.tell(InterruptionOutcome.RESTORED)
        cut.after(2_999.milliseconds)
        assertEquals(emptyList<Cue>(), cut.played)
        cut.after(1.milliseconds)

        assertEquals(listOf(Cue.LINK_UP), cut.played)
    }

    // storedProfileResolver() (the shared StoredVehicleProfileResolver over a VehicleRepository)
    // is proven once, in :sab:session's own StoredProfileResolverTest, against the same
    // InMemoryVehicleRepository this module wires for the real app.

    private fun createSession(parentContext: CoroutineContext, isConnected: Boolean, id: Long = 1L): SabSession {
        val session = SabSession(
            id = id,
            macAddress = "AA:BB:CC:DD:EE:FF",
            origin = SessionOrigin.SCANNER,
            parent = parentContext,
            stallThreshold = null,
            onCloseRequested = { _, _ -> }
        )
        if (isConnected) {
            val vehicle = KnownVehicle(
                macAddress = "AA:BB:CC:DD:EE:FF",
                displayName = "Honda",
                vehicleInfo = VehicleInformation(
                    vehicleType = 0x01,
                    displayCapability = byteArrayOf(0x01, 0x02),
                    switchType = SwitchType.TYPE_B,
                    categoryId = 0x01,
                    seriesCode = "0583",
                    destinationId = DestinationId.EU
                )
            )
            session.markConnectedForTest(
                SabSessionState.Connected(
                    vehicle = vehicle,
                    session = SecuritySession("AA:BB:CC:DD:EE:FF", ByteArray(16))
                )
            )
        }
        return session
    }


    @Test
    fun cueSessionCloseInvalidatesPendingLinkUp() = runTest {
        val player = MockCuePlayer()
        val announcer = CueSessionAnnouncer(player, FakeHeadsetPresence(connected = true), CueSessionAnnouncer.LINK_SETTLE)
        val session = createSession(backgroundScope.coroutineContext, isConnected = true)
        announcer.announceOpened(session)
        runCurrent()
        announcer.announceClosing(session)
        advanceTimeBy(4000)
        runCurrent()
        assertEquals(emptyList<Cue>(), player.played)
    }
}
