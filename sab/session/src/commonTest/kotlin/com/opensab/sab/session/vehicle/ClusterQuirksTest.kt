package com.opensab.sab.session.vehicle

import kotlin.test.Test
import kotlin.test.assertEquals

class ClusterQuirksTest {

    @Test
    fun theCb650rDropsTheBandOnAPress() {
        assertEquals(ClusterQuirks(repaintPopUpAfterPress = true), ClusterQuirks.of("0536"))
    }

    @Test
    fun aSeriesNobodyHasSeenDoItHasNone() {
        for (series in listOf("044F", "FFFF", "")) assertEquals(ClusterQuirks(), ClusterQuirks.of(series), series)
    }
}
