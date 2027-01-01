package com.opensab.ios

import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.rootMenuRows
import com.opensab.domain.settings.visibleEntries
import kotlin.test.Test
import kotlin.test.assertEquals

/** Detect new default entries without putting the JVM domain into the Apple framework. */
class PreviewMenuParityTest {
    @Test
    fun previewMatchesTheVisibleMenuOnFirstLaunch() {
        val expected = AppSettings().rootMenuRows().visibleEntries().map { it.name }
        assertEquals(expected, PreviewEntry.entries.map { it.name })
    }
}
