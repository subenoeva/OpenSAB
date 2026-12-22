package com.opensab.app.ui.settings

import androidx.annotation.StringRes
import com.opensab.app.R
import com.opensab.domain.safety.SosProblem

/** The hub's line for crash detection. "On" is only for a detection that can reach somebody. */
@StringRes
internal fun safetySummary(enabled: Boolean, problems: List<SosProblem>): Int = when {
    !enabled -> R.string.settings_hub_safety_off
    else -> when (problems.firstOrNull()) {
        SosProblem.NO_CONTACT -> R.string.settings_hub_safety_no_contact
        SosProblem.SMS_NOT_ALLOWED -> R.string.settings_hub_safety_no_sms
        null -> R.string.settings_hub_safety_on
    }
}

@StringRes
internal fun SosProblem.descriptionRes(): Int = when (this) {
    SosProblem.NO_CONTACT -> R.string.settings_safety_problem_contact
    SosProblem.SMS_NOT_ALLOWED -> R.string.settings_safety_problem_sms
}

/** Why the safe test did not start. */
@StringRes
internal fun SosProblem.testRefusalRes(): Int = when (this) {
    SosProblem.NO_CONTACT -> R.string.settings_safety_test_no_contact
    SosProblem.SMS_NOT_ALLOWED -> R.string.settings_safety_test_no_sms
}
