package com.opensab.app.ui.settings

import com.opensab.app.R
import com.opensab.domain.safety.SosLocationGap
import com.opensab.domain.safety.SosProblem
import org.junit.Assert.assertEquals
import org.junit.Test

class SafetyDisplayTest {

    @Test
    fun onIsOnlySaidOfAnAlertThatCanReachSomebody() {
        assertEquals(R.string.settings_hub_safety_on, safetySummary(true, emptyList(), emptyList()))
        assertEquals(R.string.settings_hub_safety_no_sms, safetySummary(true, listOf(SosProblem.SMS_NOT_ALLOWED), emptyList()))
        assertEquals(R.string.settings_hub_safety_no_contact, safetySummary(true, SosProblem.entries, SosLocationGap.entries))
    }

    @Test
    fun offIsOffWhateverIsMissing() {
        assertEquals(R.string.settings_hub_safety_off, safetySummary(false, emptyList(), emptyList()))
        assertEquals(R.string.settings_hub_safety_off, safetySummary(false, SosProblem.entries, SosLocationGap.entries))
    }

    @Test
    fun onSaysWhenTheSmsWouldNotTellWhere() {
        assertEquals(R.string.settings_hub_safety_no_place, safetySummary(true, emptyList(), listOf(SosLocationGap.NOT_ALLOWED)))
        assertEquals(R.string.settings_hub_safety_no_place, safetySummary(true, emptyList(), listOf(SosLocationGap.TURNED_OFF, SosLocationGap.APPROXIMATE)))
        assertEquals(R.string.settings_hub_safety_rough_place, safetySummary(true, emptyList(), listOf(SosLocationGap.APPROXIMATE)))
    }
}
