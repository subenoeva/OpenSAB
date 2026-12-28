package com.opensab.domain.nav

/**
 * Reads calimoto guidance, known from two real notifications in English. The title is the distance
 * and the instruction, "in 700 meters At the roundabout, take exit 2"; the text is the instruction
 * again with its street, "At the roundabout, take exit 2 onto Stationslaan".
 *
 * Only notifications of exactly that form count as guidance: the text ends with the instruction or
 * goes on with "onto" and the street. Another sentence in the same form cannot be told from a turn
 * not seen yet, and whatever follows "onto" is taken for the street.
 * Only the two turns seen are named. Any other keeps its whole sentence in place of the street, so
 * the rider reads it instead of a guess. There is no arrow and no category. Its buttons have not been
 * seen, so it has no [stopButtonString].
 */
object CalimotoReader : NavigationReader {

    override val packageNames: Set<String> = setOf("com.calimoto.calimoto")
    override val appNames: List<String> = listOf("calimoto")
    override val arrowDrawables: Set<String> = emptySet()
    override val postsCategory: Boolean = false

    /** The whole title, with the only two units seen. */
    private val TITLE = Regex("""in (\d+ (?:meters|kilometers)) (.+)""")
    private const val RIGHT = "Turn right"
    private val EXIT = Regex("""At the roundabout, (take exit \d+)""")
    private const val ONTO = " onto "

    override fun presence(notification: NavigationNotification): NavigationPresence =
        if (partsOf(notification) == null) NavigationPresence.NOT_GUIDING else NavigationPresence.GUIDING

    override fun read(notification: NavigationNotification): NavInstruction? {
        val (distance, instruction, rest) = partsOf(notification) ?: return null
        val exit = EXIT.matchEntire(instruction)?.groupValues?.get(1)
        return NavInstruction(
            title = instruction,
            streetName = when {
                exit != null -> exit + rest
                instruction == RIGHT -> rest.removePrefix(ONTO)
                else -> instruction + rest
            },
            distanceFormatted = distance,
            maneuver = when {
                exit != null -> ManeuverType.ROUNDABOUT
                instruction == RIGHT -> ManeuverType.TURN_RIGHT
                else -> ManeuverType.UNKNOWN
            }
        )
    }

    private data class Parts(val distance: String, val instruction: String, val rest: String)

    /** `null` unless the title is a distance followed by the words of the text, which ends there or names the street. */
    private fun partsOf(notification: NavigationNotification): Parts? {
        val title = notification.title?.trim().orEmpty()
        val text = notification.text?.trim().orEmpty()
        if (!notification.isForegroundService || text.isEmpty()) return null
        val (distance, instruction) = TITLE.matchEntire(title)?.destructured ?: return null
        val rest = text.removePrefix(instruction)
        return Parts(distance, instruction, rest)
            .takeIf { text.startsWith(instruction) && (rest.isEmpty() || rest.startsWith(ONTO)) }
    }
}
