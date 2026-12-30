package com.opensab.cluster.nav

import com.opensab.cluster.BaseStateManager
import com.opensab.cluster.InterruptSource
import com.opensab.cluster.LiveScreenPresets
import com.opensab.cluster.NavigationAction
import com.opensab.cluster.PageProvider
import com.opensab.cluster.StubPageProvider
import com.opensab.cluster.icons.toProjectionIconId
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.domain.audio.NoCuePlayer
import com.opensab.domain.nav.ManeuverType
import com.opensab.domain.nav.NavInstruction
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.input.DashboardMode
import com.opensab.sab.protocol.projection.IconId
import com.opensab.sab.protocol.projection.ProjectionFrame
import com.opensab.sab.protocol.projection.Receipt
import com.opensab.sab.protocol.projection.RequestIdGenerator
import com.opensab.sab.protocol.vehicle.DestinationId
import com.opensab.sab.protocol.vehicle.SwitchType
import com.opensab.sab.protocol.vehicle.VehicleInformation
import com.opensab.sab.session.input.FakeInputDispatcher
import com.opensab.sab.session.projection.ActiveIndicatorsPublisher
import com.opensab.sab.session.projection.ProjectionRejectedException
import com.opensab.sab.session.projection.ProjectionSupersededException
import com.opensab.sab.session.projection.ProjectionTimeoutException
import com.opensab.sab.session.projection.QueuedPopUp
import com.opensab.sab.session.projection.RecordingScreenProjector
import com.opensab.sab.session.projection.ScreenProjector
import com.opensab.sab.session.vehicle.ClusterDisplay
import com.opensab.sab.session.vehicle.KnownVehicle
import com.opensab.sab.session.vehicle.MeasuredCluster
import com.opensab.sab.session.vehicle.VehicleCapabilitiesHolder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.plus
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The next turn under every page that is not about it, read off what the engine writes. */
@OptIn(ExperimentalCoroutinesApi::class)
class NavigationStripTest {

    private val recorder = RecordingScreenProjector()
    private val input = FakeInputDispatcher()
    private val instruction = MutableStateFlow<NavInstruction?>(null)
    private val holder = VehicleCapabilitiesHolder()
    private val interrupts = object : InterruptSource {
        override val interrupting = MutableStateFlow<PageProvider?>(null)
    }

    /** Set to hold the base frames, as a cluster slow to answer does. */
    private var baseGate: CompletableDeferred<Unit>? = null

    /** Set to hold the strips once written. It ends each one with the cause it is given, or accepts it. */
    private var stripGate: CompletableDeferred<Throwable?>? = null

    /** What reached the cluster, in the order each write was let through. */
    private val order = mutableListOf<String>()

    private val projector = object : ScreenProjector by recorder {
        override suspend fun updateBaseScreen(frame: ProjectionFrame): Result<Receipt> {
            baseGate?.await()
            order += "page"
            return recorder.updateBaseScreen(frame)
        }

        override suspend fun showBottomStrip(frame: ProjectionFrame.PopUp): Result<Receipt> {
            order += "strip"
            val accepted = recorder.showBottomStrip(frame)
            return stripGate?.await()?.let { Result.failure(it) } ?: accepted
        }

        override suspend fun clearBottomStrip(): Result<Receipt> {
            order += "clear"
            return recorder.clearBottomStrip()
        }
    }

    private fun page(name: String, onInput: (FunctionId) -> NavigationAction = { NavigationAction.None }): StubPageProvider =
        StubPageProvider(name, LiveScreenPresets.music(1, name, "Song", "Artist", true), onInput)

    private fun hiding(name: String): PageProvider = object : PageProvider by page(name) {
        override val hidesNavigationStrip = true
    }

    private val music: StubPageProvider = page("music")
    private val navigation: PageProvider = object : PageProvider by page("navigation", { NavigationAction.Pop }) {
        override val hidesNavigationStrip = true
    }

    /** SELECT opens music, NEXT the navigation page. */
    private val root: StubPageProvider = page("root") {
        when (it) {
            FunctionId.SELECT -> NavigationAction.Next(music)
            FunctionId.NEXT -> NavigationAction.Next(navigation)
            else -> NavigationAction.None
        }
    }

