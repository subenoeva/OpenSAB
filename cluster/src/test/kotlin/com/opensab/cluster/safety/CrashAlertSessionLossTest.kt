package com.opensab.cluster.safety

import com.opensab.domain.audio.NoCuePlayer
import com.opensab.domain.message.SmsSender
import com.opensab.domain.safety.AccelSample
import com.opensab.domain.safety.AccelerometerSource
import com.opensab.domain.safety.CrashAlertSettings
import com.opensab.domain.safety.CrashDetector
import com.opensab.domain.safety.CrashSensitivity
import com.opensab.sab.protocol.vehicle.DestinationId
import com.opensab.sab.protocol.vehicle.SwitchType
import com.opensab.sab.protocol.vehicle.VehicleInformation
import com.opensab.sab.session.CloseReason
import com.opensab.sab.session.SabSession
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.SessionOrigin
import com.opensab.sab.session.closeForTest
import com.opensab.sab.session.crypto.SecuritySession
import com.opensab.sab.session.markConnectedForTest
import com.opensab.sab.session.vehicle.KnownVehicle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A crash is exactly when the motorcycle goes silent: the alert must not depend on the session. */
@OptIn(ExperimentalCoroutinesApi::class)
class CrashAlertSessionLossTest {

    private class Rig(private val test: TestScope) {
        val samples = MutableSharedFlow<AccelSample>(extraBufferCapacity = 64)
        val settings = MutableStateFlow(
            CrashAlertSettings(enabled = true, emergencyContactPhone = "+34600111222", countdownSeconds = 30)
        )
        val sent = mutableListOf<String>()
        var sendResult: suspend () -> Boolean = { true }
        var collectors = 0
        var awakeLeases = 0
        val controller = CrashAlertController(
            alertScope = test.backgroundScope,
            smsSender = object : SmsSender {
                override suspend fun send(recipientNumber: String, text: String): Boolean {
                    sent += text
                    return sendResult()
                }
            },
            cuePlayer = NoCuePlayer,
            clockMillis = { test.testScheduler.currentTime },
            currentSettings = { settings.value },
        )
        val participant = CrashDetectionParticipant(
            controller = controller,
            settings = settings,
            accelerometerSource = AccelerometerSource {
                samples.onStart { collectors++ }.onCompletion { collectors-- }
            },
            monitorScope = test.backgroundScope,
            clock = PhoneClock({ test.testScheduler.currentTime }, { test.testScheduler.currentTime }),
            holdAwake = {
                awakeLeases++
                AutoCloseable { awakeLeases-- }
            },
        )
        val emergency = CrashEmergency(controller.state, participant.confirmingImpact, participant.catchingUp)
        private var nextId = 1L

        fun open(vehicleName: String? = null): SabSession = SabSession(
            id = nextId++,
            macAddress = "02:00:00:00:00:AB",
            origin = SessionOrigin.RECEIVER,
            parent = test.backgroundScope.coroutineContext,
            stallThreshold = null,
            onCloseRequested = { _, _ -> },
        ).also {
            if (vehicleName != null) it.markConnectedForTest(connectedTo(vehicleName))
            participant.onSessionStarted(it)
            test.runCurrent()
        }

        suspend fun close(session: SabSession, reason: CloseReason) {
            participant.onSessionClosing(session)
            session.closeForTest(reason)
            test.runCurrent()
        }

        private fun connectedTo(vehicleName: String): SabSessionState.Connected {
            val mac = "02:00:00:00:00:AB"
            val vehicle = KnownVehicle(
                mac,
                vehicleName,
                VehicleInformation(1, ByteArray(2), SwitchType.TYPE_B, 1, "RH10", DestinationId.EU)
            )
            return SabSessionState.Connected(vehicle, SecuritySession(mac, ByteArray(16)))
        }

        fun feel(totalG: Double, atMillis: Long) {
            receive(totalG, atMillis)
            test.runCurrent()
        }

