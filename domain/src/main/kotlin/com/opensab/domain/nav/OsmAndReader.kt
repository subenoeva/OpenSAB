package com.opensab.domain.nav

import com.opensab.domain.nav.ManeuverType.*

/**
 * Reads OsmAnd guidance. Its notification has no text of its own but the expanded one, and an arrow
 * drawn as it goes, so there is no drawing to compare: the turn is the text OsmAnd wrote, looked up
 * among its own translations. That works in any language it is in, and guesses in none.
 *
 * The title is `distance • turn`. The expanded text has up to three lines: the turn again with its
 * street and the distance of the turn after it; the next intermediate point; and what is left,
 * `distance • time • arrival • speed`. From `NavigationNotification.java` and
 * `RouteCalculationResult.java` in OsmAnd at b677504367025cbc0332a7c3c76e54ca5f9241b9.
 */
object OsmAndReader : NavigationReader {

    override val packageNames: Set<String> =
        setOf("net.osmand", "net.osmand.plus", "net.osmand.huawei", "net.osmand.dev")

    override val appNames: List<String> = listOf("OsmAnd")

    override val arrowDrawables: Set<String> = emptySet()

    private const val ROUNDABOUT_STRING = "route_roundabout_short"
    private const val U_TURN_STRING = "route_tu"

    private val byString: Map<String, ManeuverType> = mapOf(
        "route_head" to STRAIGHT,
        "route_tsll" to TURN_SLIGHT_LEFT,
        "route_tl" to TURN_LEFT,
        "route_tshl" to TURN_SHARP_LEFT,
        "route_tslr" to TURN_SLIGHT_RIGHT,
        "route_tr" to TURN_RIGHT,
        "route_tshr" to TURN_SHARP_RIGHT,
        "route_kl" to FORK_LEFT,
        "route_kr" to FORK_RIGHT
    )

    /** The leg to the destination is the one with no sentence; keeping to a side, that is where it is. */
    private val toDestination: Map<String, ManeuverType> = mapOf(
        "route_head" to DESTINATION,
        "route_kl" to DESTINATION_LEFT,
        "route_kr" to DESTINATION_RIGHT
    )

    private val unitStrings = setOf("m", "km", "mile", "foot", "yard", "nm")

    override val stringNames: Set<String> = byString.keys + U_TURN_STRING + ROUNDABOUT_STRING + unitStrings

    /** The other button pauses or resumes, which does not end anything. */
    override val stopButtonString: String = "shared_string_control_stop"

    private const val SEPARATOR = " • "
    private const val EXIT = "%1\$d"
    private const val NUMBER = """\p{Nd}+(?:[.,\u066B]\p{Nd}+)?"""
    private const val GAP = """[\s\u00A0-]"""
    private val DIGIT = Regex("""\p{Nd}""")
    private val EXIT_NUMBER = Regex("""\p{Nd}+""")
    private val DIRECTION_MARKS = Regex("[\u200E\u200F\u202A-\u202E\u2066-\u2069]")

    override fun presence(notification: NavigationNotification): NavigationPresence {
        val title = notification.title?.unmarked().orEmpty()
        return when {
            !notification.isGroupSummary -> NavigationPresence.NOTHING_NEW
            !DIGIT.containsMatchIn(title.substringBefore(SEPARATOR)) -> NavigationPresence.NOT_GUIDING
            SEPARATOR !in title -> NavigationPresence.NOTHING_NEW
            else -> NavigationPresence.GUIDING
        }
    }

