package com.opensab.cluster

import com.opensab.cluster.message.MessageComposePageProvider
import com.opensab.cluster.message.MessageReplyPageProvider
import com.opensab.cluster.mirror.MIRROR_REQUEST_ID
import com.opensab.cluster.mirror.MirrorPage
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.cluster.mirror.mirrorPageOf
import com.opensab.cluster.text.englishClusterText
import com.opensab.domain.audio.NoCuePlayer
import com.opensab.domain.contacts.CallTarget
import com.opensab.domain.contacts.PhoneKind
import com.opensab.domain.message.MessageInfo
import com.opensab.domain.message.MockMessageSource
import com.opensab.domain.message.MockSmsSender
import com.opensab.domain.speech.MockSpeechRecognizer
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.input.DashboardMode
import com.opensab.sab.protocol.projection.ProjectionFrame
import com.opensab.sab.protocol.projection.Receipt
import com.opensab.sab.protocol.projection.RequestIdGenerator
import com.opensab.sab.protocol.vehicle.DestinationId
import com.opensab.sab.protocol.vehicle.FirmwareVersion
import com.opensab.sab.protocol.vehicle.SwitchType
import com.opensab.sab.protocol.vehicle.VehicleInformation
import com.opensab.sab.session.input.FakeInputDispatcher
import com.opensab.sab.session.projection.ActiveIndicatorsPublisher
import com.opensab.sab.session.projection.RecordingScreenProjector
import com.opensab.sab.session.projection.ScreenProjector
import com.opensab.sab.session.vehicle.KnownVehicle
import com.opensab.sab.session.vehicle.VehicleCapabilitiesHolder
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.jar.JarFile
import kotlin.time.Duration.Companion.seconds

/** How often a page may repaint itself, and which pages are never held back. */
@OptIn(ExperimentalCoroutinesApi::class)
class BaseStateManagerRefreshRateTest {

    private open class CounterPage(
        override val name: String,
        val value: MutableStateFlow<Int> = MutableStateFlow(0),
        private val onPress: NavigationAction = NavigationAction.None
    ) : PageProvider {
        override val onResumeBehavior = ResumeBehavior.RETAIN
        override val invalidations: Flow<Unit> = redrawOn(value)
        override fun render(requestId: Int): ProjectionFrame = LiveScreenPresets.idle(requestId).copy(
            contentTextLine1 = "$name ${value.value}",
            contentTextColorIdLine1 = ColorId.PURE_WHITE
        )
        override fun onInput(functionId: FunctionId): NavigationAction = onPress
        override fun mirror(): MirrorPage = mirrorPageOf(name, render(MIRROR_REQUEST_ID), actions = emptyList())
    }

    private class ReadoutCounterPage(name: String, onPress: NavigationAction = NavigationAction.None) :
        CounterPage(name, onPress = onPress), ReadoutPage

    /** Records what was painted and when, each write taking [writeMs] to be acknowledged. */
    private class TimedProjector(
        private val scope: TestScope,
        private val writeMs: Long,
        private val recording: RecordingScreenProjector = RecordingScreenProjector()
    ) : ScreenProjector by recording {
        val paints = mutableListOf<Pair<Long, String?>>()

        override suspend fun updateBaseScreen(frame: ProjectionFrame): Result<Receipt> {
            paints += scope.testScheduler.currentTime to when (frame) {
                is ProjectionFrame.LiveScreen -> frame.contentTextLine1
                is ProjectionFrame.MenuScreen -> frame.contentTextLine1
                else -> error("Not a base screen: $frame")
            }
            if (writeMs > 0) delay(writeMs)
            return recording.updateBaseScreen(frame)
        }
    }

    private class Rig(scope: TestScope, root: PageProvider, measured: Boolean, writeMs: Long) {
        val projector = TimedProjector(scope, writeMs)
        val input = FakeInputDispatcher()
        val claims = MutableStateFlow<PageProvider?>(null)
        private val capabilities = VehicleCapabilitiesHolder().apply { if (measured) adopt(measuredVehicle) }
        val engine = BaseStateManager(
            screenProjector = projector,
            requestIdGenerator = RequestIdGenerator(),
            rootPageFactory = { root },
            capabilities = capabilities,
            activeIndicators = ActiveIndicatorsPublisher(projector),
            projectionMirror = ProjectionMirror(),
            interruptSource = object : InterruptSource {
                override val interrupting: Flow<PageProvider?> = claims
            },
            pageVoice = null,
            cuePlayer = NoCuePlayer
        )
    }

