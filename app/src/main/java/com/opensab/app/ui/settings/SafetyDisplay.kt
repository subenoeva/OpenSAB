package com.opensab.app.ui.settings

import androidx.annotation.StringRes
import com.opensab.app.R
import com.opensab.domain.safety.SosLocationGap
import com.opensab.domain.safety.SosProblem

/**
 * The hub's line for crash detection. "On" is only for a detection that can reach somebody, and it says
 * so when nobody would know where: a [gaps] never hides one of [problems].
 */
@StringRes
internal fun safetySummary(enabled: Boolean, problems: List<SosProblem>, gaps: List<SosLocationGap>): Int = when {
    !enabled -> R.string.settings_hub_safety_off
    else -> when (problems.firstOrNull()) {
        SosProblem.NO_CONTACT -> R.string.settings_hub_safety_no_contact
        SosProblem.SMS_NOT_ALLOWED -> R.string.settings_hub_safety_no_sms
        null -> when (gaps.firstOrNull()) {
            SosLocationGap.NOT_ALLOWED, SosLocationGap.TURNED_OFF -> R.string.settings_hub_safety_no_place
            SosLocationGap.APPROXIMATE -> R.string.settings_hub_safety_rough_place
            null -> R.string.settings_hub_safety_on
        }
    }
}

@StringRes
internal fun SosProblem.descriptionRes(): Int = when (this) {
    SosProblem.NO_CONTACT -> R.string.settings_safety_problem_contact
    SosProblem.SMS_NOT_ALLOWED -> R.string.settings_safety_problem_sms
}

@StringRes
internal fun SosLocationGap.titleRes(): Int = when (this) {
    SosLocationGap.NOT_ALLOWED, SosLocationGap.TURNED_OFF -> R.string.settings_safety_no_place_title
    SosLocationGap.APPROXIMATE -> R.string.settings_safety_rough_place_title
}

@StringRes
internal fun SosLocationGap.descriptionRes(): Int = when (this) {
    SosLocationGap.NOT_ALLOWED -> R.string.settings_safety_location_denied
    SosLocationGap.TURNED_OFF -> R.string.settings_safety_location_off
    SosLocationGap.APPROXIMATE -> R.string.settings_safety_location_approximate
}

/** Why the safe test did not start. */
@StringRes
internal fun SosProblem.testRefusalRes(): Int = when (this) {
    SosProblem.NO_CONTACT -> R.string.settings_safety_test_no_contact
    SosProblem.SMS_NOT_ALLOWED -> R.string.settings_safety_test_no_sms
}
