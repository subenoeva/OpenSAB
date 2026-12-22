package com.opensab.app.ui.settings

import app.cash.turbine.test
import com.opensab.app.R
import com.opensab.app.ui.MainDispatcherRule
import com.opensab.domain.nav.route.GpxReadResult
import com.opensab.domain.nav.route.GpxRoute
import com.opensab.domain.nav.route.GpxRouteReader
import com.opensab.domain.nav.route.RouteInstructionWriter
import com.opensab.domain.nav.route.RouteNavigator
import com.opensab.domain.nav.route.RoutePhase
import com.opensab.domain.nav.route.RouteStore
import com.opensab.domain.nav.route.RouteTextResolver
import com.opensab.domain.nav.route.RouteWord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import java.io.FileNotFoundException
import java.io.InputStream
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class GpxRouteViewModelTest {

    @get:Rule val mainDispatcherRule = MainDispatcherRule()

    private val store = object : RouteStore {
        var route: GpxRoute? = null
        override fun save(input: InputStream) = GpxRouteReader.read(input).also { if (it is GpxReadResult.Success) route = it.route }
        override fun load() = route
        override var finished = false
        override fun clear() { route = null }
    }
    private val navigator = RouteNavigator(
        store, { emptyFlow() }, MutableStateFlow(true), MutableStateFlow(true),
        RouteInstructionWriter(object : RouteTextResolver {
            override val locale = Locale.ENGLISH
            override fun resolve(word: RouteWord) = word.name
        }),
        Dispatchers.Unconfined,
    )
    private var content: () -> InputStream = { throw FileNotFoundException() }
    private val uri = "content://files/home-to-work.gpx"

    @Test
    fun `a good file is offered to follow, a bad one says why and changes nothing`() = runTest {
        val viewModel = GpxRouteViewModel(navigator) { content() }
        viewModel.uiState.test {
            suspend fun load(text: String?): GpxRouteUiState {
                // The flow drops a state nobody read in time, so the file waits until the loading one is seen.
                val seen = CountDownLatch(1)
                content = {
                    seen.await(10, TimeUnit.SECONDS)
                    text?.byteInputStream() ?: throw FileNotFoundException()
                }
                viewModel.sendIntent(GpxRouteUiIntent.Load(uri))
                var state = awaitItem()
                while (!state.loading) state = awaitItem()
                seen.countDown()
                while (state.loading) state = awaitItem()
                return state
            }

            val good = load("<gpx><metadata><name>Loop</name></metadata><wpt lat=\"1\" lon=\"1\"/></gpx>")
            assertNull(good.problem)
            assertEquals("Loop", navigator.state.value.routeName)
            assertEquals(R.string.gpx_route_problem_not_gpx, load("junk").problem)
            assertEquals(R.string.gpx_route_problem_unreadable, load(null).problem)
            assertEquals("Loop", navigator.state.value.routeName)

            viewModel.sendIntent(GpxRouteUiIntent.Clear)
            var last = awaitItem()
            while (last.route.phase != RoutePhase.NONE || last.problem != null) last = awaitItem()
            assertNull(store.route)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `the chosen file stays out of the log`() {
        val text = GpxRouteUiIntent.Load(uri).toString()
        assertFalse(text, uri in text)
    }
}
