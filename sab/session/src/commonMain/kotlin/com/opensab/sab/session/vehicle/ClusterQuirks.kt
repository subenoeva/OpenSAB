package com.opensab.sab.session.vehicle

/** What a cluster does that the protocol does not say. All of it is off until it has been seen on that series. */
data class ClusterQuirks(
    /** The cluster drops the band when a key is pressed, and ignores a repeat of the same text. */
    val repaintPopUpAfterPress: Boolean = false
) {
    companion object {
        /**
         * To add a series, one of those motorcycles has to show that the band goes away after a press, with
         * nothing written in between. `0536` is the CB650R, seen on the road.
         */
        private val bySeries = mapOf("0536" to ClusterQuirks(repaintPopUpAfterPress = true))

        fun of(seriesCode: String): ClusterQuirks = bySeries[seriesCode] ?: ClusterQuirks()
    }
}
