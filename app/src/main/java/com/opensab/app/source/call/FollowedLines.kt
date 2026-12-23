package com.opensab.app.source.call

import com.opensab.domain.call.LineState
import com.opensab.domain.call.PhoneLines
import com.opensab.logging.Log

/**
 * One listener for the whole phone and one for each SIM there is, and what they say put together.
 *
 * All from one thread, the one the listeners are called in.
 *
 * @param follow starts to listen to that SIM, or to the whole phone with `null`, and gives how to stop.
 */
internal class FollowedLines(
    private val follow: (sim: Int?, onState: (LineState) -> Unit) -> () -> Unit,
    private val tell: (PhoneLines?) -> Unit
) {
    private class Followed(var state: LineState? = null, var stop: () -> Unit = {})

    private val lines = mutableMapOf<Int?, Followed>()

    /** Until the SIMs are known, that there are none means nothing. */
    private var knowsSims = false

    fun start() = listenTo(null)

    fun onSims(now: Set<Int>) {
        knowsSims = true
        (lines.keys.filterNotNull() - now).forEach { gone -> lines.remove(gone)?.end() }
        (now - lines.keys.filterNotNull().toSet()).forEach(::listenTo)
        report()
    }

    fun stop() {
        val all = lines.values.toList()
        lines.clear()
        all.forEach { it.end() }
    }

    private fun listenTo(sim: Int?) {
        val line = Followed()
        lines[sim] = line
        line.stop = follow(sim) { state ->
            line.state = state
            // One that was let go may still have something on its way.
            if (lines[sim] === line) report()
        }
    }

    /** One that cannot be let go does not keep the others. */
    private fun Followed.end() = try {
        stop()
    } catch (e: Exception) {
        Log.w("A line of the phone could not be let go (%s)", e.javaClass.simpleName)
    }

    /** Nothing is told while any of them has yet to speak. */
    private fun report() {
        val device = lines[null]?.state
        val sims = lines.mapNotNull { (sim, line) -> sim?.let { it to line.state } }.toMap()
        when {
            !knowsSims -> Unit
            sims.isEmpty() -> tell(null)
            device != null && null !in sims.values -> tell(PhoneLines(device, sims.mapValues { it.value!! }))
        }
    }
}
