package com.opensab.app.ui.setup

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Directions
import androidx.compose.material.icons.filled.HealthAndSafety
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Route
import androidx.compose.ui.graphics.vector.ImageVector
import com.opensab.app.R
import com.opensab.app.ui.permissions.PermissionId

internal val SetupStep.icon: ImageVector
    get() = when (this) {
        SetupStep.CONNECTION -> Icons.Default.Bluetooth
        SetupStep.PHONE -> Icons.Default.PhoneAndroid
        SetupStep.MUSIC -> Icons.Default.MusicNote
        SetupStep.NAVIGATION -> Icons.Default.Directions
        SetupStep.CALLS -> Icons.Default.Call
        SetupStep.RIDES -> Icons.Default.Route
        SetupStep.CRASH -> Icons.Default.HealthAndSafety
    }

@get:StringRes
internal val SetupStep.shortName: Int
    get() = when (this) {
        SetupStep.CONNECTION -> R.string.setup_name_connection
        SetupStep.PHONE -> R.string.setup_name_phone
        SetupStep.MUSIC -> R.string.setup_name_music
        SetupStep.NAVIGATION -> R.string.setup_name_navigation
        SetupStep.CALLS -> R.string.setup_name_calls
        SetupStep.RIDES -> R.string.setup_name_rides
        SetupStep.CRASH -> R.string.setup_name_crash
    }

@get:StringRes
internal val SetupStep.question: Int
    get() = when (this) {
        SetupStep.CONNECTION -> R.string.setup_question_connection
        SetupStep.PHONE -> R.string.setup_question_phone
        SetupStep.MUSIC -> R.string.setup_question_music
        SetupStep.NAVIGATION -> R.string.setup_question_navigation
        SetupStep.CALLS -> R.string.setup_question_calls
        SetupStep.RIDES -> R.string.setup_question_rides
        SetupStep.CRASH -> R.string.setup_question_crash
    }

@get:StringRes
internal val SetupStep.explanation: Int?
    get() = when (this) {
        SetupStep.CONNECTION -> R.string.setup_explanation_connection
        SetupStep.RIDES -> R.string.setup_explanation_rides
        SetupStep.CRASH -> R.string.setup_explanation_crash
        SetupStep.PHONE, SetupStep.MUSIC, SetupStep.NAVIGATION, SetupStep.CALLS -> null
    }

@get:StringRes
internal val SetupAsk.title: Int
    get() = when (this) {
        SetupAsk.BLUETOOTH -> R.string.setup_ask_bluetooth
        SetupAsk.STATUS -> R.string.setup_ask_status
        SetupAsk.BATTERY -> R.string.setup_ask_battery
        SetupAsk.MUSIC_ACCESS, SetupAsk.CALLS_ACCESS -> R.string.setup_ask_access
        SetupAsk.MUSIC_START -> R.string.setup_ask_music_start
        SetupAsk.ANSWERING -> R.string.setup_ask_answering
        SetupAsk.CALLING -> R.string.setup_ask_calling
        SetupAsk.DICTATION -> R.string.setup_ask_dictation
        SetupAsk.RIDES -> R.string.setup_ask_rides
        SetupAsk.SOS -> R.string.setup_ask_sos
        SetupAsk.SOS_PLACE -> R.string.setup_ask_sos_place
    }

@get:StringRes
internal val SetupAsk.reason: Int
    get() = when (this) {
        SetupAsk.BLUETOOTH -> R.string.setup_reason_bluetooth
        SetupAsk.STATUS -> R.string.setup_reason_status
        SetupAsk.BATTERY -> R.string.setup_reason_battery
        SetupAsk.MUSIC_START -> R.string.setup_reason_music_start
        SetupAsk.ANSWERING -> R.string.setup_reason_answering
        SetupAsk.CALLING -> R.string.setup_reason_calling
        SetupAsk.DICTATION -> R.string.setup_reason_dictation
        SetupAsk.RIDES -> R.string.setup_reason_rides
        SetupAsk.SOS -> R.string.setup_reason_sos
        SetupAsk.SOS_PLACE -> R.string.setup_reason_sos_place
        SetupAsk.MUSIC_ACCESS -> R.string.setup_reason_access_all
        SetupAsk.CALLS_ACCESS -> R.string.setup_reason_access_calls
    }

/** What the button does, said by itself: a screen reader may land on it without the row. */
@get:StringRes
internal val SetupAsk.action: Int
    get() = when (this) {
        SetupAsk.BLUETOOTH -> R.string.setup_allow_bluetooth
        SetupAsk.STATUS -> R.string.setup_allow_status
        SetupAsk.BATTERY -> R.string.setup_allow_battery
        SetupAsk.MUSIC_ACCESS, SetupAsk.CALLS_ACCESS -> R.string.setup_allow_access
        SetupAsk.MUSIC_START -> R.string.setup_allow_music_start
        SetupAsk.ANSWERING -> R.string.setup_allow_answering
        SetupAsk.CALLING -> R.string.setup_allow_calling
        SetupAsk.DICTATION -> R.string.setup_allow_dictation
        SetupAsk.SOS -> R.string.setup_allow_sos
        SetupAsk.RIDES, SetupAsk.SOS_PLACE -> R.string.setup_allow_location
    }

@get:StringRes
private val SetupAsk.cost: Int
    get() = when (this) {
        SetupAsk.BLUETOOTH -> R.string.setup_cost_bluetooth
        SetupAsk.STATUS -> R.string.setup_cost_status
        SetupAsk.BATTERY -> R.string.setup_cost_battery
        SetupAsk.MUSIC_ACCESS, SetupAsk.CALLS_ACCESS -> R.string.setup_cost_access
        SetupAsk.MUSIC_START -> R.string.setup_cost_music_start
        SetupAsk.ANSWERING -> R.string.setup_cost_answering
        SetupAsk.CALLING -> R.string.setup_cost_calling
        SetupAsk.DICTATION -> R.string.setup_cost_dictation
        SetupAsk.RIDES -> R.string.setup_cost_rides
        SetupAsk.SOS -> R.string.setup_cost_sos
        SetupAsk.SOS_PLACE -> R.string.setup_cost_sos_place
    }

/** What is lost while it stays refused: the line of the step and of the summary. */
@StringRes
internal fun SetupState.costOf(ask: SetupAsk): Int = when {
    ask == SetupAsk.RIDES && hasForecast -> R.string.setup_cost_rides_rough
    PermissionId.NOTIFICATION_ACCESS in ask.permissions && hasOnlyNamelessCalls -> R.string.setup_only_nameless_calls
    ask == SetupAsk.BATTERY && saved.safety.enabled -> R.string.settings_safety_battery_title
    else -> ask.cost
}

/** What the location there is now gives, for the summary. */
@get:StringRes
internal val SetupState.ridesSummary: Int
    get() = when {
        isGranted(SetupAsk.RIDES) -> R.string.setup_sum_rides
        hasForecast -> R.string.setup_sum_rides_rough
        else -> R.string.setup_sum_rides_none
    }
