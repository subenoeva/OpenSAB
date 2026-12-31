package com.opensab.cluster

import com.opensab.domain.music.MusicState
import com.opensab.domain.music.PlaybackStatus
import com.opensab.domain.music.RecordingMusicManager
import com.opensab.domain.music.RecordingPauseHandle
import com.opensab.sab.protocol.vehicle.DestinationId
import com.opensab.sab.protocol.vehicle.SwitchType
import com.opensab.sab.protocol.vehicle.VehicleInformation
import com.opensab.sab.session.CloseReason
import com.opensab.sab.session.InterruptionOutcome
import com.opensab.sab.session.InterruptionOutcome.ENDED
import com.opensab.sab.session.InterruptionOutcome.GRACE_EXPIRED
import com.opensab.sab.session.InterruptionOutcome.RESTORED
import com.opensab.sab.session.SabSession
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.SessionOrigin
import com.opensab.sab.session.closeForTest
import com.opensab.sab.session.crypto.SecuritySession
import com.opensab.sab.session.expectRecoveryForTest
import com.opensab.sab.session.markConnectedForTest
import com.opensab.sab.session.markRecoveryForTest
import com.opensab.sab.session.vehicle.KnownVehicle
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AutoPauseMusicParticipantTest {

    private val vehicle = KnownVehicle(
        macAddress = "AA:BB:CC:DD:EE:FF",
        displayName = "Honda CB650R",
        vehicleInfo = VehicleInformation(
            vehicleType = 0x01,
            displayCapability = byteArrayOf(0x01, 0x02),
            switchType = SwitchType.TYPE_B,
            categoryId = 0x01,
            seriesCode = "RH10",
            destinationId = DestinationId.EU,
        )
    )

    private fun TestScope.connectedSession() = SabSession(
        id = 1,
        macAddress = vehicle.macAddress,
        origin = SessionOrigin.RECEIVER,
        parent = backgroundScope.coroutineContext,
        stallThreshold = null,
        onCloseRequested = { _, _ -> }
    ).apply {
        markConnectedForTest(SabSessionState.Connected(vehicle, SecuritySession(vehicle.macAddress, ByteArray(16))))
    }

    @Test
    fun pausesOnceOnCloseWhenEnabledAndPlaying() = runTest {
        val music = RecordingMusicManager().apply { state.value = MusicState(status = PlaybackStatus.PLAYING) }
        val session = connectedSession()
        val participant = AutoPauseMusicParticipant(music, enabled = flowOf(true))

        participant.onSessionStarted(session)
        runCurrent()
        participant.onSessionClosing(session)

        assertEquals(1, music.pauseCalls)
        session.closeForTest(CloseReason.DISCONNECT)
    }

    @Test
    fun doesNothingOnCloseWhenDisabled() = runTest {
        val music = RecordingMusicManager().apply { state.value = MusicState(status = PlaybackStatus.PLAYING) }
        val session = connectedSession()
        val participant = AutoPauseMusicParticipant(music, enabled = flowOf(false))

        participant.onSessionStarted(session)
        runCurrent()
        participant.onSessionClosing(session)

        assertEquals(0, music.pauseCalls)
        session.closeForTest(CloseReason.DISCONNECT)
    }

    @Test
    fun doesNothingOnCloseWhenAlreadyPaused() = runTest {
        val music = RecordingMusicManager().apply { state.value = MusicState(status = PlaybackStatus.PAUSED) }
        val session = connectedSession()
        val participant = AutoPauseMusicParticipant(music, enabled = flowOf(true))

        participant.onSessionStarted(session)
        runCurrent()
        participant.onSessionClosing(session)

        assertEquals(0, music.pauseCalls)
        session.closeForTest(CloseReason.DISCONNECT)
    }

    @Test
    fun respectsSettingToggledMidSession() = runTest {
        val music = RecordingMusicManager().apply { state.value = MusicState(status = PlaybackStatus.PLAYING) }
        val enabled = MutableStateFlow(false)
        val session = connectedSession()
        val participant = AutoPauseMusicParticipant(music, enabled = enabled)

        participant.onSessionStarted(session)
        runCurrent()
        enabled.value = true
        runCurrent()
        participant.onSessionClosing(session)

        assertEquals(1, music.pauseCalls)
        session.closeForTest(CloseReason.DISCONNECT)
    }

    /** Music sounding, on a session that can be lost, recovered and closed for good. */
    private inner class Cut(private val test: TestScope, enabled: Boolean = true) {
        val player = RecordingPauseHandle()
        val music = RecordingMusicManager().apply {
            state.value = MusicState(status = PlaybackStatus.PLAYING)
            handle = player
        }
        private val participant = AutoPauseMusicParticipant(music, enabled = flowOf(enabled))
        val pauses: Int get() = player.pauses + music.pauseCalls

        fun start(recovering: Boolean = false): SabSession = test.connectedSession().also {
            if (recovering) it.markRecoveryForTest()
            participant.onSessionStarted(it)
            test.runCurrent()
        }

        fun lose(session: SabSession) {
            session.expectRecoveryForTest()
            participant.onSessionClosing(session)
        }

        fun close(session: SabSession) = participant.onSessionClosing(session)

        fun tell(vararg outcomes: InterruptionOutcome) = outcomes.forEach(participant::onInterruption)
    }

    @Test
    fun aShortCutDoesNotTouchTheMusic() = runTest {
        val cut = Cut(this)
        cut.lose(cut.start())
        cut.start(recovering = true)
        cut.tell(RESTORED)

        assertEquals(0, cut.pauses)
        assertEquals(0, cut.player.resumes)
        assertEquals(0, cut.music.playCalls)
    }

    @Test
    fun aLongCutPausesThroughTheHandleAndResumes() = runTest {
        val cut = Cut(this)
        cut.lose(cut.start())
        cut.tell(GRACE_EXPIRED)
        assertEquals(1, cut.player.pauses)
        assertEquals("the manager has let go of the player", 0, cut.music.pauseCalls)
        assertEquals(0, cut.music.playCalls)

        cut.start(recovering = true)
        cut.tell(RESTORED)

        assertEquals("the player that was paused", 1, cut.player.resumes)
        assertEquals("and not whichever the manager would choose", 0, cut.music.playCalls)
        assertEquals(1, cut.pauses)
    }

    /** By the time the link is back another player may be the current one. */
    @Test
    fun theOneResumedIsTheOnePausedThoughAnotherTookItsPlace() = runTest {
        val cut = Cut(this)
        cut.lose(cut.start())
        cut.tell(GRACE_EXPIRED)
        val other = RecordingPauseHandle(playing = false)
        cut.music.handle = other
        cut.lose(cut.start(recovering = true))
        cut.start(recovering = true)
        cut.tell(RESTORED)

        assertEquals(1, cut.player.resumes)
        assertEquals(0, other.resumes)
        assertEquals(0, cut.music.playCalls)
    }

    @Test
    fun musicTheRiderPausedStaysPaused() = runTest {
        val cut = Cut(this)
        cut.lose(cut.start())
        cut.player.playing = false
        cut.tell(GRACE_EXPIRED)
        cut.start(recovering = true)
        cut.tell(RESTORED)

        assertEquals(0, cut.pauses)
        assertEquals(0, cut.player.resumes)
        assertEquals(0, cut.music.playCalls)
    }

    @Test
    fun anEndPausesIfNothingHadYet() = runTest {
        val soon = Cut(this)
        soon.lose(soon.start())
        soon.tell(ENDED)
        assertEquals(1, soon.pauses)

        val late = Cut(this)
        late.lose(late.start())
        late.tell(GRACE_EXPIRED, ENDED)
        assertEquals(1, late.pauses)
        assertEquals(0, late.music.playCalls)
    }

    @Test
    fun aFailedAttemptKeepsTheFirstHandle() = runTest {
        val cut = Cut(this)
        cut.lose(cut.start())
        cut.music.handle = null
        cut.lose(cut.start(recovering = true))
        cut.tell(ENDED)

        assertEquals(1, cut.player.pauses)
    }

    @Test
    fun aFinalAttemptThatHadStartedPausesOnlyOnce() = runTest {
        for (graceExpires in listOf(false, true)) {
            val cut = Cut(this)
            cut.lose(cut.start())
            if (graceExpires) cut.tell(GRACE_EXPIRED)
            cut.close(cut.start(recovering = true))
            cut.tell(ENDED)

            assertEquals("grace expired: $graceExpires", 1, cut.pauses)
        }
    }

    @Test
    fun musicTheRiderStartedAgainIsNotPausedTwice() = runTest {
        val cut = Cut(this)
        cut.lose(cut.start())
        cut.tell(GRACE_EXPIRED)
        cut.player.playing = true
        cut.tell(ENDED)

        assertEquals(1, cut.pauses)
    }

    @Test
    fun aGraceThatExpiresBeforeTheCloseStillPauses() = runTest {
        val cut = Cut(this)
        val session = cut.start()
        cut.tell(GRACE_EXPIRED)
        assertEquals(1, cut.pauses)

        cut.lose(session)
        assertEquals(1, cut.pauses)
        cut.tell(ENDED)
        assertEquals(1, cut.pauses)
    }

    @Test
    fun theNextInterruptionPausesAgain() = runTest {
        val cut = Cut(this)
        var session = cut.start()
        repeat(2) {
            cut.player.playing = true
            cut.lose(session)
            cut.tell(GRACE_EXPIRED)
            session = cut.start(recovering = true)
            cut.tell(RESTORED)
        }

        assertEquals(2, cut.pauses)
        assertEquals(2, cut.player.resumes)
    }

    @Test
    fun withTheSettingOffNothingIsPaused() = runTest {
        for (outcomes in listOf(arrayOf(ENDED), arrayOf(GRACE_EXPIRED, ENDED), arrayOf(GRACE_EXPIRED, RESTORED))) {
            val cut = Cut(this, enabled = false)
            cut.lose(cut.start())
            cut.tell(*outcomes)

            assertEquals(outcomes.joinToString(), 0, cut.pauses)
            assertEquals(outcomes.joinToString(), 0, cut.player.resumes)
            assertEquals(outcomes.joinToString(), 0, cut.music.playCalls)
        }
    }

    @Test
    fun aNormalCloseStillPausesAtOnce() = runTest {
        val cut = Cut(this)
        cut.close(cut.start())

        assertEquals(1, cut.music.pauseCalls)
        assertEquals(0, cut.player.pauses)
    }
}
