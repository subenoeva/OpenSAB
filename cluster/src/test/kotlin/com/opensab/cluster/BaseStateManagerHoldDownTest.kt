package com.opensab.cluster

import com.opensab.cluster.call.CallPageProvider
import com.opensab.cluster.mirror.MirrorAction
import com.opensab.cluster.mirror.MirrorActionToken
import com.opensab.cluster.mirror.MirrorPage
import com.opensab.cluster.mirror.MirrorSlot
import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.cluster.text.englishClusterText
import com.opensab.cluster.text.englishRouteWriter
import com.opensab.domain.audio.NoCuePlayer
import com.opensab.domain.call.CallInfo
import com.opensab.domain.call.CallStatus
import com.opensab.domain.call.RecordingTelecomAdapter
import com.opensab.domain.music.RecordingVolumeSource
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.input.DashboardMode
import com.opensab.sab.protocol.projection.RequestIdGenerator
import com.opensab.sab.session.input.FakeInputDispatcher
import com.opensab.sab.session.projection.ActiveIndicatorsPublisher
import com.opensab.sab.session.projection.RecordingScreenProjector
import com.opensab.sab.session.vehicle.VehicleCapabilitiesHolder
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** Holding ▼ reaches the shortcut the rider chose, and only where nobody else needs the key. */
@OptIn(ExperimentalCoroutinesApi::class)
class BaseStateManagerHoldDownTest {

    private class MutePage(override val name: String) : PageProvider {
        val pressed = mutableListOf<FunctionId>()
        override val onResumeBehavior = ResumeBehavior.RETAIN
        override val invalidations = kotlinx.coroutines.flow.emptyFlow<Unit>()
        override fun render(requestId: Int) = LiveScreenPresets.idle(requestId)
        override fun onInput(functionId: FunctionId): NavigationAction {
            pressed += functionId
            return NavigationAction.None
        }

        override fun mirror() = MirrorPage(
            name, null, emptyList(), com.opensab.sab.protocol.assignment.ColorId.BLUE,
            listOf(MirrorAction(MirrorActionToken.VOLUME_MUTE, FunctionId.VOLUME_MUTE, MirrorSlot.LEFT))
        )
    }

    private val root = MutePage("Root")
    private val target = MutePage("Target")
    private val input = FakeInputDispatcher()
    private val mirror = ProjectionMirror()
    private val claims = MutableStateFlow<PageProvider?>(null)

    private suspend fun TestScope.engine(shortcut: HoldDownShortcut?): BaseStateManager {
        val projector = RecordingScreenProjector()
        return BaseStateManager(
            screenProjector = projector,
            requestIdGenerator = RequestIdGenerator(),
            rootPageFactory = { root },
            capabilities = VehicleCapabilitiesHolder(),
            activeIndicators = ActiveIndicatorsPublisher(projector),
            projectionMirror = mirror,
            interruptSource = object : InterruptSource {
                override val interrupting = claims
            },
            pageVoice = null,
            cuePlayer = NoCuePlayer,
            holdDownShortcut = shortcut ?: HoldDownShortcut.None,
            routeWriter = englishRouteWriter
        ).also {
            it.start(input, backgroundScope)
            input.enterMode(DashboardMode.SAB_MODE)
            runCurrent()
        }
    }

    private val toTarget = object : HoldDownShortcut {
        override val label = MirrorActionToken.OPEN_GARAGE
        override fun pageFrom(mounted: PageProvider) = target
    }

    private fun trail(engine: BaseStateManager) = engine.stack.snapshot().map { it.name }

    private fun test(body: suspend TestScope.() -> Unit) = runTest(UnconfinedTestDispatcher(), testBody = body)

    @Test
    fun `with no shortcut the page keeps the key`() = test {
        val engine = engine(shortcut = null)

        input.press(FunctionId.VOLUME_MUTE)
        runCurrent()

        assertEquals(listOf(FunctionId.VOLUME_MUTE), root.pressed)
        assertEquals(listOf("Root"), trail(engine))
    }

