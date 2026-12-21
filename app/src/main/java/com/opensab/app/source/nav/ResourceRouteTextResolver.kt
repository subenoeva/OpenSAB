package com.opensab.app.source.nav

import android.content.Context
import androidx.annotation.StringRes
import com.opensab.app.R
import com.opensab.domain.nav.route.RouteTextResolver
import com.opensab.domain.nav.route.RouteWord
import java.util.Locale

/** The words of the GPX guidance, in the language the rest of the cluster is painted in. */
class ResourceRouteTextResolver(context: Context) : RouteTextResolver {

    private val appContext = context.applicationContext

    override val locale: Locale get() = appContext.resources.configuration.locales[0]

    override fun resolve(word: RouteWord): String = appContext.getString(word.string())
}

/** No `else` branch: a word without a string must not compile. */
@StringRes
internal fun RouteWord.string(): Int = when (this) {
    RouteWord.NORTH -> R.string.gpx_route_north
    RouteWord.NORTHEAST -> R.string.gpx_route_northeast
    RouteWord.EAST -> R.string.gpx_route_east
    RouteWord.SOUTHEAST -> R.string.gpx_route_southeast
    RouteWord.SOUTH -> R.string.gpx_route_south
    RouteWord.SOUTHWEST -> R.string.gpx_route_southwest
    RouteWord.WEST -> R.string.gpx_route_west
    RouteWord.NORTHWEST -> R.string.gpx_route_northwest
    RouteWord.ROUTE_START -> R.string.gpx_route_start
    RouteWord.ROUTE_END -> R.string.gpx_route_end
    RouteWord.OFF_ROUTE -> R.string.gpx_route_off
    RouteWord.WRONG_WAY -> R.string.gpx_route_wrong_way
    RouteWord.SEARCHING_GPS -> R.string.gpx_route_searching
    RouteWord.FINISHED -> R.string.gpx_route_finished
}