    override fun read(notification: NavigationNotification): NavInstruction? {
        if (presence(notification) != NavigationPresence.GUIDING) return null
        val title = notification.title!!.unmarked()
        val distance = title.substringBefore(SEPARATOR).trim()
        val turn = title.substringAfter(SEPARATOR).trim()
        val lines = notification.bigText?.unmarked().orEmpty().split("\n")
        val arrival = lines.last().split(SEPARATOR).getOrNull(2)?.trim()

        if (turn.isEmpty()) {
            val offRoute = notification.app.offRoute
            // Before it has measured how far the route is, OsmAnd writes 0: then the words go alone.
            return if (DIGIT.findAll(distance).all { Character.digit(it.value.codePointAt(0), 10) == 0 }) {
                NavInstruction(offRoute, "", "", UNKNOWN, etaFormatted = arrival)
            } else {
                NavInstruction(offRoute, offRoute, distance, UNKNOWN, etaFormatted = arrival)
            }
        }

        val languages = notification.app.languages
        val language = (languages.firstOrNull { namesOf(turn, it).isNotEmpty() } ?: languages.firstOrNull()).orEmpty()
        val name = namesOf(turn, language).singleOrNull()
        val hasSentence = SEPARATOR !in lines.first() && (lines.size > 1 || lines.first().startsWith(turn))
        val sentence = if (hasSentence) lines.first().withoutNextDistance(language) else ""
        val street = sentence.removePrefix(turn).trim()

        val maneuver = when (name) {
            ROUNDABOUT_STRING -> notification.bySide({ roundaboutSide() }, left = ROUNDABOUT_CW, right = ROUNDABOUT)
            U_TURN_STRING -> notification.bySide({ uTurnSide() }, left = UTURN, right = UTURN_RIGHT)
            // Without what is left below, the sentence may just be missing: no arrival is made up.
            in toDestination -> when {
                hasSentence || lines.size > 1 -> byString[name]
                lines.single().isSummary() -> toDestination[name]
                else -> null
            } ?: UNKNOWN
            else -> byString[name] ?: UNKNOWN
        }

        return NavInstruction(
            title = turn,
            // With no figure, or one that lacks the exit number, OsmAnd's own words say the turn.
            streetName = if (name == ROUNDABOUT_STRING || maneuver == UNKNOWN) "$turn $street".trim() else street,
            distanceFormatted = distance,
            maneuver = maneuver,
            etaFormatted = arrival
        )
    }

    /** Whether this is the line of what is left: distance, time and arrival, each with its figures. */
    private fun String.isSummary(): Boolean =
        split(SEPARATOR).let { parts -> parts.size >= 3 && parts.take(3).all { DIGIT.containsMatchIn(it) } }

    /** The turns [turn] is the text of in one [language]: two when its translation tells them apart badly. */
    private fun namesOf(turn: String, language: Map<String, String>): List<String> =
        (byString.keys + U_TURN_STRING).filter { language[it]?.trim() == turn } +
            listOf(ROUNDABOUT_STRING).filter { language[it]?.let { text -> isExit(turn, text.trim()) } == true }

    private fun isExit(turn: String, text: String): Boolean {
        val before = text.substringBefore(EXIT, missingDelimiterValue = "")
        val after = text.substringAfter(EXIT, missingDelimiterValue = "")
        return EXIT in text && turn.length > before.length + after.length &&
            turn.startsWith(before) && turn.endsWith(after) &&
            EXIT_NUMBER.matches(turn.substring(before.length, turn.length - after.length))
    }

    /** Without the distance of the turn after this one, written in the units of [language]. */
    private fun String.withoutNextDistance(language: Map<String, String>): String {
        val units = unitStrings.mapNotNull { language[it] }.ifEmpty { return trim() }.joinToString("|") { Regex.escape(it) }
        return replace(Regex("""(?:^|\s)(?:$NUMBER$GAP(?:$units)|(?:$units)$GAP$NUMBER)\s*$"""), "").trim()
    }

    /** [UNKNOWN] when the drawing is missing or does not tell: the other side would be the wrong way round. */
    private fun NavigationNotification.bySide(
        sideOf: OsmAndDrawing.() -> OsmAndDrawing.Side?,
        left: ManeuverType,
        right: ManeuverType
    ): ManeuverType = when (app.icon()?.let { OsmAndDrawing(it).sideOf() }) {
        OsmAndDrawing.Side.LEFT -> left
        OsmAndDrawing.Side.RIGHT -> right
        null -> UNKNOWN
    }

    private fun String.unmarked(): String = replace(DIRECTION_MARKS, "")
}