    @Test
    fun `the shortcut opens its page right above the root, however deep the rider was`() = test {
        val engine = engine(toTarget)
        engine.stack.push(MutePage("Deep"))
        engine.stack.push(MutePage("Deeper"))
        engine.invalidate()

        input.press(FunctionId.VOLUME_MUTE)
        runCurrent()

        assertEquals(listOf("Root", "Target"), trail(engine))
    }

    /** The cluster may repeat the key while it is held. */
    @Test
    fun `holding again on the page it opens changes nothing`() = test {
        val engine = engine(toTarget)

        repeat(3) { input.press(FunctionId.VOLUME_MUTE) }
        runCurrent()

        assertEquals(listOf("Root", "Target"), trail(engine))
        assertEquals(emptyList<FunctionId>(), target.pressed)
    }

    @Test
    fun `a shortcut with nowhere to go leaves the key to the page`() = test {
        engine(object : HoldDownShortcut {
            override val label = null
            override fun pageFrom(mounted: PageProvider) = error("nobody asked for a page")
        })

        input.press(FunctionId.VOLUME_MUTE)
        runCurrent()

        assertEquals(listOf(FunctionId.VOLUME_MUTE), root.pressed)
    }

    /** Any key cancels the crash countdown, and mute silences a call: neither may be hijacked. */
    @Test
    fun `a page that claimed the screen keeps the key`() = test {
        val engine = engine(toTarget)
        val urgent = MutePage("Urgent")
        claims.value = urgent
        runCurrent()

        input.press(FunctionId.VOLUME_MUTE)
        runCurrent()

        assertEquals(listOf(FunctionId.VOLUME_MUTE), urgent.pressed)
        assertEquals(listOf("Root", "Urgent"), trail(engine))
        assertEquals(listOf(MirrorActionToken.VOLUME_MUTE), mirroredTokens())
    }

    @Test
    fun `a live call opened from the carousel keeps its mute`() = test {
        val engine = engine(toTarget)
        val volume = RecordingVolumeSource()
        engine.stack.push(
            CallPageProvider(
                activeCall = MutableStateFlow(CallInfo(callerName = "Ana", callerNumber = "1", status = CallStatus.ACTIVE)),
                copy = englishClusterText,
                telecomAdapter = RecordingTelecomAdapter(),
                volumeSource = volume
            )
        )
        engine.invalidate()

        input.press(FunctionId.VOLUME_MUTE)
        runCurrent()

        assertEquals(1, volume.totalCalls)
        assertEquals(2, engine.stack.size)
    }

    /** The app's button must say what its tap will do. */
    @Test
    fun `the mirror names the shortcut instead of mute`() = test {
        engine(toTarget)

        assertEquals(listOf(MirrorActionToken.OPEN_GARAGE), mirroredTokens())
    }

    @Test
    fun `a tap on the shortcut opens what it was drawn for or nothing`() = test {
        val chosen = object : HoldDownShortcut {
            override var label: MirrorActionToken? = MirrorActionToken.OPEN_GARAGE
            override fun pageFrom(mounted: PageProvider) = target
        }
        val engine = engine(chosen)
        val drawn = (mirror.state.value as MirrorState.Projecting).renderToken

        chosen.label = MirrorActionToken.SWITCH_MUSIC_NAVIGATION
        input.injectMirrorPress(FunctionId.VOLUME_MUTE, drawn)
        runCurrent()
        assertEquals(listOf("Root"), trail(engine))

        input.injectMirrorPress(FunctionId.VOLUME_MUTE, (mirror.state.value as MirrorState.Projecting).renderToken)
        runCurrent()
        assertEquals(listOf("Root", "Target"), trail(engine))
        assertEquals(emptyList<FunctionId>(), root.pressed)
    }

    private fun mirroredTokens() =
        (mirror.state.value as MirrorState.Projecting).page.actions.map { it.token }
}