        /** The sensor delivers, and nothing else gets to run yet. */
        fun receive(totalG: Double, atMillis: Long) {
            samples.tryEmit(AccelSample(0.0, 0.0, totalG * CrashDetector.STANDARD_GRAVITY, atMillis))
        }

        fun smsSentAtTheEnd(): Int {
            test.advanceTimeBy(70_000)
            test.runCurrent()
            return sent.size
        }

        fun crash(atMillis: Long) {
            feel(8.0, atMillis)
            feel(1.0, atMillis + 2_000)
            feel(1.0, atMillis + 5_500)
        }
    }

    @Test
    fun losingTheLinkDuringTheCountdownStillSendsTheSos() = runTest {
        val rig = Rig(this)
        val session = rig.open()
        rig.crash(atMillis = 1_000)
        assertEquals(CrashAlertState.Countdown(30), rig.controller.state.value)
        advanceTimeBy(10_000)

        rig.close(session, CloseReason.LINK_LOST)
        assertEquals(CrashAlertState.Countdown(20), rig.controller.state.value)
        advanceTimeBy(20_000)
        runCurrent()

        assertEquals(1, rig.sent.size)
    }

    @Test
    fun aRequestedDisconnectDoesNotSilenceAnAlertAlreadyStarted() = runTest {
        val rig = Rig(this)
        val session = rig.open()
        rig.crash(atMillis = 1_000)

        rig.close(session, CloseReason.DISCONNECT)
        advanceTimeBy(30_000)
        runCurrent()

        assertEquals(1, rig.sent.size)
    }

    @Test
    fun anImpactAwaitingConfirmationIsStillConfirmedAfterTheLinkDrops() = runTest {
        val rig = Rig(this)
        val session = rig.open()
        rig.feel(8.0, atMillis = 1_000)
        rig.feel(1.0, atMillis = 3_000)

        rig.close(session, CloseReason.LINK_LOST)
        rig.feel(1.0, atMillis = 6_500)

        assertTrue(rig.controller.state.value is CrashAlertState.Countdown)
        advanceTimeBy(30_000)
        runCurrent()
        assertEquals(1, rig.sent.size)
    }

    @Test
    fun reconnectingWhileAnImpactAwaitsConfirmationKeepsIt() = runTest {
        val rig = Rig(this)
        val session = rig.open()
        rig.feel(8.0, atMillis = 1_000)
        rig.close(session, CloseReason.LINK_LOST)

        rig.open()
        rig.feel(1.0, atMillis = 3_000)
        rig.feel(1.0, atMillis = 6_500)
        assertTrue(rig.controller.state.value is CrashAlertState.Countdown)
        advanceTimeBy(30_000)
        runCurrent()

        assertEquals(1, rig.sent.size)
    }

    @Test
    fun reconnectingDuringTheCountdownNeverProducesASecondSos() = runTest {
        val rig = Rig(this)
        val session = rig.open()
        rig.crash(atMillis = 1_000)
        rig.close(session, CloseReason.LINK_LOST)

        rig.open()
        rig.crash(atMillis = 10_000)
        advanceTimeBy(35_000)
        runCurrent()
        rig.crash(atMillis = 60_000)
        advanceTimeBy(31_000)
        runCurrent()

        assertEquals(1, rig.sent.size)
    }

    @Test
    fun closingTheSessionStillEndsASimulation() = runTest {
        val rig = Rig(this)
        val session = rig.open()
        rig.controller.startCountdown(isSimulation = true, overrideScope = backgroundScope)
        runCurrent()

        rig.close(session, CloseReason.DISCONNECT)

        assertEquals(CrashAlertState.Idle, rig.controller.state.value)
    }

