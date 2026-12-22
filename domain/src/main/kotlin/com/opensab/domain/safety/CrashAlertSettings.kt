package com.opensab.domain.safety

import kotlinx.serialization.Serializable

/** Impact G-force threshold presets for inertial crash detection. */
@Serializable
enum class CrashSensitivity(val impactThresholdG: Double) {
    LOW(6.0),
    NORMAL(4.5),
    HIGH(3.5),
}

/** Persistent user settings for active crash detection / community eCall. */
@Serializable
data class CrashAlertSettings(
    val enabled: Boolean = false,
    val emergencyContactName: String = "",
    val emergencyContactPhone: String = "",
    val countdownSeconds: Int = DEFAULT_COUNTDOWN_SECONDS,
    val sensitivity: CrashSensitivity = CrashSensitivity.NORMAL,
) {
    override fun toString(): String =
        "CrashAlertSettings(enabled=$enabled, hasPhone=${dialablePhone() != null}, sensitivity=$sensitivity)"

    fun normalizedCountdownSeconds(): Int =
        countdownSeconds.coerceIn(MIN_COUNTDOWN_SECONDS, MAX_COUNTDOWN_SECONDS)

    /**
     * The phone an SOS would go to, or null when there is nothing to dial. The one answer to whether
     * there is an emergency contact: what the settings say, what the test allows, what is watched for
     * and what is sent all come from here.
     *
     * It only counts digits. What is dialable depends on the country and the network, so anything that
     * could be a short or an international number is taken as the rider wrote it.
     */
    fun dialablePhone(): String? =
        emergencyContactPhone.trim().takeIf { phone -> phone.count(Char::isDigit) >= MIN_PHONE_DIGITS }

    companion object {
        /** The length of the shortest numbers in use, such as 112. */
        const val MIN_PHONE_DIGITS = 3
        const val MIN_COUNTDOWN_SECONDS = 15
        const val MAX_COUNTDOWN_SECONDS = 60
        const val DEFAULT_COUNTDOWN_SECONDS = 30
    }
}
