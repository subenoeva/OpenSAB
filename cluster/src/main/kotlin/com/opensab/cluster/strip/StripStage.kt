package com.opensab.cluster.strip

import com.opensab.sab.session.projection.PopUpFunction

/**
 * Which idle strips the mounted page leaves room for. Empty without the screen.
 *
 * @property turn grows each time the strips are shut and each time they open again. Losing the screen and
 *   having it back at once is another turn, and what was wanted in one is not for the next.
 */
data class StripStage(val room: Set<PopUpFunction> = emptySet(), val turn: Long = 0)