    private val engine = BaseStateManager(
        screenProjector = projector,
        requestIdGenerator = RequestIdGenerator(),
        rootPageFactory = { root },
        capabilities = holder,
        activeIndicators = ActiveIndicatorsPublisher(projector),
        projectionMirror = ProjectionMirror(),
        interruptSource = interrupts,
        pageVoice = null,
        cuePlayer = NoCuePlayer,
        navInstruction = instruction
    )

    private fun turn(
        distance: String = "200 m",
        street: String = "Calle Mayor",
        maneuver: ManeuverType = ManeuverType.TURN_RIGHT,
        title: String = "Turn right",
        timestamp: Long = 1L
    ) = NavInstruction(title, street, distance, maneuver, timestamp = timestamp)

    private suspend fun TestScope.ride(scope: CoroutineScope = backgroundScope) {
        engine.start(input, scope)
        input.enterMode(DashboardMode.SAB_MODE)
        runCurrent()
    }

    private fun TestScope.guide(next: NavInstruction?) {
        instruction.value = next
        runCurrent()
    }

    private suspend fun TestScope.press(key: FunctionId) {
        input.press(key)
        runCurrent()
    }

    private val texts get() = recorder.strips.map { it?.text }

    @Test
    fun `the next turn goes under the root menu with its arrow, its distance and its street`() = runTest {
        ride()
        guide(turn())

        val strip = recorder.strips.single()!!
        assertEquals(IconId.DA_TURN_RIGHT, strip.iconId)
        assertEquals("200 m - Calle Mayor", strip.text)
        assertEquals(ColorId.GREEN_DARK, strip.bgColorId)
        assertEquals("no buttons: it takes no presses", IconId.IC_NONE, strip.leftActionIconId)
        assertTrue(strip.requestId > 0)
    }

    @Test
    fun `nothing is written while there is no guidance`() = runTest {
        ride()
        press(FunctionId.SELECT)
        press(FunctionId.MENU)
        input.enterMode(DashboardMode.HU_MODE)
        runCurrent()

        assertEquals(emptyList<ProjectionFrame.PopUp?>(), recorder.strips)
    }

    @Test
    fun `the turn stays while the rider moves to another page and is not written twice`() = runTest {
        ride()
        guide(turn())
        press(FunctionId.SELECT)

        assertEquals("music", engine.stack.peek()?.name)
        assertEquals(listOf("200 m - Calle Mayor"), texts)
    }

    @Test
    fun `the distance keeps moving under another page and leaves the page alone`() = runTest {
        ride()
        press(FunctionId.SELECT)
        guide(turn("200 m"))
        val pages = recorder.frames.size
        guide(turn("150 m"))
        guide(turn("90 m", maneuver = ManeuverType.TURN_LEFT))

        assertEquals(listOf("200 m - Calle Mayor", "150 m - Calle Mayor", "90 m - Calle Mayor"), texts)
        assertEquals(IconId.DA_TURN_LEFT, recorder.strips.last()?.iconId)
        assertEquals(pages, recorder.frames.size)
    }

    @Test
    fun `the same turn read again is not written again`() = runTest {
        ride()
        guide(turn(timestamp = 1))
        guide(turn(timestamp = 2))

        assertEquals(1, recorder.strips.size)
    }

    @Test
    fun `the end of the guidance clears it once`() = runTest {
        ride()
        guide(turn())
        guide(null)
        press(FunctionId.SELECT)

        assertEquals(listOf("200 m - Calle Mayor", null), texts)
    }

    @Test
    fun `the navigation page takes it down and leaving that page brings back the turn of that moment`() = runTest {
        ride()
        guide(turn("200 m"))
        press(FunctionId.NEXT)
        guide(turn("50 m"))
        assertEquals(listOf("200 m - Calle Mayor", null), texts)

        press(FunctionId.BACK)
        assertEquals(listOf("200 m - Calle Mayor", null, "50 m - Calle Mayor"), texts)
    }

    @Test
    fun `a call leaves it up`() = runTest {
        ride()
        guide(turn())
        interrupts.interrupting.value = page("call")
        runCurrent()

        assertEquals(listOf("200 m - Calle Mayor"), texts)
    }

