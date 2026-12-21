package com.opensab.domain.safety

/** What would keep a real crash alert from reaching anybody. */
enum class SosProblem { NO_CONTACT, SMS_NOT_ALLOWED }

/** In the order the rider should fix them. Empty means that an SOS can leave. */
fun CrashAlertSettings.sosProblems(smsAllowed: Boolean): List<SosProblem> = buildList {
    if (emergencyContactPhone.isBlank()) add(SosProblem.NO_CONTACT)
    if (!smsAllowed) add(SosProblem.SMS_NOT_ALLOWED)
}
