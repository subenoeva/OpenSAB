package com.opensab.domain.nav.route

import com.opensab.domain.nav.ManeuverType
import com.opensab.domain.nav.NavInstruction
import java.math.BigDecimal
import java.util.Locale
import kotlin.math.roundToInt

/** What the own route says, before it has a language. Equal cues are always written the same. */
data class RouteCue(val headline: RouteHeadline, val detail: List<RoutePart> = emptyList())

/** The line on top: how far, or what is going on when there is no distance to give. */
sealed interface RouteHeadline {
    /** Only SEARCHING_GPS and ARRIVED today. */
    data class Word(val word: RouteWord) : RouteHeadline
    data class Distance(val distance: RouteDistance) : RouteHeadline
}

sealed interface RoutePart {
    data class Word(val word: RouteWord) : RoutePart

    /** The name of a point, in the rider's words. */
    data class Name(val name: String) : RoutePart {
        override fun toString() = "Name(<redacted>)"
    }
}

enum class RouteUnit { METERS, KILOMETERS }

/** A distance already rounded as it is shown, so two that read the same are equal. */
data class RouteDistance(val amount: BigDecimal, val unit: RouteUnit) {
    companion object {
        fun of(meters: Double): RouteDistance {
            val step = if (meters < 300) 10 else 50
            val rounded = (meters / step).roundToInt() * step
            return when {
                rounded < 1_000 -> RouteDistance(BigDecimal(rounded), RouteUnit.METERS)
                meters < 9_950 -> RouteDistance(kilometers("%.1f", meters), RouteUnit.KILOMETERS)
                else -> RouteDistance(kilometers("%.0f", meters), RouteUnit.KILOMETERS)
            }
        }

        private fun kilometers(format: String, meters: Double) = BigDecimal(String.format(Locale.ROOT, format, meters / 1_000))
    }
}

/**
 * The instructions of the own route, with no words in them: the cluster and the voice may speak two
 * languages, and each puts its own. No turn is ever set, because the route knows none.
 */
object OwnRoute {

    fun searching(): NavInstruction = instruction(RouteCue(RouteHeadline.Word(RouteWord.SEARCHING_GPS)))

    fun guiding(guidance: RouteGuidance): NavInstruction {
        if (guidance.status == RouteStatus.ARRIVED) {
            return instruction(RouteCue(RouteHeadline.Word(RouteWord.ARRIVED)), ManeuverType.DESTINATION)
        }
        val bearing = RoutePart.Word(compass(guidance.bearingDegrees))
        val detail = when (guidance.status) {
            RouteStatus.OFF_ROUTE -> listOf(RoutePart.Word(RouteWord.OFF_ROUTE), bearing)
            RouteStatus.WRONG_WAY -> listOf(RoutePart.Word(RouteWord.WRONG_WAY), bearing)
            RouteStatus.APPROACHING -> listOf(bearing, RoutePart.Word(RouteWord.ROUTE_START))
            else -> listOfNotNull(
                bearing,
                guidance.pointName?.let { RoutePart.Name(it) } ?: RoutePart.Word(RouteWord.ROUTE_END).takeIf { guidance.toEnd },
            )
        }
        return instruction(RouteCue(RouteHeadline.Distance(RouteDistance.of(guidance.distanceMeters)), detail))
    }

    private fun compass(degrees: Double): RouteWord = RouteWord.entries[(degrees / 45.0).roundToInt().mod(8)]

    private fun instruction(cue: RouteCue, maneuver: ManeuverType = ManeuverType.UNKNOWN) = NavInstruction(
        title = "",
        streetName = "",
        distanceFormatted = "",
        maneuver = maneuver,
        timestamp = 0L,
        fromOwnRoute = true,
        route = cue,
    )
}
