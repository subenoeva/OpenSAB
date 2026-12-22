package com.opensab.app.ui.settings

import com.opensab.app.R
import com.opensab.domain.safety.SosProblem
import org.junit.Assert.assertEquals
import org.junit.Test

class SafetyDisplayTest {

    @Test
    fun onIsOnlySaidOfAnAlertThatCanReachSomebody() {
        assertEquals(R.string.settings_hub_safety_on, safetySummary(true, emptyList()))
        assertEquals(R.string.settings_hub_safety_no_sms, safetySummary(true, listOf(SosProblem.SMS_NOT_ALLOWED)))
        assertEquals(R.string.settings_hub_safety_no_contact, safetySummary(true, SosProblem.entries))
    }

    @Test
    fun offIsOffWhateverIsMissing() {
        assertEquals(R.string.settings_hub_safety_off, safetySummary(false, emptyList()))
        assertEquals(R.string.settings_hub_safety_off, safetySummary(false, SosProblem.entries))
    }
}
