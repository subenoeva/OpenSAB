package com.opensab.cluster

import com.opensab.cluster.call.CallPageProvider
import com.opensab.cluster.message.MessagePageProvider
import com.opensab.cluster.message.MessagePromptPageProvider
import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.cluster.rootmenu.RootMenuItem
import com.opensab.cluster.rootmenu.RootMenuPageProvider
import com.opensab.cluster.text.englishClusterText
import com.opensab.domain.audio.NoCuePlayer
import com.opensab.domain.call.CallInfo
import com.opensab.domain.call.CallStatus
import com.opensab.domain.call.RecordingTelecomAdapter
import com.opensab.domain.message.MessageInfo
import com.opensab.domain.message.MockMessageSource
import com.opensab.domain.settings.RootMenuEntry
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.input.DashboardMode
import com.opensab.sab.protocol.projection.IconId
import com.opensab.sab.protocol.projection.RequestIdGenerator
import com.opensab.sab.session.input.FakeInputDispatcher
import com.opensab.sab.session.projection.ActiveIndicatorsPublisher
import com.opensab.sab.session.projection.QueuedPopUp
import com.opensab.sab.session.projection.RecordingScreenProjector
import com.opensab.sab.session.vehicle.VehicleCapabilitiesHolder
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * A touch on the phone acts on the object that was drawn under the finger, or on nothing. The touch is
 * queued, the object changes, and only then does the engine get to run. Real pages, real engine.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TouchActsOnWhatWasDrawnTest {

    private val entries = MutableStateFlow(RootMenuEntry.entries.toList())
    private val opened = mutableListOf<RootMenuItem>()
    private val claims = MutableStateFlow<PageProvider?>(null)
    private val input = FakeInputDispatcher()
    private val mirror = ProjectionMirror()
    private val projector = RecordingScreenProjector()

    private val root = RootMenuPageProvider(
        entries = entries,
        pageFactory = { item ->
            opened += item
            StubPageProvider(name = "opened", frame = LiveScreenPresets.idle(0))
        },
        copy = englishClusterText,
        musicState = null,
        navInstruction = null,
        activeCall = null,
        currentWeather = null,
        currentMessage = null,
        musicLoadingPageFactory = null,
        messageMenuPageFactory = null
    )

    private val engine = BaseStateManager(
        screenProjector = projector,
        requestIdGenerator = RequestIdGenerator(),
        capabilities = VehicleCapabilitiesHolder(),
        activeIndicators = ActiveIndicatorsPublisher(projector),
        projectionMirror = mirror,
        cuePlayer = NoCuePlayer,
        rootPageFactory = { root },
        interruptSource = object : InterruptSource {
            override val interrupting: Flow<PageProvider?> = claims
        },
        pageVoice = null
    )

    private val shown get() = mirror.state.value as MirrorState.Projecting

    private suspend fun TestScope.start(claim: PageProvider? = null) {
        claims.value = claim
        engine.start(input, backgroundScope)
        input.enterMode(DashboardMode.SAB_MODE)
        runCurrent()
    }

    private suspend fun touch(key: FunctionId) = input.injectMirrorPress(key, shown.renderToken)

    private suspend fun TestScope.focusOnMusic() {
        input.injectMirrorSelection(RootMenuItem.MUSIC.ordinal, shown.renderToken)
        runCurrent()
        assertEquals(RootMenuItem.MUSIC, root.selectedItem)
    }

    // --- Entries ----------------------------------------------------------------------------

    @Test
    fun `an entry that moved is not the one selected in its old place`() = runTest {
        start()
        input.injectMirrorSelection(RootMenuItem.MUSIC.ordinal, shown.renderToken)
        entries.value = entries.value.toMutableList().apply { java.util.Collections.swap(this, 2, 4) }
        runCurrent()

        assertEquals(RootMenuItem.WEATHER, root.selectedItem)
    }

    @Test
    fun `an entry still in its place is selected although others changed`() = runTest {
        start()
        input.injectMirrorSelection(1, shown.renderToken)
        entries.value = entries.value.dropLast(1)
        runCurrent()

        assertEquals(RootMenuItem.NAVIGATION, root.selectedItem)
    }

    @Test
    fun `Open does not open the entry that took the place of the one drawn`() = runTest {
        start()
        focusOnMusic()
        touch(FunctionId.SELECT)
        entries.value = entries.value - RootMenuEntry.MUSIC
        runCurrent()
        assertEquals(emptyList<RootMenuItem>(), opened)

        touch(FunctionId.SELECT)
        runCurrent()
        assertEquals("the new entry opens once it is drawn", listOf(RootMenuItem.VOLUME), opened)
    }

    // --- Losing the screen or the session ---------------------------------------------------

    @Test
    fun `losing the screen voids the touches still queued, back or not`() {
        for (back in listOf(false, true)) for (selects in listOf(false, true)) runTest {
            val rig = TouchActsOnWhatWasDrawnTest()
            with(rig) {
                start()
                if (selects) input.injectMirrorSelection(4, shown.renderToken) else touch(FunctionId.SELECT)
                input.enterMode(DashboardMode.HU_MODE)
                if (back) input.enterMode(DashboardMode.SAB_MODE)
                runCurrent()
                input.enterMode(DashboardMode.SAB_MODE)
                runCurrent()

                assertEquals("back $back, selects $selects", 0, root.selectionIndex)
                assertEquals("back $back, selects $selects", emptyList<RootMenuItem>(), opened)
            }
        }
    }

    @Test
    fun `a new session does not hear the touches of the one before`() = runTest {
        start()
        val seen = shown.renderToken
        touch(FunctionId.SELECT)
        engine.stop()
        engine.start(input, backgroundScope)
        runCurrent()
        input.injectMirrorPress(FunctionId.SELECT, seen)
        input.injectMirrorSelection(4, seen)
        runCurrent()

        assertEquals(0, root.selectionIndex)
        assertEquals(emptyList<RootMenuItem>(), opened)
    }

    // --- Notices ----------------------------------------------------------------------------

    private val notice = QueuedPopUp(id = "p", message = "Hi", icon = IconId.MESSAGE, duration = 5.seconds)

    @Test
    fun `a notice does not take the touch made on the page before it came up`() = runTest {
        start()
        val page = shown.renderToken
        engine.popupManager.post(notice)
        input.injectMirrorPress(FunctionId.BACK, page)
        runCurrent()
        assertEquals("p", shown.popUp?.id)

        touch(FunctionId.BACK)
        runCurrent()
        assertEquals("its own Dismiss works", null, shown.popUp)
    }

    @Test
    fun `the page does not take the touch made on a notice that is gone`() = runTest {
        start()
        engine.popupManager.post(notice)
        val overNotice = shown.renderToken
        advanceTimeBy(notice.duration)
        runCurrent()
        assertEquals(null, shown.popUp)

        input.injectMirrorPress(FunctionId.SELECT, overNotice)
        runCurrent()

        assertEquals(emptyList<RootMenuItem>(), opened)
    }

    @Test
    fun `a notice posted before the screen came is not closed by a touch on the page`() = runTest {
        engine.start(input, backgroundScope)
        runCurrent()
        engine.popupManager.post(notice)
        input.enterMode(DashboardMode.SAB_MODE)
        runCurrent()

        touch(FunctionId.SELECT)
        runCurrent()

        assertEquals("p", engine.popupManager.activePopUp?.id)
    }

    // --- Messages ---------------------------------------------------------------------------

    private fun message(body: String) = MessageInfo("Alice", body, timestamp = 1L, notificationKey = "thread")

    /** The same thread, so nothing but the message itself tells the two apart. */
    @Test
    fun `no button of a message acts on the one that replaced it`() {
        for (reading in listOf(false, true)) for (key in listOf(FunctionId.BACK, FunctionId.SELECT, FunctionId.MENU)) runTest {
            val source = MockMessageSource().apply { setCanReply(true) }
            source.setMessage(message("Hello"))
            var pagesOpened = 0
            val next = {
                pagesOpened++
                StubPageProvider("next", LiveScreenPresets.idle(0))
            }
            val page = if (reading) {
                MessagePageProvider(source.currentMessage, englishClusterText, source, source.canReply, null, next)
            } else {
                MessagePromptPageProvider(source.currentMessage, englishClusterText, source, null, next)
            }
            with(TouchActsOnWhatWasDrawnTest()) {
                start(claim = page)
                touch(key)
                source.setMessage(message("And another thing"))
                runCurrent()

                val case = "${page.name}, $key"
                assertEquals(case, 0, source.yieldCalls)
                assertEquals(case, 0, pagesOpened)
                assertEquals(case, page.name, shown.page.pageName)

                touch(key)
                runCurrent()
                assertEquals("$case, on the new one", 1, source.yieldCalls + pagesOpened)
            }
        }
    }

    // --- Calls ------------------------------------------------------------------------------

    @Test
    fun `Reject does not hang up the call answered meanwhile`() = runTest {
        val telecom = RecordingTelecomAdapter()
        telecom.setIncomingCall(CallInfo("Ana", "01", CallStatus.RINGING))
        start(claim = CallPageProvider(telecom.currentCall, englishClusterText, telecom, null))
        touch(FunctionId.BACK)
        telecom.acceptCall()
        telecom.resetCounts()
        runCurrent()

        assertEquals(0, telecom.totalCalls)
    }

    @Test
    fun `neither Reject nor Answer reaches the call that came after the one drawn`() {
        for (key in listOf(FunctionId.BACK, FunctionId.SELECT)) runTest {
            val telecom = RecordingTelecomAdapter()
            telecom.setIncomingCall(CallInfo("Ana", "01", CallStatus.RINGING, timestamp = 1L))
            with(TouchActsOnWhatWasDrawnTest()) {
                start(claim = CallPageProvider(telecom.currentCall, englishClusterText, telecom, null))
                touch(key)
                telecom.setIncomingCall(CallInfo("Ana", "01", CallStatus.RINGING, timestamp = 2L))
                telecom.resetCounts()
                runCurrent()

                assertEquals("$key", 0, telecom.totalCalls)
            }
        }
    }

    // --- Nothing drawn ----------------------------------------------------------------------

    @Test
    fun `a touch that names no drawing does nothing`() = runTest {
        start()
        input.injectMirrorPress(FunctionId.NEXT)
        runCurrent()

        assertEquals(0, root.selectionIndex)
    }

    // --- What the phone is told -------------------------------------------------------------

    @Test
    fun `the mirror tells a page mounted again from the same one drawn again`() = runTest {
        start()
        val first = shown
        engine.invalidate()
        assertSame(first.mount, shown.mount)

        input.enterMode(DashboardMode.HU_MODE)
        runCurrent()
        input.enterMode(DashboardMode.SAB_MODE)
        runCurrent()
        assertNotSame(first.mount, shown.mount)
    }

    @Test
    fun `a notice coming up or going away is another drawing of the same page`() = runTest {
        start()
        val page = shown
        engine.popupManager.post(notice)
        val overNotice = shown
        assertNotEquals(page.renderToken, overNotice.renderToken)
        assertSame(page.mount, overNotice.mount)
        assertEquals("the delivery of the page still arrives", page.delivery, overNotice.delivery)
    }
}
