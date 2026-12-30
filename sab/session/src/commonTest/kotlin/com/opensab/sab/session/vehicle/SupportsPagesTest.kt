package com.opensab.sab.session.vehicle

import kotlin.test.Test
import kotlin.test.assertEquals

/** A cluster that declares nothing may still take pages; one that declares something else does not. */
class SupportsPagesTest {

    @Test
    fun onlyADeclarationWithoutPagesRulesThemOut() {
        val cases = mapOf(
            VehicleCapabilities() to true,
            VehicleCapabilities(declaredCapabilities = setOf(VehicleCapabilities.CAP_MYSTERY_BOX)) to true,
            VehicleCapabilities(declaredCapabilities = setOf(VehicleCapabilities.CAP_INDICATOR)) to false,
            VehicleCapabilities.Permissive to true
        )

        for ((capabilities, expected) in cases) assertEquals(expected, capabilities.supportsPages, "$capabilities")
    }
}
