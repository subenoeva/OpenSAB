package com.opensab.domain.nav

/**
 * Reads calimoto guidance, known from two real notifications in English. The title is the distance
 * and the instruction, "in 700 meters At the roundabout, take exit 2"; the text is the instruction
 * again with its street, "At the roundabout, take exit 2 onto Stationslaan".
 *
 * That repetition is what tells guidance from anything else calimoto posts, whatever the language.
 * Only the two turns seen are named. Any other keeps its whole sentence in place of the street, so
 * the rider reads it instead of a guess. There is no arrow and no category.
 */
object CalimotoReader : NavigationReader {

    override val packageNames: Set<String> = setOf("com.calimoto.calimoto")
    override val appNames: List<String> = listOf("calimoto")
    override val arrowDrawables: Set<String> = emptySet()
    override val postsCategory: Boolean = false

    private val DISTANCE = Regex("""\p{Nd}+(?:[.,]\p{Nd}+)?[\s\u00A0]\p{L}+""")
    private const val RIGHT = "Turn right"
    private val EXIT = Regex("""At the roundabout, (take exit \d+)""")
    private const val ONTO = " onto "

    override fun presence(notification: NavigationNotification): NavigationPresence =
        if (partsOf(notification) == null) NavigationPresence.NOT_GUIDING else NavigationPresence.GUIDING

    override fun read(notification: NavigationNotification): NavInstruction? {
        val (distance, instruction, rest) = partsOf(notification) ?: return null
        val exit = EXIT.matchEntire(instruction)?.groupValues?.get(1)
        val known = rest.isEmpty() || rest.startsWith(ONTO)
        return NavInstruction(
            title = instruction,
            streetName = when {
                exit != null && known -> exit + rest
                instruction == RIGHT && known -> rest.removePrefix(ONTO)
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

    /** `null` unless the title is a distance followed by the words the text begins with. */
    private fun partsOf(notification: NavigationNotification): Parts? {
        val title = notification.title?.trim().orEmpty()
        val text = notification.text?.trim().orEmpty()
        if (!notification.isForegroundService || text.isEmpty()) return null
        val distance = DISTANCE.find(title) ?: return null
        val instruction = title.substring(distance.range.last + 1).trim()
        val rest = text.removePrefix(instruction)
        return Parts(distance.value, instruction, rest)
            .takeIf { instruction.isNotEmpty() && text.startsWith(instruction) && (rest.isEmpty() || !rest[0].isLetterOrDigit()) }
    }
}
