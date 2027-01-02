package com.opensab.app.e2e

import com.opensab.app.ui.MainDispatcherRule
import com.opensab.cluster.safety.CrashAlertState
import com.opensab.domain.call.CallCommands
import com.opensab.domain.call.callBusWithShade
import com.opensab.domain.message.MessageNotification
import com.opensab.domain.message.MessageNotificationEvent
import com.opensab.domain.music.LivePlayback
import com.opensab.domain.music.PlaybackStatus
import com.opensab.domain.music.TrackMetadata
import com.opensab.domain.nav.ManeuverType
import com.opensab.domain.nav.NavInstruction
import com.opensab.domain.ride.Fix
import com.opensab.domain.ride.LiveRideStatus
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.InboundMessageMode
import com.opensab.domain.settings.MessagePreviewMode
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.projection.ActiveIndicator
import com.opensab.sab.protocol.projection.CommandId
import com.opensab.sab.protocol.projection.IconId
import com.opensab.sab.session.LinkRecoveryPolicy
import com.opensab.sab.session.SabSessionState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** Messages, songs and the ride at the bottom of the cluster, from the phone to the wire, on the real graph. */
@OptIn(ExperimentalCoroutinesApi::class)
class IdleBottomStripE2eTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private fun AppSettings.ignoringMessages() = copy(inboundMessageMode = InboundMessageMode.IGNORE)

    private fun AppSettings.allOn() = ignoringMessages().copy(
        messagePreviewMode = MessagePreviewMode.SENDER_AND_TEXT,
        nowPlayingStrip = true,
        rideSummaryStrip = true
    )

    private inner class Motorcycle(
        private val test: TestScope,
        profile: BtuProfile = BtuProfile(),
        recovery: LinkRecoveryPolicy = LinkRecoveryPolicy.NONE,
        settings: AppSettings.() -> AppSettings = { allOn() }
    ) {
        val harness = SessionHarness(
            test.backgroundScope,
            btu = BtuSimulator(profile = profile),
            callBus = callBusWithShade(),
            crashClockMillis = { test.testScheduler.currentTime },
            recovery = recovery
        ).also { it.settings.set(settings) }

        val btu get() = harness.linked
        val popUps get() = btu.frames.filter { it.commandId == CommandId.POP_UP.value }

        suspend fun connect() = apply {
            harness.connect().getOrThrow()
            test.runCurrent()
        }

        suspend fun granted() = connect().apply { grant() }

        suspend fun grant() {
            btu.grantSabMode()
            test.runCurrent()
        }

        fun after(time: Duration) {
            test.advanceTimeBy(time)
            test.runCurrent()
        }

        fun play(title: String) {
            harness.media.setStatus(PlaybackStatus.PLAYING)
            harness.media.live.value = LivePlayback(1, TrackMetadata(title, "Artist"), PlaybackStatus.PLAYING)
            test.runCurrent()
        }

        fun receive(text: String, key: String = "ana") {
            harness.messageBus.post(
                MessageNotificationEvent.Posted(
                    MessageNotification(
                        packageName = "com.whatsapp",
                        key = key,
                        title = "Ana",
                        text = text,
                        conversationTitle = null,
                        isGroupConversation = false,
                        isGroupSummary = false,
                        isOngoing = false,
                        postTimeMillis = 1_700_000_000_000L
                    )
                )
            )
            test.runCurrent()
        }

        suspend fun ride() {
            repeat(30) {
                harness.ridePositions.emit(
                    Fix(
                        timeMillis = 1_781_429_400_000L + it * 1_000L,
                        latitude = 42.5,
                        longitude = -8.8 + it * 10.0 / 82_000.0,
                        speedMps = 10.0,
                        horizontalAccuracyMeters = 4.0
                    )
                )
            }
            test.runCurrent()
            assertEquals(LiveRideStatus.RECORDING, harness.rideRecorder.live.value?.status)
        }

        fun guide(distance: String?) {
            harness.navigationBus.post(
                distance?.let {
                    NavInstruction("Turn right", "Gran Via", distanceFormatted = it, maneuver = ManeuverType.TURN_RIGHT)
                }
            )
            test.runCurrent()
        }
    }

    private fun WireFrame.says(text: String) = payload.containsUtf8(text)

    /** What the idle strips of these tests say. */
    private fun WireFrame.isIdle() = says("Ana: ") || says("Artist") || says(" km")

    /** Every byte written up to the first page, the status bar included. */
    private fun Motorcycle.opening(): List<List<Byte>> {
        val frames = btu.frames
        return frames.take(frames.indexOfFirst { it.commandId == PAGE } + 1).map { it.payload.toList() }
    }

    /** With the ride recording, music playing and a message before the cluster gives its screen. */
    @Test
    fun theOpeningIsTheSameWithEverythingOn() {
        for (grantAfter in listOf(800.milliseconds, 4_900.milliseconds)) {
            fun openingWith(settings: AppSettings.() -> AppSettings): List<List<Byte>> {
                lateinit var opening: List<List<Byte>>
                runTest {
                    val motorcycle = Motorcycle(this, settings = settings).connect()
                    motorcycle.ride()
                    motorcycle.play("A")
                    motorcycle.receive("Before the screen")
                    motorcycle.after(grantAfter)
                    val before = motorcycle.btu.frames.map { it.commandId }
                    assertTrue("$before", before.none { it == PAGE || it == CommandId.POP_UP.value })
                    assertEquals(1, before.count { it == CommandId.REQUEST_SAB_MODE.value })
                    assertTrue(motorcycle.btu.indicatorMasks.any { it and ActiveIndicator.MESSAGE.bit != 0 })

                    motorcycle.grant()
                    assertEquals("RootMenu", motorcycle.harness.engine.stack.peek()?.name)
                    opening = motorcycle.opening()
                    motorcycle.after(10.seconds)
                    assertTrue("nothing of before is told later", motorcycle.popUps.none { it.says("Before") || it.says("Artist") })
                    assertEquals(
                        "the ride is, behind the root",
                        if (settings(AppSettings()).rideSummaryStrip) 1 else 0,
                        motorcycle.popUps.count { it.says(" km") }
                    )
                }
                return opening
            }
            assertEquals("$grantAfter", openingWith { ignoringMessages() }, openingWith { allOn() })
        }
    }

    @Test
    fun aPriorInterruptionGoesFirst() {
        val interruptions = mapOf<String, (Motorcycle) -> Unit>(
            "CallPage" to { it.harness.callDriver.post(callerName = "Marta", callerNumber = "+34600000000") },
            "CrashCountdownPage" to { it.harness.crashAlertController.startCountdown(isSimulation = true) }
        )
        for ((page, interrupt) in interruptions) {
            fun openingWith(settings: AppSettings.() -> AppSettings): List<List<Byte>> {
                lateinit var opening: List<List<Byte>>
                runTest {
                    val motorcycle = Motorcycle(this, settings = settings).connect()
                    motorcycle.ride()
                    interrupt(motorcycle)
                    motorcycle.after(500.milliseconds)
                    assertTrue(motorcycle.btu.baseFrames().isEmpty())
                    motorcycle.grant()
                    assertEquals(page, motorcycle.harness.engine.stack.peek()?.name)
                    opening = motorcycle.opening()
                    val isOn = settings(AppSettings()).rideSummaryStrip
                    val idle = motorcycle.btu.frames.indexOfFirst { it.commandId == CommandId.POP_UP.value && it.isIdle() }
                    if (page == "CallPage" && isOn) {
                        assertTrue("behind the call", idle >= opening.size)
                    } else {
                        assertEquals(-1, idle)
                    }
                    if (page == "CrashCountdownPage") {
                        motorcycle.receive("During the alert")
                        motorcycle.after(5.seconds)
                        assertFalse(motorcycle.harness.crashAlertController.state.value is CrashAlertState.Idle)
                        assertTrue(motorcycle.popUps.none { it.isIdle() })
                    }
                }
                return opening
            }
            assertEquals(page, openingWith { ignoringMessages() }, openingWith { allOn() })
        }
    }

    @Test
    fun byDefaultNothingIsWritten() = runTest {
        val motorcycle = Motorcycle(this) { this }.granted()
        motorcycle.ride()
        motorcycle.play("A")
        motorcycle.after(10.seconds)
        motorcycle.play("B")
        motorcycle.receive("See you")
        motorcycle.after(60.seconds)
        assertEquals(0, motorcycle.popUps.size)
    }

    @Test
    fun itGoesDownTheLadder() {
        // The measured cluster, which is 10.01 in two bytes, leaves a hole for the icons it does not paint.
        val icons = mapOf(
            "\u000A\u0001" to (IconId.IC_NONE to IconId.IC_NONE),
            "1.0.0" to (IconId.MESSAGE to IconId.MUSIC)
        )
        for ((firmware, icon) in icons) runTest {
            val motorcycle = Motorcycle(this, BtuProfile(firmwareVersion = firmware)).granted()
            motorcycle.guide("200 m")
            motorcycle.play("A")
            motorcycle.ride()
            motorcycle.after(5.seconds)
            val before = motorcycle.popUps.size
            assertEquals("only the turn", 1, before)

            fun assertWritten(vararg strips: Triple<ColorId, IconId, String>) {
                val written = motorcycle.popUps.drop(before)
                assertEquals("$firmware, $written", strips.size, written.size)
                for ((frame, strip) in written zip strips) {
                    assertEquals(strip.first.id, frame.payload[2].toInt() and 0xFF)
                    assertEquals(strip.second.id, frame.payload[3].toInt() and 0xFF)
                    assertTrue("$firmware: ${strip.third}", frame.says(strip.third))
                }
            }

            val message = Triple(ColorId.BLUE, icon.first, "Ana: See you")
            val ride = Triple(ColorId.GREEN, IconId.DA_TURN_MYLOCATION, " km · 0:00")
            val song = Triple(ColorId.ORANGE, icon.second, "Artist · C")

            motorcycle.play("B")
            motorcycle.after(500.milliseconds)
            motorcycle.receive("See you")
            motorcycle.after(2_500.milliseconds)
            assertWritten()
            motorcycle.guide(null)
            assertWritten(message)
            motorcycle.after(3_499.milliseconds)
            assertWritten(message)
            motorcycle.after(1.milliseconds)
            // B ran out under the message.
            assertWritten(message, ride)
            motorcycle.after(3_500.milliseconds)
            motorcycle.play("C")
            motorcycle.after(999.milliseconds)
            assertWritten(message, ride)
            motorcycle.after(1.milliseconds)
            assertWritten(message, ride, song)
            motorcycle.after(4_999.milliseconds)
            assertWritten(message, ride, song)
            motorcycle.after(1.milliseconds)
            assertWritten(message, ride, song, ride)
        }
    }

    @Test
    fun onlyTheCallWorksInHuMode() = runTest {
        var answered = 0
        val commands = object : CallCommands {
            override fun answer(): Boolean {
                answered++
                return true
            }
            override fun reject(): Boolean = false
            override fun disconnect(): Boolean = false
        }
        val motorcycle = Motorcycle(this).granted()
        motorcycle.ride()
        motorcycle.play("A")
        motorcycle.after(5.seconds)
        motorcycle.guide("200 m")
        motorcycle.play("B")
        motorcycle.after(1.seconds)
        motorcycle.receive("See you")
        motorcycle.harness.callDriver.post("Marta", "+34600000000", commands = commands)
        runCurrent()
        val before = motorcycle.popUps.size

        motorcycle.btu.returnToHuMode()
        runCurrent()
        assertEquals("the engine has shut them out", emptySet<Any>(), motorcycle.harness.engine.stripStage.value.room)
        motorcycle.after(3.seconds)
        motorcycle.receive("Are you there?")
        motorcycle.play("C")
        motorcycle.after(3.seconds)
        motorcycle.btu.press(FunctionId.SELECT)
        runCurrent()
        assertEquals(1, answered)
        motorcycle.harness.callDriver.remove()
        motorcycle.after(20.seconds)

        val written = motorcycle.popUps.drop(before)
        assertTrue("the call is there", written.any { it.says("Marta") })
        assertTrue("$written", written.none { it.isIdle() || it.says("Gran Via") })
    }

    @Test
    fun anIndicatorsOnlyClusterGetsNothing() {
        fun masksWith(settings: AppSettings.() -> AppSettings): List<Int> {
            lateinit var masks: List<Int>
            runTest {
                val motorcycle = Motorcycle(this, BtuProfile(displayCapability = byteArrayOf(0x01)), settings = settings).granted()
                motorcycle.ride()
                motorcycle.play("A")
                motorcycle.after(5.seconds)
                motorcycle.play("B")
                motorcycle.receive("See you")
                motorcycle.after(20.seconds)
                assertEquals(0, motorcycle.popUps.size)
                masks = motorcycle.btu.indicatorMasks
            }
            return masks
        }
        val masks = masksWith { ignoringMessages() }
        assertTrue(masks.any { it and ActiveIndicator.MESSAGE.bit != 0 })
        assertEquals(masks, masksWith { allOn() })
    }

    @Test
    fun aRecoveredLinkAnnouncesNothingOld() = runTest {
        val motorcycle = Motorcycle(this, recovery = LinkRecoveryPolicy.ANDROID).granted()
        motorcycle.play("A")
        motorcycle.after(5.seconds)
        motorcycle.receive("See you")
        assertTrue(motorcycle.popUps.last().says("Ana: See you"))
        val first = motorcycle.btu

        motorcycle.harness.dropLink()
        motorcycle.after(4.seconds)
        motorcycle.harness.comeBack()
        runCurrent()
        assertTrue(motorcycle.harness.sessions.state.value is SabSessionState.Connected)
        assertFalse(motorcycle.btu === first)
        motorcycle.grant()
        assertEquals(null, motorcycle.harness.message.currentMessage.value)
        motorcycle.receive("See you")
        assertEquals("the source takes it for a new one", "See you", motorcycle.harness.message.currentMessage.value?.body)
        motorcycle.after(5.seconds)
        motorcycle.play("B")
        motorcycle.after(5.seconds)
        assertTrue("${motorcycle.popUps}", motorcycle.popUps.none { it.isIdle() })

        motorcycle.play("C")
        motorcycle.after(1.seconds)
        assertTrue(motorcycle.popUps.last().says("Artist · C"))
        motorcycle.receive("Hello?")
        assertTrue(motorcycle.popUps.last().says("Ana: Hello?"))
    }

    private companion object {
        val PAGE = CommandId.MYSTERY_BOX.value
    }
}