    @Test
    fun anSmsInFlightWhenTheLinkDropsKeepsItsResultAndCooldown() = runTest {
        val rig = Rig(this)
        val result = CompletableDeferred<Boolean>()
        rig.sendResult = { result.await() }
        val session = rig.open()
        rig.crash(atMillis = 1_000)
        advanceTimeBy(30_000)
        runCurrent()
        assertEquals(CrashAlertState.SosSending, rig.controller.state.value)

        rig.close(session, CloseReason.LINK_LOST)
        rig.open()
        result.complete(true)
        runCurrent()
        assertEquals(CrashAlertState.SosSent(), rig.controller.state.value)
        advanceTimeBy(6_000)
        rig.crash(atMillis = 40_000)

        assertEquals(CrashAlertState.Idle, rig.controller.state.value)
        assertEquals(1, rig.sent.size)
    }

    @Test
    fun anImpactThatTurnsOutToBeNothingEndsTheWatchOfAClosedSession() = runTest {
        val rig = Rig(this)
        val session = rig.open()
        rig.feel(8.0, atMillis = 1_000)
        rig.close(session, CloseReason.LINK_LOST)
        assertEquals(1, rig.collectors)
        assertTrue(rig.emergency.isOngoing())

        rig.feel(2.0, atMillis = 3_000)

        assertFalse(rig.emergency.isOngoing())
        assertEquals(0, rig.collectors)
        assertEquals(0, rig.awakeLeases)
        assertEquals(CrashAlertState.Idle, rig.controller.state.value)
    }

    @Test
    fun aClosedSessionStopsWatchingWhenTheSensorGoesSilent() = runTest {
        val rig = Rig(this)
        val session = rig.open()
        rig.feel(8.0, atMillis = 1_000)
        assertEquals(1, rig.awakeLeases)
        rig.close(session, CloseReason.LINK_LOST)

        advanceTimeBy(CrashDetectionParticipant.LINGER_MILLIS)
        runCurrent()

        assertFalse(rig.emergency.isOngoing())
        assertEquals(0, rig.collectors)
        assertEquals(0, rig.awakeLeases)
    }

    @Test
    fun aReconnectionOutlivesTheTimeoutOfTheSessionBefore() = runTest {
        val rig = Rig(this)
        val session = rig.open()
        rig.feel(8.0, atMillis = 1_000)
        rig.close(session, CloseReason.LINK_LOST)
        rig.open()

        advanceTimeBy(CrashDetectionParticipant.LINGER_MILLIS * 2)
        runCurrent()

        assertEquals(1, rig.collectors)
    }

    @Test
    fun withNothingPendingTheWatchEndsWithTheFirstSampleAfterTheSession() = runTest {
        val rig = Rig(this)
        val session = rig.open()
        rig.feel(1.0, atMillis = 1_000)

        rig.close(session, CloseReason.DISCONNECT)
        rig.crash(atMillis = 2_000)

        assertEquals(0, rig.collectors)
        assertEquals(CrashAlertState.Idle, rig.controller.state.value)
    }

    @Test
    fun turningDetectionOffDropsThePendingImpactOfAClosedSession() = runTest {
        val rig = Rig(this)
        val session = rig.open()
        rig.feel(8.0, atMillis = 1_000)
        rig.close(session, CloseReason.LINK_LOST)

        rig.settings.value = rig.settings.value.copy(enabled = false)
        runCurrent()

        assertFalse(rig.emergency.isOngoing())
        assertEquals(0, rig.collectors)
    }

    @Test
    fun anImpactReceivedJustBeforeTheSessionEndsIsNotLost() {
        for (reason in listOf(CloseReason.LINK_LOST, CloseReason.DISCONNECT)) runTest {
            val rig = Rig(this)
            val session = rig.open()
            rig.receive(8.0, atMillis = 1_000)

            rig.close(session, reason)
            rig.feel(1.0, atMillis = 3_000)
            rig.feel(1.0, atMillis = 6_500)

            assertEquals("$reason", 1, rig.smsSentAtTheEnd())
        }
    }

    @Test
    fun theSampleThatConfirmsTheImpactIsNotLostWithTheSession() = runTest {
        val rig = Rig(this)
        val session = rig.open()
        rig.receive(8.0, atMillis = 1_000)
        rig.receive(1.0, atMillis = 3_000)
        rig.receive(1.0, atMillis = 6_500)

        rig.close(session, CloseReason.LINK_LOST)

        assertEquals(1, rig.smsSentAtTheEnd())
    }

