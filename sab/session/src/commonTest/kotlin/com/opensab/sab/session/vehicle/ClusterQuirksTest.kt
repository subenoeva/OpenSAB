package com.opensab.sab.session.vehicle

import kotlin.test.Test
import kotlin.test.assertEquals

class ClusterQuirksTest {

    @Test
    fun noSeriesHasOneYet() {
        for (series in listOf("0536", "044F", "FFFF")) assertEquals(ClusterQuirks(), ClusterQuirks.of(series), series)
    }
}
