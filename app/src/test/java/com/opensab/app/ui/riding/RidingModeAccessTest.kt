package com.opensab.app.ui.riding

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Turning the switch on for everyone changes the first of these, and nothing else. */
class RidingModeAccessTest {

    @Test
    fun aReleaseDoesNotOfferRidingModeYet() = assertFalse(RidingModeAccess.isOffered(debugBuild = false))

    @Test
    fun aDebugBuildDoes() = assertTrue(RidingModeAccess.isOffered(debugBuild = true))
}