    private val otherSettings = listOf<(CrashAlertSettings) -> CrashAlertSettings>(
        { it.copy(countdownSeconds = 15) },
        { it.copy(sensitivity = CrashSensitivity.LOW) },
        { it.copy(emergencyContactName = "Ana") },
        { it.copy(emergencyContactPhone = "+34600111333") },
    )

    @Test
    fun changingAnotherSettingAfterTheSessionEndedKeepsThePendingImpact() {
        for (change in otherSettings) runTest {
            val rig = Rig(this)
            val session = rig.open()
            rig.feel(8.0, atMillis = 1_000)
            rig.close(session, CloseReason.DISCONNECT)

            rig.settings.value = change(rig.settings.value)
            runCurrent()
            rig.feel(1.0, atMillis = 3_000)
            rig.feel(1.0, atMillis = 6_500)

            assertEquals("${rig.settings.value}", 1, rig.smsSentAtTheEnd())
        }
    }

    @Test
    fun changingAnotherSettingWhileConnectedKeepsThePendingImpact() {
        for (change in otherSettings) runTest {
            val rig = Rig(this)
            rig.open()
            rig.receive(8.0, atMillis = 1_000)
            rig.settings.value = change(rig.settings.value)
            runCurrent()
            rig.feel(1.0, atMillis = 3_000)
            rig.feel(1.0, atMillis = 6_500)

            assertEquals("${rig.settings.value}", 1, rig.smsSentAtTheEnd())
        }
    }

    @Test
    fun aPhoneThatCannotBeDialledIsNotWatchedFor() = runTest {
        val rig = Rig(this)
        rig.settings.value = rig.settings.value.copy(emergencyContactPhone = "+")
        rig.open()

        assertEquals(0, rig.collectors)
    }

    @Test
    fun aNewSensitivityAppliesToTheNextImpact() = runTest {
        val rig = Rig(this)
        rig.open()
        rig.settings.value = rig.settings.value.copy(sensitivity = CrashSensitivity.LOW)
        runCurrent()
        rig.feel(5.0, atMillis = 1_000)
        assertFalse(rig.participant.confirmingImpact.value)

        rig.settings.value = rig.settings.value.copy(sensitivity = CrashSensitivity.HIGH)
        runCurrent()
        rig.feel(4.0, atMillis = 2_000)

        assertTrue(rig.participant.confirmingImpact.value)
    }

    @Test
    fun theEmergencyIsNeverSeenAsOverBetweenTheImpactAndTheCountdown() = runTest {
        val rig = Rig(this)
        val seen = mutableListOf<Boolean>()
        backgroundScope.launch { rig.emergency.ongoing.collect { seen += it } }
        val session = rig.open()
        rig.crash(atMillis = 1_000)
        rig.close(session, CloseReason.LINK_LOST)
        advanceTimeBy(30_000)
        runCurrent()
        assertEquals(listOf(false, true), seen)

        advanceTimeBy(6_000)
        runCurrent()
        assertEquals(listOf(false, true, false), seen)
        assertEquals("Every wake lock is given back", 0, rig.awakeLeases)
    }

    @Test
    fun aSimulationIsNotAnEmergency() = runTest {
        val rig = Rig(this)
        rig.controller.startCountdown(isSimulation = true)
        runCurrent()

        assertFalse(rig.emergency.isOngoing())
    }

    @Test
    fun theMessageNamesTheMotorcycleOfTheLostSession() = runTest {
        val rig = Rig(this)
        val session = rig.open(vehicleName = "Forza 750")
        rig.crash(atMillis = 1_000)
        rig.close(session, CloseReason.LINK_LOST)
        advanceTimeBy(30_000)
        runCurrent()

        assertTrue(rig.sent.single().contains("Forza 750"))
    }
}
