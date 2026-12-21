package com.opensab.cluster

import com.opensab.cluster.call.CallDialPageProvider
import com.opensab.cluster.call.CallPageProvider
import com.opensab.cluster.mirror.MIRROR_REQUEST_ID
import com.opensab.cluster.mirror.MirrorPage
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.cluster.mirror.mirrorPageOf
import com.opensab.cluster.safety.CrashCountdownPageProvider
import com.opensab.domain.audio.NoCuePlayer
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

/** How often a page may repaint itself, and who is exempt. */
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

    private class UrgentCounterPage(name: String) : CounterPage(name), UrgentPage

    /** Records what was painted and when, each write taking [writeMs] to be acknowledged. */
    private class TimedProjector(
        private val scope: TestScope,
        private val writeMs: Long,
        private val recording: RecordingScreenProjector = RecordingScreenProjector()
    ) : ScreenProjector by recording {
        val paints = mutableListOf<Pair<Long, String?>>()

        override suspend fun updateBaseScreen(frame: ProjectionFrame): Result<Receipt> {
            paints += scope.testScheduler.currentTime to (frame as ProjectionFrame.LiveScreen).contentTextLine1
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
        val page = CounterPage("speed")
        val rig = started(page)

        changeQuickly(page)
        delay(1_000)

        assertEquals(listOf(0L to "speed 0", 300L to "speed 7", 600L to "speed 10"), rig.projector.paints)
    }

    @Test
    fun `a change after a quiet moment is painted at once`() = runTest {
        val page = CounterPage("speed")
        val rig = started(page)

        delay(1_000)
        page.value.value++
        runCurrent()

        assertEquals(1_000L to "speed 1", rig.projector.paints.last())
    }

    @Test
    fun `a change that lands while the held repaint is being written is not lost`() = runTest {
        val page = CounterPage("speed")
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
        val page = CounterPage("speed")
        val rig = started(page, measured = false)

        changeQuickly(page)

        assertEquals((0..10).map { "speed $it" }, rig.projector.paints.map { it.second })
    }

    @Test
    fun `an urgent page is painted on every change`() = runTest {
        val page = UrgentCounterPage("crash")
        val rig = started(page)

        changeQuickly(page)

        assertEquals((0..10).map { "crash $it" }, rig.projector.paints.map { it.second })
    }

    @Test
    fun `the crash countdown and both call pages are urgent`() {
        listOf(
            CrashCountdownPageProvider::class.java,
            CallPageProvider::class.java,
            CallDialPageProvider::class.java
        ).forEach { assertTrue(it.simpleName, UrgentPage::class.java.isAssignableFrom(it)) }
    }

    @Test
    fun `a page claiming the screen does not wait and drops the repaint being held`() = runTest {
        val page = CounterPage("speed")
        val rig = started(page)

        delay(100)
        page.value.value++
        runCurrent()
        rig.claims.value = UrgentCounterPage("call")
        runCurrent()
        delay(1_000)

        assertEquals(listOf(0L to "speed 0", 100L to "call 0"), rig.projector.paints)
    }

    @Test
    fun `a press opens the next page without waiting`() = runTest {
        val next = CounterPage("next")
        val rig = started(CounterPage("speed", onPress = NavigationAction.Next(next)))

        delay(100)
        rig.input.press(FunctionId.SELECT)
        runCurrent()

        assertEquals(100L to "next 0", rig.projector.paints.last())
    }

    @Test
    fun `stopping drops the repaint being held`() = runTest {
        val page = CounterPage("speed")
        val rig = started(page)

        delay(100)
        page.value.value++
        runCurrent()
        rig.engine.stop()
        delay(1_000)

        assertEquals(1, rig.projector.paints.size)
    }

    private companion object {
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
