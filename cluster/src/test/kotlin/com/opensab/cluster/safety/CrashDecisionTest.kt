package com.opensab.cluster.safety

import com.opensab.domain.audio.NoCuePlayer
import com.opensab.domain.message.SmsSender
import com.opensab.domain.safety.AccelSample
import com.opensab.domain.safety.AccelerometerSource
import com.opensab.domain.safety.CrashAlertSettings
import com.opensab.domain.safety.CrashDetector
import com.opensab.sab.session.CloseReason
import com.opensab.sab.session.SabSession
import com.opensab.sab.session.SessionOrigin
import com.opensab.sab.session.closeForTest
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * When a crash is announced and when it is not, around the end of a session. Keeping the phone awake
 * and logging how the samples arrive must never change one of these answers, whatever they cost.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CrashDecisionTest {

    /** What happens to the phone and the link. Between events it lies still, at 50 samples a second. */
    private sealed interface Event {
        val at: Long
    }

    private data class Open(override val at: Long) : Event

    /** Whoever closes before crash detection takes [others] ms, and the session is closed meanwhile. */
    private data class Close(override val at: Long, val others: Long = 0) : Event

    /** [skew] is how far the clock of the sensor is from the one of the phone in this sample. */
    private data class Felt(override val at: Long, val g: Double, val late: Long = 0, val skew: Long = 0) : Event

    /** The sensor delivers nothing of its own until [until]. */
    private data class Silent(override val at: Long, val until: Long) : Event

    private data class Case(val name: String, val sos: Int, val events: List<Event>, val skew: Long = 0)

    private fun case(name: String, sos: Int, vararg events: Event, skew: Long = 0) =
        Case(name, sos, events.toList(), skew)

    private val cases = listOf(
        case("impact before the close", 1, Open(0), Felt(9_990, HIT), Close(10_000)),
        case("impact long before the close", 1, Open(0), Felt(5_010, HIT), Close(10_000)),
        case("impact during the close, others still closing", 1, Open(0), Close(10_000, others = 50), Felt(10_030, HIT)),
        case("impact and the renewal with the close half done", 1, Open(0), Felt(119_980, HIT), Close(119_990, others = 20)),
        case("renewal while an impact awaits confirmation", 1, Open(0), Felt(118_010, HIT)),
        case("renewal after the close, impact pending", 1, Open(0), Felt(118_010, HIT), Close(119_000)),
        case("impact after the close", 0, Open(0), Close(10_000), Felt(10_110, HIT)),
        case("impact before the close, delivered after it", 0, Open(0), Felt(9_990, HIT, late = 30), Close(10_000)),
        case("back with an impact pending", 1, Open(0), Felt(9_990, HIT), Close(10_000), Open(11_000)),
        case("back with nothing pending", 0, Open(0), Close(10_000), Open(10_100)),
        case("back with nothing pending, then an impact", 1, Open(0), Close(10_000), Open(10_100), Felt(12_010, HIT)),
        case("impact without a session, delivered on coming back", 0,
            Open(0), Silent(9_990, until = 10_130), Close(10_000), Felt(10_020, HIT, late = 90), Open(10_100)),
        case("one sample ahead, impact after the close", 0,
            Open(0), Felt(9_710, 1.0, skew = 200), Close(10_010), Felt(10_110, HIT)),
        case("closed before any sample, sensor behind", 0,
            Open(0), Silent(0, until = 40), Close(10), Felt(30, HIT), skew = -1_000),
        case("sensor far behind, impact before the close", 1, Open(0), Felt(9_990, HIT), Close(10_000), skew = -90_000_000),
        case("sensor far ahead, impact before the close", 1, Open(0), Felt(9_990, HIT), Close(10_000), skew = 90_000_000),
        case("sensor far ahead, impact after the close", 0, Open(0), Close(10_000), Felt(10_110, HIT), skew = 90_000_000),
        case("impact and riding on", 0, Open(0), Felt(5_010, HIT), Felt(7_010, 2.0), Close(10_000)),
    )

    @Test
    fun everyEndOfASessionIsDecidedAsExpected() {
        assertEquals(cases.map { it.name to it.sos }, cases.map { it.name to it.sosSent() })
    }

    private fun Case.sosSent(): Int {
        var sent = 0
        runTest {
            val settings = MutableStateFlow(CrashAlertSettings(enabled = true, emergencyContactPhone = "+34600111222"))
            val sensor = Sensor()
            val controller = CrashAlertController(
                alertScope = backgroundScope,
                smsSender = object : SmsSender {
                    override suspend fun send(recipientNumber: String, text: String): Boolean {
                        sent++
                        return true
                    }
                },
                cuePlayer = NoCuePlayer,
                clockMillis = { testScheduler.currentTime },
                currentSettings = { settings.value },
            )
            val participant = CrashDetectionParticipant(
                controller = controller,
                settings = settings,
                accelerometerSource = AccelerometerSource { sensor.samples() },
                monitorScope = backgroundScope,
                clock = PhoneClock({ testScheduler.currentTime }, { testScheduler.currentTime }),
            )
            backgroundScope.launch { play(this@sosSent, sensor, participant) }
            advanceTimeBy(events.maxOf { it.at } + 60_000)
            runCurrent()
        }
        return sent
    }

    private suspend fun TestScope.play(case: Case, sensor: Sensor, participant: CrashDetectionParticipant) {
        val end = case.events.maxOf { it.at } + 10_000
        backgroundScope.launch {
            while (testScheduler.currentTime < end) {
                val now = testScheduler.currentTime
                if (case.events.none { it is Silent && now in it.at..<it.until }) sensor.deliver(1.0, now + case.skew)
                delay(20)
            }
        }
        var session: SabSession? = null
        case.events.sortedBy { it.at }.forEach { event ->
            delay(event.at - testScheduler.currentTime)
            when (event) {
                is Silent -> Unit
                is Open -> session = newSession().also { opened ->
                    opened.onClose(participant.name) { participant.onSessionClosing(opened) }
                    participant.onSessionStarted(opened)
                }
                is Close -> session?.let { closing ->
                    if (event.others > 0) closing.onClose("others") { delay(event.others) }
                    backgroundScope.launch { closing.closeForTest(CloseReason.LINK_LOST) }
                }
                is Felt -> {
                    val takenAt = event.at + case.skew + event.skew
                    val listener = sensor.listener
                    backgroundScope.launch {
                        delay(event.late)
                        sensor.deliver(event.g, takenAt, listener)
                    }
                }
            }
        }
    }

    private fun TestScope.newSession() = SabSession(
        id = 1,
        macAddress = "02:00:00:00:00:AB",
        origin = SessionOrigin.RECEIVER,
        parent = backgroundScope.coroutineContext,
        stallThreshold = null,
        onCloseRequested = { _, _ -> },
    )

    /** Like the platform one: a sample goes to whoever was listening when it was taken. */
    private class Sensor {
        var listener: ((AccelSample) -> Unit)? = null

        fun samples() = callbackFlow {
            val mine: (AccelSample) -> Unit = { trySend(it) }
            listener = mine
            awaitClose { if (listener === mine) listener = null }
        }

        fun deliver(g: Double, takenAt: Long, to: ((AccelSample) -> Unit)? = listener) {
            to?.invoke(AccelSample(0.0, 0.0, g * CrashDetector.STANDARD_GRAVITY, takenAt))
        }
    }

    private companion object {
        const val HIT = 8.0
    }
}
