package com.opensab.sab.session.vehicle

/** What a cluster does that the protocol does not say. All of it is off until it has been seen on that series. */
data class ClusterQuirks(
    /** The cluster drops the band when a key is pressed, and ignores a repeat of the same text. */
    val repaintPopUpAfterPress: Boolean = false
) {
    companion object {
        /**
         * Empty, and on purpose. To add a series, the cluster lab has to show on one of those motorcycles that
         * the band goes away after a press, with nothing written in between.
         */
        private val bySeries = emptyMap<String, ClusterQuirks>()

        fun of(seriesCode: String): ClusterQuirks = bySeries[seriesCode] ?: ClusterQuirks()
    }
}
