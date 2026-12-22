package com.opensab.app.ui.settings

import androidx.annotation.StringRes
import androidx.lifecycle.viewModelScope
import com.opensab.app.R
import com.opensab.app.ui.base.BaseViewModel
import com.opensab.domain.nav.route.GpxProblem
import com.opensab.domain.nav.route.GpxReadResult
import com.opensab.domain.nav.route.RouteFollowState
import com.opensab.domain.nav.route.RouteNavigator
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import javax.inject.Inject

/** Opens a document the rider picked. */
fun interface RouteDocumentOpener {
    @Throws(IOException::class)
    fun open(uri: String): InputStream
}

data class GpxRouteUiState(
    val route: RouteFollowState = RouteFollowState(),
    val loading: Boolean = false,
    /** Why the last file was refused, until another one is tried. */
    @param:StringRes val problem: Int? = null,
)

sealed interface GpxRouteUiIntent {
    data class Load(val uri: String) : GpxRouteUiIntent {
        /** A file name can say where the rider is going. */
        override fun toString(): String = "Load(<redacted>)"
    }

    data object FollowAgain : GpxRouteUiIntent
    data object Clear : GpxRouteUiIntent
}

/** The route the rider chose to follow. The navigator owns it; this only offers it to the screen. */
@HiltViewModel
class GpxRouteViewModel @Inject constructor(
    private val navigator: RouteNavigator,
    private val documents: RouteDocumentOpener,
) : BaseViewModel<GpxRouteUiState, GpxRouteUiIntent, Nothing>(GpxRouteUiState()) {

    init {
        viewModelScope.launch { navigator.restore() }
        viewModelScope.launch {
            navigator.state.whileSubscribed().collect { updateState { copy(route = it) } }
        }
    }

    override suspend fun handleIntent(intent: GpxRouteUiIntent) {
        when (intent) {
            is GpxRouteUiIntent.Load -> {
                updateState { copy(loading = true, problem = null) }
                val result = load(intent.uri)
                updateState { copy(loading = false, problem = (result as? GpxReadResult.Failure)?.reason?.string()) }
            }
            GpxRouteUiIntent.FollowAgain -> navigator.followAgain()
            GpxRouteUiIntent.Clear -> {
                navigator.clear()
                updateState { copy(problem = null) }
            }
        }
    }

    private suspend fun load(uri: String): GpxReadResult = try {
        withContext(Dispatchers.IO) { documents.open(uri).use { navigator.load(it) } }
    } catch (_: IOException) {
        GpxReadResult.Failure(GpxProblem.UNREADABLE)
    } catch (_: SecurityException) {
        GpxReadResult.Failure(GpxProblem.UNREADABLE)
    }

    @StringRes
    private fun GpxProblem.string(): Int = when (this) {
        GpxProblem.TOO_LARGE -> R.string.gpx_route_problem_too_large
        GpxProblem.NOT_GPX -> R.string.gpx_route_problem_not_gpx
        GpxProblem.NO_ROUTE -> R.string.gpx_route_problem_no_route
        GpxProblem.TOO_SMALL -> R.string.gpx_route_problem_too_small
        GpxProblem.UNREADABLE -> R.string.gpx_route_problem_unreadable
    }
}