    private suspend fun TestScope.started(root: PageProvider, measured: Boolean = true, writeMs: Long = 0): Rig {
        val rig = Rig(this, root, measured, writeMs)
        rig.engine.start(rig.input, backgroundScope)
        runCurrent()
        rig.input.enterMode(DashboardMode.SAB_MODE)
        runCurrent()
        return rig
    }

    /** Ten changes, one every 50 ms. */
    private suspend fun TestScope.changeQuickly(page: CounterPage) {
        repeat(10) {
            page.value.value++
            runCurrent()
            delay(50)
        }
    }

    @Test
    fun `a fast page is painted at most every 300 ms and ends on its last value`() = runTest {
        val page = ReadoutCounterPage("speed")
        val rig = started(page)

        changeQuickly(page)
        delay(1_000)

        assertEquals(listOf(0L to "speed 0", 300L to "speed 7", 600L to "speed 10"), rig.projector.paints)
    }

    @Test
    fun `a change after a quiet moment is painted at once`() = runTest {
        val page = ReadoutCounterPage("speed")
        val rig = started(page)

        delay(1_000)
        page.value.value++
        runCurrent()

        assertEquals(1_000L to "speed 1", rig.projector.paints.last())
    }

    @Test
    fun `a change that lands while the held repaint is being written is not lost`() = runTest {
        val page = ReadoutCounterPage("speed")
        val rig = started(page, writeMs = 80)

        delay(100)
        page.value.value = 1
        delay(220) // 320 ms: the repaint held until 300 ms is on the wire
        page.value.value = 2
        delay(1_000)

        assertEquals(listOf(0L to "speed 0", 300L to "speed 1", 600L to "speed 2"), rig.projector.paints)
    }

    @Test
    fun `a cluster nobody measured is painted on every change, as before`() = runTest {
        val page = ReadoutCounterPage("speed")
        val rig = started(page, measured = false)

        changeQuickly(page)

        assertEquals((0..10).map { "speed $it" }, rig.projector.paints.map { it.second })
    }

    @Test
    fun `any other page is painted on every change`() = runTest {
        val page = CounterPage("crash")
        val rig = started(page)

        changeQuickly(page)

        assertEquals((0..10).map { "crash $it" }, rig.projector.paints.map { it.second })
    }

    /**
     * A new page is not held back until somebody decides it can be. Before adding one here, check
     * that no key of it acts on something the held repaint would have shown.
     */
    @Test
    fun `only the pages that show a reading can be held back`() {
        val module = File(BaseStateManager::class.java.protectionDomain.codeSource.location.toURI())
        val files = if (module.isDirectory) {
            module.walk().map { it.relativeTo(module).invariantSeparatorsPath }.toList()
        } else {
            JarFile(module).use { jar -> jar.entries().asSequence().map { it.name }.toList() }
        }
        val pages = files.filter { it.endsWith("PageProvider.class") }
            .map { Class.forName(it.removeSuffix(".class").replace('/', '.')) }

        assertTrue("Found only ${pages.size} pages", pages.size > 15)
        assertEquals(
            setOf("MusicPageProvider", "NavigationPageProvider", "VolumePageProvider"),
            pages.filter { ReadoutPage::class.java.isAssignableFrom(it) }.map { it.simpleName }.toSet()
        )
    }

    @Test
    fun `the quick reply sent is the one on the cluster, however fast the presses`() = runTest {
        val source = MockMessageSource().apply {
            setMessage(MessageInfo("Alice", "Hello", notificationKey = "A"))
        }
        val rig = started(
            MessageReplyPageProvider(
                recognizer = MockSpeechRecognizer().apply { listensUntilReleased = true },
                messageSource = source,
                sentLinger = MutableStateFlow(2.seconds),
                copy = englishClusterText,
                quickReplies = MutableStateFlow(quickReplies),
                volumeSource = null
            )
        )

        val shown = rig.moveToTheSecondReplyAndConfirm(this)

        assertEquals("Can't talk now", shown)
        assertEquals(listOf(shown), source.replied)
    }

    @Test
    fun `the quick message sent is the one on the cluster, however fast the presses`() = runTest {
        val sender = MockSmsSender()
        val rig = started(composePage(sender, MockSpeechRecognizer().apply { listensUntilReleased = true }))

        val shown = rig.moveToTheSecondReplyAndConfirm(this)

        assertEquals("Can't talk now", shown)
        assertEquals(listOf(shown), sender.sentMessages.map { it.second })
    }

