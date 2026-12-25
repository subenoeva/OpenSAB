package com.opensab.domain.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ClusterLanguageTest {

    @Test
    fun untouchedItFollowsTheApp() {
        assertNull(AppSettings().clusterLanguageTag)
        assertNull(ClusterLanguage.localeOf(AppSettings().clusterLanguageTag))
    }

    @Test
    fun everyLanguageOfferedIsItsOwnLocale() {
        for (tag in ClusterLanguage.TAGS) assertEquals(tag, ClusterLanguage.localeOf(tag)?.toLanguageTag())
    }

    /** From a later version, or a backup edited by hand: no words for it, so it is as if nobody had chosen. */
    @Test
    fun aLanguageTheClusterDoesNotSpeakFollowsTheApp() {
        for (tag in listOf("ja", "", "not a tag", "IT")) assertNull(tag, ClusterLanguage.localeOf(tag))
    }

    @Test
    fun eachIsNamedInItself() {
        assertEquals(
            listOf("English", "Español", "Deutsch", "Français", "Italiano", "Português"),
            ClusterLanguage.TAGS.map(ClusterLanguage::nameOf),
        )
    }
}
