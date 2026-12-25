package com.opensab.cluster

import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.domain.audio.NoCuePlayer
import com.opensab.sab.protocol.input.DashboardMode
import com.opensab.sab.protocol.projection.RequestIdGenerator
import com.opensab.sab.session.input.FakeInputDispatcher
import com.opensab.sab.session.projection.ActiveIndicatorsPublisher
import com.opensab.sab.session.projection.RecordingScreenProjector
import com.opensab.sab.session.vehicle.VehicleCapabilitiesHolder
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** A page has no say in the language, so it is the engine that draws it again when that changes. */
@OptIn(ExperimentalCoroutinesApi::class)
class BaseStateManagerLanguageTest {

    @Test
    fun thePageOnScreenIsDrawnAgainInTheNewLanguageWithoutLeavingIt() = runTest(UnconfinedTestDispatcher()) {
        val language = MutableStateFlow<String?>(null)
        val page = StubPageProvider("Menu", LiveScreenPresets.music(1, "Music", "Yesterday", "The Beatles", playing = true))
        val projector = RecordingScreenProjector()
        val engine = BaseStateManager(
            screenProjector = projector,
            requestIdGenerator = RequestIdGenerator(),
            rootPageFactory = { page },
            capabilities = VehicleCapabilitiesHolder(),
            activeIndicators = ActiveIndicatorsPublisher(projector),
            projectionMirror = ProjectionMirror(),
            interruptSource = NoInterruptions,
            pageVoice = null,
            cuePlayer = NoCuePlayer,
            language = language,
        )
        val input = FakeInputDispatcher()
        engine.start(input, backgroundScope)
        input.enterMode(DashboardMode.SAB_MODE)
        runCurrent()
        val before = projector.frames.size
        assertTrue(before > 0)

        language.value = "it"
        runCurrent()
        assertEquals(before + 1, projector.frames.size)
        assertSame(page, engine.stack.peek())

        language.value = "it"
        runCurrent()
        assertEquals("the same language is not a change", before + 1, projector.frames.size)
    }
}
