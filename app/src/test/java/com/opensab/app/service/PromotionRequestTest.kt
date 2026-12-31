package com.opensab.app.service

import org.junit.Assert.assertEquals
import org.junit.Test

class PromotionRequestTest {

    /** A PROMOTE that created the service has no session under it and must not keep it alive. */
    @Test
    fun aPromoteWithNoServiceInTheForegroundStopsInsteadOfOpeningAnything() {
        assertEquals(PromotionRequest.StopSelf, PromotionRequest.of(grantedType = null))
    }

    @Test
    fun aPromoteOverAServiceInTheForegroundRepeatsIt() {
        assertEquals(PromotionRequest.EnterForeground, PromotionRequest.of(grantedType = 0x10))
    }
}