    @Test
    fun `an alert that hides it goes out first and the turn comes back after it`() = runTest {
        ride()
        guide(turn())
        order.clear()
        val gate = CompletableDeferred<Unit>().also { baseGate = it }
        interrupts.interrupting.value = hiding("crash")
        runCurrent()
        assertEquals("nothing may go ahead of the alert", emptyList<String>(), order)

        baseGate = null
        gate.complete(Unit)
        runCurrent()
        assertEquals(listOf("page", "clear"), order)

        interrupts.interrupting.value = null
        runCurrent()
        assertEquals("200 m - Calle Mayor", texts.last())
    }

    @Test
    fun `an unknown maneuver goes without an arrow and a turn with no distance says its title`() = runTest {
        ride()
        guide(turn(maneuver = ManeuverType.UNKNOWN, street = ""))
        guide(turn(distance = ""))

        assertEquals(IconId.IC_NONE, recorder.strips.first()?.iconId)
        assertNull(recorder.strips.first()?.iconTintColorId)
        assertEquals(listOf("200 m", "Turn right - Calle Mayor"), texts)
    }

    /** It accepts the others and leaves a hole beside the text. */
    @Test
    fun `every arrow is one the band of the measured cluster paints`() {
        val painted = MeasuredCluster.SERIES_0536_FW_10_01.popUpIconIds
        val blank = ManeuverType.entries.filter { type -> type.toProjectionIconId()?.let { it.id !in painted } ?: false }

        assertEquals(emptyList<ManeuverType>(), blank)
    }

    /** The cluster accepts an icon alone and shows nothing. */
    @Test
    fun `a turn with nothing to read is not written`() = runTest {
        ride()
        guide(turn(distance = "", street = "", title = ""))

        assertEquals(emptyList<ProjectionFrame.PopUp?>(), recorder.strips)
    }

    @Test
    fun `a cluster with no popups gets none`() = runTest {
        holder.adopt(vehicle(ClusterDisplay.SEGMENT, capability = 0x07))
        ride()
        guide(turn())
        holder.adopt(vehicle(ClusterDisplay.COLOR, capability = 0x05))
        runCurrent()

        assertEquals(emptyList<ProjectionFrame.PopUp?>(), recorder.strips)
    }

    @Test
    fun `losing the screen clears it once and getting it back writes it again`() = runTest {
        ride()
        guide(turn())
        input.enterMode(DashboardMode.HU_MODE)
        runCurrent()
        guide(turn("100 m"))
        assertEquals(listOf("200 m - Calle Mayor", null), texts)

        input.enterMode(DashboardMode.SAB_MODE)
        runCurrent()
        assertEquals(listOf("200 m - Calle Mayor", null, "100 m - Calle Mayor"), texts)
    }

    @Test
    fun `losing the screen and having it back at once writes it again`() = runTest {
        ride()
        guide(turn())
        input.enterMode(DashboardMode.HU_MODE)
        input.enterMode(DashboardMode.SAB_MODE)
        runCurrent()

        assertEquals("200 m - Calle Mayor", texts.last())
        assertTrue(recorder.strips.size > 1)
    }

    @Test
    fun `a handover confirmed after assuming it writes it again`() = runTest {
        engine.start(input, backgroundScope)
        input.assumeSabMode()
        runCurrent()
        guide(turn())
        input.enterMode(DashboardMode.SAB_MODE)
        runCurrent()

        assertEquals(listOf("200 m - Calle Mayor", "200 m - Calle Mayor"), texts)
    }

    @Test
    fun `a reconnection writes the turn again`() = runTest {
        val first = backgroundScope + Job()
        ride(first)
        guide(turn())
        disconnect(first)
        ride()

        assertEquals("200 m - Calle Mayor", texts.last())
        assertEquals(2, texts.count { it != null })
    }

    @Test
    fun `a turn left up by a dropped link is cleared when guidance ended meanwhile`() = runTest {
        val first = backgroundScope + Job()
        ride(first)
        guide(turn())
        disconnect(first)
        assertEquals("nothing is written on a link that is gone", listOf("200 m - Calle Mayor"), texts)
        guide(null)
        ride()

        assertEquals(listOf("200 m - Calle Mayor", null), texts)
    }

    @Test
    fun `a turn left up on one motorcycle is not cleared on another that takes no popups`() = runTest {
        rideAndDrop(vehicle(ClusterDisplay.COLOR, capability = 0x07))

        holder.adopt(vehicle(ClusterDisplay.COLOR, capability = 0x05, macAddress = OTHER_MAC))
        ride()

        assertEquals(listOf("200 m - Calle Mayor"), texts)
    }

