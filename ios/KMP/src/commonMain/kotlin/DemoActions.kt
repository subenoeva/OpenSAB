package com.opensab.sab.session

import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** A single manual exercise. Elapsed time is supplied by the phone's monotonic clock. */
class SosTest internal constructor() {
    var secondsLeft = 10
        private set

    internal fun advance(elapsedSeconds: Int): Boolean {
        if (elapsedSeconds < 0) return false
        val remaining = (10 - elapsedSeconds).coerceAtLeast(0)
        if (remaining >= secondsLeft) return false
        secondsLeft = remaining
        return true
    }
}

/** No side effects on completion. Identity keeps ticks from a previous run inert. */
internal class DemoSos {
    var active: SosTest? = null
        private set
    private var title = "Test starten"

    fun start(): Boolean {
        if (active != null) return false
        active = SosTest()
        return true
    }

    fun advance(test: SosTest, elapsedSeconds: Int): Boolean {
        if (test !== active || !test.advance(elapsedSeconds)) return false
        if (test.secondsLeft == 0) {
            active = null
            title = "Test beendet"
        }
        return true
    }

    fun cancel(test: SosTest): Boolean {
        if (test !== active) return false
        active = null
        title = "Test abgebrochen"
        return true
    }

    fun sample(): DemoSample {
        val test = active ?: return DemoSample(title, "Kein Versand", "")
        return DemoSample("Test · ${test.secondsLeft} s", "Links zum Abbrechen", "")
    }
}

/** A local counter is the only result. No destination addresses, credentials or callbacks. */
internal class DemoGarage(private val clock: TimeSource = TimeSource.Monotonic) {
    val targets = listOf("Tor A", "Tor B")
    var count = 0
        private set
    var confirming = false
        private set
    private var armedAt: TimeMark? = null
    private var detail = "Test auswählen"

    fun select(): Boolean {
        if (!confirming) {
            confirming = true
            return true
        }
        // Never interpret a second press as confirmation until the question was acknowledged.
        val start = armedAt ?: return false
        if (start.elapsedNow() >= 10.seconds) return expire()
        count++
        reset("Test #$count · nur lokal")
        return true
    }

    fun acknowledge() {
        if (confirming && armedAt == null) armedAt = clock.markNow()
    }

    fun reset(message: String = "Test auswählen") {
        confirming = false
        armedAt = null
        detail = message
    }

    fun expire(): Boolean {
        if (armedAt == null) return false
        reset("Test abgelaufen")
        return true
    }

    fun sample(index: Int) = DemoSample(
        targets[index], if (confirming) "Test bestätigen? · 10 s" else detail, ""
    )
}