    @Test
    fun `a dictation is on the cluster as soon as a press would send it`() = runTest {
        val recognizer = MockSpeechRecognizer().apply { listensUntilReleased = true }
        val rig = started(composePage(MockSmsSender(), recognizer))

        delay(100)
        recognizer.release("Running late")
        runCurrent()

        assertEquals(100L to "Running late", rig.projector.paints.last())
    }

    /** What the cluster shows at the instant of the confirming press, 100 ms after the previous one. */
    private suspend fun Rig.moveToTheSecondReplyAndConfirm(scope: TestScope): String? {
        delay(1_000)
        input.press(FunctionId.SELECT) // opens the list on its first reply
        delay(100)
        input.press(FunctionId.NEXT)
        delay(100)
        scope.runCurrent()
        val shown = projector.paints.last().second
        input.press(FunctionId.SELECT)
        scope.runCurrent()
        return shown
    }

    private fun composePage(sender: MockSmsSender, recognizer: MockSpeechRecognizer) = MessageComposePageProvider(
        target = CallTarget("Alice", "600000000", PhoneKind.MOBILE),
        recognizer = recognizer,
        smsSender = sender,
        sentLinger = MutableStateFlow(2.seconds),
        copy = englishClusterText,
        quickReplies = MutableStateFlow(quickReplies),
        volumeSource = null
    )

    @Test
    fun `what a press changes on a reading is painted at once, even if it takes a moment`() = runTest {
        val page = ReadoutCounterPage("volume")
        val rig = started(page)

        delay(1_000)
        page.value.value = 1
        runCurrent()
        rig.input.press(FunctionId.NEXT)
        for (step in 2..4) {
            delay(50)
            page.value.value = step
            runCurrent()
        }

        assertEquals(
            listOf(1_000L to "volume 1", 1_050L to "volume 2", 1_100L to "volume 3", 1_150L to "volume 4"),
            rig.projector.paints.drop(1)
        )
    }

    @Test
    fun `a press releases the repaint being held`() = runTest {
        val page = ReadoutCounterPage("speed")
        val rig = started(page)

        delay(100)
        page.value.value = 1
        delay(50)
        rig.input.press(FunctionId.NEXT)
        runCurrent()

        assertEquals(listOf(0L to "speed 0", 150L to "speed 1"), rig.projector.paints)
    }

    @Test
    fun `the limit comes back once the press has settled`() = runTest {
        val page = ReadoutCounterPage("speed")
        val rig = started(page)

        rig.input.press(FunctionId.NEXT)
        delay(2_000)
        page.value.value = 1
        delay(100)
        page.value.value = 2
        delay(1_000)

        assertEquals(listOf(2_000L to "speed 1", 2_300L to "speed 2"), rig.projector.paints.drop(1))
    }

    @Test
    fun `a page claiming the screen does not wait and drops the repaint being held`() = runTest {
        val page = ReadoutCounterPage("speed")
        val rig = started(page)

        delay(100)
        page.value.value++
        runCurrent()
        rig.claims.value = CounterPage("call")
        runCurrent()
        delay(1_000)

        assertEquals(listOf(0L to "speed 0", 100L to "call 0"), rig.projector.paints)
    }

    @Test
    fun `a press opens the next page without waiting`() = runTest {
        val next = CounterPage("next")
        val rig = started(ReadoutCounterPage("speed", onPress = NavigationAction.Next(next)))

        delay(100)
        rig.input.press(FunctionId.SELECT)
        runCurrent()

        assertEquals(100L to "next 0", rig.projector.paints.last())
    }

    @Test
    fun `stopping drops the repaint being held`() = runTest {
        val page = ReadoutCounterPage("speed")
        val rig = started(page)

        delay(100)
        page.value.value++
        runCurrent()
        rig.engine.stop()
        delay(1_000)

        assertEquals(1, rig.projector.paints.size)
    }

    private companion object {
        val quickReplies = listOf("On my way", "Can't talk now")

        val measuredVehicle = KnownVehicle(
            macAddress = "02:00:00:12:34:56",
            displayName = "test",
            vehicleInfo = VehicleInformation(
                0x01, byteArrayOf(0x07), SwitchType.TYPE_B, 0x01, "0536", DestinationId.EU
            ),
            firmwareVersion = FirmwareVersion("10", "01")
        )
    }
}