    @Test
    fun `a turn left up is cleared on its own motorcycle even after riding another`() = runTest {
        val first = vehicle(ClusterDisplay.COLOR, capability = 0x07)
        rideAndDrop(first)
        guide(null)

        val second = backgroundScope + Job()
        holder.adopt(vehicle(ClusterDisplay.COLOR, capability = 0x07, macAddress = OTHER_MAC))
        ride(second)
        assertEquals("the other one has nothing to clear", listOf("200 m - Calle Mayor"), texts)
        disconnect(second)

        holder.adopt(first)
        ride()
        assertEquals(listOf("200 m - Calle Mayor", null), texts)
    }

    @Test
    fun `a strip the farewell cleared is no longer pending on that motorcycle`() = runTest {
        val vehicle = vehicle(ClusterDisplay.COLOR, capability = 0x07)
        rideAndDrop(vehicle)
        guide(null)
        assertTrue(engine.bottomBandMayBeUpOn(MAC))
        assertFalse(engine.bottomBandMayBeUpOn(OTHER_MAC))

        engine.onBottomBandCleared(MAC)
        assertFalse(engine.bottomBandMayBeUpOn(MAC))
        holder.adopt(vehicle)
        ride()

        assertEquals(listOf("200 m - Calle Mayor"), texts)
    }

    private suspend fun TestScope.rideAndDrop(vehicle: KnownVehicle) {
        val session = backgroundScope + Job()
        holder.adopt(vehicle)
        ride(session)
        guide(turn())
        disconnect(session)
    }

    private suspend fun TestScope.disconnect(session: CoroutineScope) {
        engine.stop()
        session.cancel()
        holder.reset()
        input.enterMode(DashboardMode.HU_MODE)
        runCurrent()
    }

    @Test
    fun `a clearing the cluster did not answer is tried again on the next change`() = runTest {
        ride()
        guide(turn())
        recorder.failStripWith = ProjectionTimeoutException("no Receipt")
        guide(null)
        recorder.failStripWith = null
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals("whoever writes it has asked already", listOf("200 m - Calle Mayor", null), texts)

        press(FunctionId.NEXT)
        press(FunctionId.BACK)
        assertEquals(listOf("200 m - Calle Mayor", null, null), texts)
    }

    @Test
    fun `a turn the cluster refuses is not tried for ever`() {
        for (cause in listOf(ProjectionTimeoutException("no Receipt"), ProjectionRejectedException(0x0C))) runTest {
            ride()
            recorder.strips.clear()
            recorder.failStripWith = cause
            guide(turn())
            advanceTimeBy(600_000)
            runCurrent()

            assertEquals("$cause", 1, recorder.strips.size)
            recorder.failStripWith = null
            engine.stop()
            instruction.value = null
        }
    }

    /** The link is at fault there, and not the strip. */
    @Test
    fun `a write that failed is tried three times, one second apart`() = runTest {
        ride()
        recorder.failStripWith = IllegalStateException("GATT refused the write")
        guide(turn())
        assertEquals(1, recorder.strips.size)
        advanceTimeBy(1_001)
        assertEquals(2, recorder.strips.size)
        advanceTimeBy(1_000)
        assertEquals(3, recorder.strips.size)
        advanceTimeBy(600_000)
        runCurrent()

        assertEquals(3, recorder.strips.size)
    }

    @Test
    fun `a new turn supersedes the one being written`() = runTest {
        ride()
        stripGate = CompletableDeferred()
        guide(turn("200 m"))
        guide(turn("100 m"))

        assertEquals(1, recorder.supersededPopUps)
    }

    @Test
    fun `with nothing being written it supersedes nothing`() = runTest {
        instruction.value = turn("300 m")
        ride()
        guide(turn("200 m"))
        guide(turn("100 m"))

        assertEquals(3, recorder.strips.size)
        assertEquals(0, recorder.supersededPopUps)
    }

    /** The strip was still waiting for the page when the turn changed, so what goes out is the new one. */
    @Test
    fun `the turn that is already the new one is not superseded`() = runTest {
        ride()
        val page = CompletableDeferred<Unit>().also { baseGate = it }
        engine.invalidate()
        guide(turn("200 m"))
        stripGate = CompletableDeferred()
        instruction.value = turn("100 m")
        page.complete(Unit)
        runCurrent()

        assertEquals(listOf("100 m - Calle Mayor"), texts)
        assertEquals(0, recorder.supersededPopUps)
    }

