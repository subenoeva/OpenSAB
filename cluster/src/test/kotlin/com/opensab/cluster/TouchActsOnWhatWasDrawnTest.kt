package com.opensab.cluster

import com.opensab.cluster.call.CallPageProvider
import com.opensab.cluster.message.MessagePageProvider
import com.opensab.cluster.message.MessagePromptPageProvider
import com.opensab.cluster.mirror.MirrorAction
import com.opensab.cluster.mirror.MirrorActionToken
import com.opensab.cluster.mirror.MirrorContent
import com.opensab.cluster.mirror.MirrorPage
import com.opensab.cluster.mirror.MirrorSlot
import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.cluster.mirror.mirrorPageOf
import com.opensab.cluster.music.MusicPageProvider
import com.opensab.cluster.music.musicAutoReturnOff
import com.opensab.cluster.music.volumeControlOn
import com.opensab.cluster.nav.NavigationPageProvider
import com.opensab.cluster.rootmenu.RootMenuItem
import com.opensab.cluster.rootmenu.RootMenuPageProvider
import com.opensab.cluster.text.englishClusterText
import com.opensab.cluster.text.englishRouteWriter
import com.opensab.domain.audio.NoCuePlayer
import com.opensab.domain.call.CallInfo
import com.opensab.domain.call.CallStatus
import com.opensab.domain.call.RecordingTelecomAdapter
import com.opensab.domain.message.MessageInfo
import com.opensab.domain.message.MockMessageSource
import com.opensab.domain.music.MusicState
import com.opensab.domain.music.PlaybackStatus
import com.opensab.domain.music.RecordingMusicManager
import com.opensab.domain.music.RecordingVolumeSource
import com.opensab.domain.music.TrackMetadata
import com.opensab.domain.nav.ManeuverType
import com.opensab.domain.nav.NavInstruction
import com.opensab.domain.nav.RecordingNavigationManager
import com.opensab.domain.settings.RootMenuEntry
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.input.DashboardMode
import com.opensab.sab.protocol.projection.RequestIdGenerator
import com.opensab.sab.session.input.FakeInputDispatcher
import com.opensab.sab.session.projection.ActiveIndicatorsPublisher
import com.opensab.sab.session.projection.PopUpContent
import com.opensab.sab.session.projection.PopUpFunction
import com.opensab.sab.session.projection.RecordingScreenProjector
import com.opensab.sab.session.vehicle.VehicleCapabilitiesHolder
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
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
    private var menusOpened = 0
    private val music = RecordingMusicManager()
    private val guidance = RecordingNavigationManager()
    private val call = MutableStateFlow<CallInfo?>(null)
    private val messages = MockMessageSource()
    private val claims = MutableStateFlow<PageProvider?>(null)
    private val input = FakeInputDispatcher()
    private val mirror = ProjectionMirror()
    private val projector = RecordingScreenProjector()

    private val root = RootMenuPageProvider(
        navigationStop = null,
        entries = entries,
        pageFactory = { item ->
            opened += item
            StubPageProvider(name = "opened", frame = LiveScreenPresets.idle(0))
        },
        copy = englishClusterText,
        musicState = music.currentState,
        navInstruction = guidance.currentInstruction,
        activeCall = call,
        currentWeather = null,
        currentMessage = messages.currentMessage,
        musicLoadingPageFactory = null,
        messageMenuPageFactory = {
            menusOpened++
            StubPageProvider(name = "menu", frame = LiveScreenPresets.idle(0))
        },
        routeWriter = englishRouteWriter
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
        pageVoice = null,
        routeWriter = englishRouteWriter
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

    /** The object decides and not its place: Music is what was under the finger. */
    @Test
    fun `Open opens the entry that was drawn wherever it is by now`() = runTest {
        start()
        focusOnMusic()
        touch(FunctionId.SELECT)
        entries.value = entries.value.toMutableList().apply { java.util.Collections.swap(this, 2, 4) }
        runCurrent()

        assertEquals(listOf(RootMenuItem.MUSIC), opened)
    }

    /** What the entry leads to depends on what is going on, and it is another thing by then. */
    @Test
    fun `Open does not open something the entry did not lead to when it was drawn`() {
        val guiding = NavInstruction("Turn right", "Main Street", "300 m", ManeuverType.TURN_RIGHT)
        val ana = CallInfo("Ana", "01", CallStatus.RINGING, id = 1L)
        val changes = listOf<Triple<RootMenuItem, suspend TouchActsOnWhatWasDrawnTest.() -> Unit, suspend TouchActsOnWhatWasDrawnTest.() -> Unit>>(
            Triple(RootMenuItem.MESSAGE, {}, { messages.setMessage(message("Hello")) }),
            Triple(RootMenuItem.MESSAGE, { messages.setMessage(message("Hello")) }, { messages.setMessage(message("Another")) }),
            Triple(RootMenuItem.MESSAGE, { messages.setMessage(message("Hello")) }, { messages.setMessage(null) }),
            Triple(RootMenuItem.NAVIGATION, {}, { guidance.state.value = guiding }),
            Triple(RootMenuItem.NAVIGATION, { guidance.state.value = guiding }, { guidance.state.value = null }),
            Triple(RootMenuItem.CALL, {}, { call.value = ana }),
            Triple(RootMenuItem.CALL, { call.value = ana }, { call.value = ana.copy(id = 2L) })
        )
        for ((index, change) in changes.withIndex()) for (redrawnFirst in listOf(false, true)) runTest {
            val (item, before, meanwhile) = change
            with(TouchActsOnWhatWasDrawnTest()) {
                before()
                start()
                input.injectMirrorSelection(item.ordinal, shown.renderToken)
                runCurrent()
                val drawn = shown
                if (redrawnFirst) {
                    meanwhile()
                    runCurrent()
                    input.injectMirrorPress(FunctionId.SELECT, drawn.renderToken)
                } else {
                    input.injectMirrorPress(FunctionId.SELECT, drawn.renderToken)
                    meanwhile()
                }
                runCurrent()

                val case = "$item, change $index, redrawn first $redrawnFirst"
                assertEquals(case, 0, opened.size + menusOpened)
                val entry = { page: MirrorState.Projecting -> (page.page.content as MirrorContent.Items).entries[item.ordinal].subject }
                assertNotEquals(case, entry(drawn), entry(shown))

                touch(FunctionId.SELECT)
                runCurrent()
                assertEquals("$case, once it is drawn", 1, opened.size + menusOpened)
            }
        }
    }

    // --- The same thing drawn again ---------------------------------------------------------

    /** When the engine gets to the change that happens around a tap. */
    private enum class Redraw { BEFORE_THE_TAP_ARRIVES, QUEUED_BEFORE_IT, QUEUED_AFTER_IT }

    /** Five taps, a second apart, each one crossing with [change]. */
    private suspend fun TestScope.fiveTaps(
        redraw: Redraw,
        change: (Int) -> Unit,
        tap: suspend (renderToken: Long) -> Unit
    ) = repeat(5) { second ->
        val drawn = shown.renderToken
        if (redraw == Redraw.QUEUED_AFTER_IT) tap(drawn)
        change(second)
        if (redraw == Redraw.BEFORE_THE_TAP_ARRIVES) runCurrent()
        if (redraw != Redraw.QUEUED_AFTER_IT) tap(drawn)
        runCurrent()
        assertNotEquals("the change is drawn", drawn, shown.renderToken)
        advanceTimeBy(1.seconds)
    }

    private fun playing(second: Int) = MusicState(TrackMetadata("Title", "Artist $second"), PlaybackStatus.PLAYING)

    @Test
    fun `five of five taps reach the music while the artist changes every second`() {
        for (redraw in Redraw.entries) runTest {
            with(TouchActsOnWhatWasDrawnTest()) {
                music.state.value = playing(-1)
                start(
                    claim = MusicPageProvider(
                        music.currentState, englishClusterText, volumeControlOn, musicAutoReturnOff, music
                    )
                )
                fiveTaps(redraw, { music.state.value = playing(it) }) { input.injectMirrorPress(FunctionId.SELECT, it) }
                fiveTaps(redraw, { music.state.value = playing(10 + it) }) { input.injectMirrorPress(FunctionId.PREVIOUS, it) }

                assertEquals("Next, $redraw", 5, music.nextCalls)
                assertEquals("Volume up, $redraw", 5, music.volUpCalls)
            }
        }
    }

    @Test
    fun `five of five taps repeat the turn while the distance changes every second`() {
        for (redraw in Redraw.entries) runTest {
            with(TouchActsOnWhatWasDrawnTest()) {
                val at = { metres: Int -> NavInstruction("Turn right", "Main Street", "$metres m", ManeuverType.TURN_RIGHT) }
                guidance.state.value = at(300)
                start(claim = NavigationPageProvider(guidance.currentInstruction, englishClusterText, guidance, volumeSource = null, navigationStop = null, routeWriter = englishRouteWriter))
                fiveTaps(redraw, { guidance.state.value = at(290 - it) }) { input.injectMirrorPress(FunctionId.SELECT, it) }

                assertEquals("$redraw", 5, guidance.repeatManeuverCalls)
            }
        }
    }

    @Test
    fun `five of five taps select Music while the artist changes every second`() {
        for (redraw in Redraw.entries) runTest {
            with(TouchActsOnWhatWasDrawnTest()) {
                music.state.value = playing(-1)
                start()
                var selected = 0
                repeat(5) { second ->
                    val drawn = shown.renderToken
                    if (redraw == Redraw.QUEUED_AFTER_IT) input.injectMirrorSelection(RootMenuItem.MUSIC.ordinal, drawn)
                    music.state.value = playing(second)
                    if (redraw == Redraw.BEFORE_THE_TAP_ARRIVES) runCurrent()
                    if (redraw != Redraw.QUEUED_AFTER_IT) input.injectMirrorSelection(RootMenuItem.MUSIC.ordinal, drawn)
                    runCurrent()
                    if (root.selectedItem == RootMenuItem.MUSIC) selected++
                    input.injectMirrorSelection(0, shown.renderToken)
                    runCurrent()
                    advanceTimeBy(1.seconds)
                }

                assertEquals("$redraw", 5, selected)
            }
        }
    }

    @Test
    fun `a tap on a drawing too old to be remembered does nothing`() = runTest {
        start()
        val drawn = shown.renderToken
        repeat(100) { engine.invalidate() }
        input.injectMirrorPress(FunctionId.NEXT, drawn)
        runCurrent()

        assertEquals(0, root.selectionIndex)
    }

    /** The second tap was on the same drawing, and what it opened has nothing to do with it. */
    @Test
    fun `a double tap on Open opens once`() = runTest {
        start()
        focusOnMusic()
        val drawn = shown.renderToken
        repeat(2) { input.injectMirrorPress(FunctionId.SELECT, drawn) }
        runCurrent()

        assertEquals(listOf(RootMenuItem.MUSIC), opened)
        assertEquals(listOf("RootMenu", "opened"), shown.trail)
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

    private val pressed = mutableListOf<FunctionId>()

    /** A page whose BACK is the one the notice over it offers. */
    private val listening = object : PageProvider by StubPageProvider("listening", LiveScreenPresets.idle(0)) {
        val redraws = MutableStateFlow(0)
        override val invalidations: Flow<Unit> = redraws.drop(1).map { }

        override fun mirror(): MirrorPage = mirrorPageOf(
            name,
            render(0),
            listOf(
                MirrorAction(MirrorActionToken.GO_BACK, FunctionId.BACK, MirrorSlot.LEFT),
                MirrorAction(MirrorActionToken.OPEN, FunctionId.SELECT, MirrorSlot.PRIMARY)
            )
        )

        override fun onInput(functionId: FunctionId): NavigationAction {
            pressed += functionId
            return NavigationAction.None
        }
    }

    private fun TestScope.postNotice() {
        engine.popUpBand.show(PopUpFunction.VOICE_INPUT, PopUpContent("Hi", ColorId.GREY_LIGHT))
        runCurrent()
    }

    private fun TestScope.withdrawNotice() {
        engine.popUpBand.withdraw(PopUpFunction.VOICE_INPUT)
        runCurrent()
    }

    @Test
    fun `a notice does not take the touch made on the page before it came up`() = runTest {
        start(claim = listening)
        val page = shown.renderToken
        postNotice()
        input.injectMirrorPress(FunctionId.BACK, page)
        runCurrent()
        assertEquals(emptyList<FunctionId>(), pressed)
        assertEquals("Hi", shown.popUp?.message)

        touch(FunctionId.SELECT)
        touch(FunctionId.BACK)
        runCurrent()
        assertEquals("its own button works, and no other", listOf(FunctionId.BACK), pressed)
    }

    @Test
    fun `a touch on a notice is not lost when the page under it is drawn again`() = runTest {
        start(claim = listening)
        postNotice()
        val overNotice = shown.renderToken
        listening.redraws.value++
        runCurrent()
        assertNotEquals(overNotice, shown.renderToken)

        input.injectMirrorPress(FunctionId.BACK, overNotice)
        runCurrent()

        assertEquals(listOf(FunctionId.BACK), pressed)
    }

    @Test
    fun `the page does not take the touch made on a notice that is gone`() = runTest {
        start(claim = listening)
        postNotice()
        val overNotice = shown.renderToken
        withdrawNotice()
        assertEquals(null, shown.popUp)

        input.injectMirrorPress(FunctionId.BACK, overNotice)
        runCurrent()

        assertEquals(emptyList<FunctionId>(), pressed)
    }

    @Test
    fun `a notice shown before the screen came is not closed by a touch on the page`() = runTest {
        engine.start(input, backgroundScope)
        runCurrent()
        postNotice()
        input.enterMode(DashboardMode.SAB_MODE)
        runCurrent()

        touch(FunctionId.SELECT)
        runCurrent()

        assertEquals("Hi", engine.popUpBand.covering?.content?.text)
    }

    /** Its button was the BACK of the page that goes, and on the next one BACK may be something else. */
    @Test
    fun `a page that comes up under a notice is not hidden by it nor pressed through it`() = runTest {
        start()
        postNotice()
        val overNotice = shown.renderToken
        claims.value = listening
        runCurrent()
        assertEquals("listening", shown.page.pageName)
        assertEquals(null, shown.popUp)

        input.injectMirrorPress(FunctionId.BACK, overNotice)
        runCurrent()
        assertEquals(emptyList<FunctionId>(), pressed)
        touch(FunctionId.BACK)
        runCurrent()
        assertEquals(listOf(FunctionId.BACK), pressed)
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

    /** Which call a touch is for comes before what is drawn by then, and the rider wants that one over. */
    @Test
    fun `Reject ends the call it was drawn for although it was answered meanwhile`() = runTest {
        val telecom = RecordingTelecomAdapter()
        telecom.setIncomingCall(CallInfo("Ana", "01", CallStatus.RINGING))
        start(claim = CallPageProvider(telecom.currentCall, englishClusterText, telecom, null))
        touch(FunctionId.BACK)
        telecom.acceptCall()
        telecom.resetCounts()
        runCurrent()

        assertEquals(1, telecom.rejectCalls)
        assertEquals(CallStatus.DISCONNECTED, telecom.currentCall.value?.status)
    }

    @Test
    fun `neither Reject nor Answer reaches the call that came after the one drawn`() {
        for (key in listOf(FunctionId.BACK, FunctionId.SELECT)) runTest {
            val telecom = RecordingTelecomAdapter()
            telecom.setIncomingCall(CallInfo("Ana", "01", CallStatus.RINGING, id = 1L))
            with(TouchActsOnWhatWasDrawnTest()) {
                start(claim = CallPageProvider(telecom.currentCall, englishClusterText, telecom, null))
                touch(key)
                val next = CallInfo("Ana", "01", CallStatus.RINGING, id = 2L)
                telecom.setIncomingCall(next)
                runCurrent()

                assertEquals("$key", next, telecom.currentCall.value)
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
        postNotice()
        val overNotice = shown
        assertNotEquals(page.renderToken, overNotice.renderToken)
        assertSame(page.mount, overNotice.mount)
        assertEquals("the delivery of the page still arrives", page.delivery, overNotice.delivery)
    }
}
