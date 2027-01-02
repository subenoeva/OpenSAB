package com.opensab.cluster.strip

import com.opensab.cluster.KeyClaim
import com.opensab.cluster.PopUpBand
import com.opensab.cluster.PopUpPress
import com.opensab.sab.session.projection.PopUpContent
import com.opensab.sab.session.projection.PopUpFunction
import org.junit.Assert.assertNull

/** What one strip asks of the band, in order: the text of each `show`, or a null for each removal. */
class RecordingStripBand(private val function: PopUpFunction) : PopUpBand {
    val asked = mutableListOf<String?>()
    val shown: List<String> get() = asked.filterNotNull()
    val withdrawals: Int get() = asked.count { it == null }

    override fun show(function: PopUpFunction, content: PopUpContent, onPress: PopUpPress?) {
        check(function == this.function) { "$function is not its own" }
        assertNull("an idle strip takes no presses", onPress)
        asked += content.text
    }

    override fun withdraw(function: PopUpFunction) {
        check(function == this.function) { "$function is not its own" }
        asked += null
    }

    override fun claimKeys(function: PopUpFunction, claim: KeyClaim?) = error("an idle strip claims no keys")
}