    @Test
    fun `the same text again supersedes nothing`() = runTest {
        ride()
        stripGate = CompletableDeferred()
        guide(turn(timestamp = 1L))
        guide(turn(timestamp = 2L))

        assertEquals(0, recorder.supersededPopUps)
    }

    @Test
    fun `turns that change during a resend leave only the last one`() = runTest {
        ride()
        val first = CompletableDeferred<Throwable?>().also { stripGate = it }
        guide(turn("300 m"))
        guide(turn("200 m"))
        guide(turn("100 m"))
        stripGate = null
        first.complete(ProjectionSupersededException("out of date"))
        runCurrent()
        assertEquals(listOf("300 m - Calle Mayor", "100 m - Calle Mayor"), texts)

        guide(turn("100 m", timestamp = 2L))
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(2, recorder.strips.size)
    }

    /** The strip and the popup are the same command, so superseding one would take the other along. */
    @Test
    fun `a popup waiting behind the strip is still written`() = runTest {
        ride()
        val strip = CompletableDeferred<Throwable?>().also { stripGate = it }
        guide(turn("200 m"))
        engine.popupManager.post(QueuedPopUp(id = "p", message = "Hi", icon = IconId.DA_TURN_LEFT))
        guide(turn("100 m"))
        strip.complete(null)
        runCurrent()

        assertEquals(0, recorder.supersededPopUps)
        assertEquals(listOf("Hi"), recorder.popUps.map { it.message })
    }

    /** The write goes out before its Receipt, so the cluster may be showing the turn it never confirmed. */
    @Test
    fun `a turn is written again when the one after it was never confirmed`() = runTest {
        ride()
        guide(turn("200 m"))
        recorder.failStripWith = ProjectionTimeoutException("no Receipt")
        guide(turn("100 m"))
        advanceTimeBy(5_000)
        recorder.failStripWith = null
        guide(turn("200 m"))

        assertEquals(listOf("200 m - Calle Mayor", "100 m - Calle Mayor", "200 m - Calle Mayor"), texts)
    }

    /** Both use the one slot the cluster has. */
    @Test
    fun `a popup takes the place and the turn comes back after it`() = runTest {
        ride()
        guide(turn("200 m"))
        engine.popupManager.post(QueuedPopUp(id = "p", message = "Hi", icon = IconId.DA_TURN_LEFT))
        engine.invalidate()
        guide(turn("100 m"))
        assertEquals("nothing may be written over the popup, nor clear it", listOf("200 m - Calle Mayor"), texts)

        engine.popupManager.dismissActive()
        runCurrent()
        assertEquals(listOf("200 m - Calle Mayor", "100 m - Calle Mayor"), texts)
    }

    @Test
    fun `the press belongs to the page and not to the strip`() = runTest {
        ride()
        guide(turn())
        press(FunctionId.SELECT)

        assertEquals("music", engine.stack.peek()?.name)
        assertEquals("a strip is not a popup to be dismissed", 0, recorder.dismissCount)
    }

    /** The lab takes the wire for itself as soon as this returns. */
    @Test
    fun `suspending the engine has cleared it by the time it returns`() = runTest {
        ride()
        guide(turn())
        engine.setSuspended(true)
        assertEquals(listOf("200 m - Calle Mayor", null), texts)
        guide(turn("100 m"))
        assertEquals(2, recorder.strips.size)

        engine.setSuspended(false)
        runCurrent()
        assertEquals("100 m - Calle Mayor", texts.last())
    }

    private fun vehicle(display: ClusterDisplay, capability: Int, macAddress: String = MAC) = KnownVehicle(
        macAddress = macAddress,
        displayName = "test",
        vehicleInfo = VehicleInformation(
            vehicleType = 0x01,
            displayCapability = byteArrayOf(capability.toByte()),
            switchType = SwitchType.TYPE_B,
            categoryId = 0x01,
            seriesCode = "0583",
            destinationId = DestinationId.EU
        ),
        firmwareVersion = null,
        clusterDisplay = display
    )

    private companion object {
        const val MAC = "02:00:00:12:34:56"
        const val OTHER_MAC = "02:00:00:65:43:21"
    }
}
