package com.opensab.app.ui.settings

import androidx.annotation.ArrayRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import com.opensab.app.R
import com.opensab.app.source.text.speaking
import com.opensab.domain.settings.ClusterLanguage
import com.opensab.domain.settings.MessagePreviewMode
import com.opensab.domain.settings.NavigationStripMode
import com.opensab.domain.settings.SabModeWelcome
import com.opensab.domain.settings.TemperatureUnit
import com.opensab.domain.settings.ThemeMode
import com.opensab.domain.settings.VoiceVerbosity

@Composable
internal fun TemperatureUnit.localizedLabel(): String = when (this) {
    TemperatureUnit.CELSIUS -> stringResource(R.string.unit_celsius_label)
    TemperatureUnit.FAHRENHEIT -> stringResource(R.string.unit_fahrenheit_label)
}

@Composable
internal fun ThemeMode.localizedLabel(): String = when (this) {
    ThemeMode.SYSTEM -> stringResource(R.string.theme_system_label)
    ThemeMode.DARK -> stringResource(R.string.theme_dark_label)
    ThemeMode.LIGHT -> stringResource(R.string.theme_light_label)
}

@Composable
internal fun VoiceVerbosity.localizedLabel(): String = when (this) {
    VoiceVerbosity.NONE -> stringResource(R.string.settings_voice_verbosity_none_label)
    VoiceVerbosity.STANDARD -> stringResource(R.string.settings_voice_verbosity_standard_label)
    VoiceVerbosity.ADVANCED -> stringResource(R.string.settings_voice_verbosity_advanced_label)
}

@Composable
internal fun VoiceVerbosity.localizedDescription(): String = when (this) {
    VoiceVerbosity.NONE -> stringResource(R.string.settings_voice_verbosity_none_desc)
    VoiceVerbosity.STANDARD -> stringResource(R.string.settings_voice_verbosity_standard_desc)
    VoiceVerbosity.ADVANCED -> stringResource(R.string.settings_voice_verbosity_advanced_desc)
}

@Composable
internal fun NavigationStripMode.localizedLabel(): String = when (this) {
    NavigationStripMode.ALWAYS -> stringResource(R.string.settings_nav_strip_always)
    NavigationStripMode.WHEN_NEEDED -> stringResource(R.string.settings_nav_strip_when_needed)
    NavigationStripMode.OFF -> stringResource(R.string.settings_nav_strip_off)
}

@Composable
internal fun NavigationStripMode.localizedDescription(): String = when (this) {
    NavigationStripMode.ALWAYS -> stringResource(R.string.settings_nav_strip_always_desc)
    NavigationStripMode.WHEN_NEEDED -> stringResource(R.string.settings_nav_strip_when_needed_desc)
    NavigationStripMode.OFF -> stringResource(R.string.settings_nav_strip_off_desc)
}

@Composable
internal fun MessagePreviewMode.localizedLabel(): String = when (this) {
    MessagePreviewMode.OFF -> stringResource(R.string.settings_strip_message_off)
    MessagePreviewMode.SENDER -> stringResource(R.string.settings_strip_message_sender)
    MessagePreviewMode.SENDER_AND_TEXT -> stringResource(R.string.settings_strip_message_text)
}

@Composable
internal fun MessagePreviewMode.localizedDescription(): String = when (this) {
    MessagePreviewMode.OFF -> stringResource(R.string.settings_strip_message_off_desc)
    MessagePreviewMode.SENDER -> stringResource(R.string.settings_strip_message_sender_desc)
    MessagePreviewMode.SENDER_AND_TEXT -> stringResource(R.string.settings_strip_message_text_desc)
}

@Composable
internal fun SabModeWelcome.localizedLabel(): String = when (this) {
    SabModeWelcome.OFF -> stringResource(R.string.settings_welcome_off)
    SabModeWelcome.ON_TIMEOUT -> stringResource(R.string.settings_welcome_on_timeout)
    SabModeWelcome.BEFORE_REQUEST -> stringResource(R.string.settings_welcome_before_request)
}

@Composable
internal fun SabModeWelcome.localizedDescription(): String = when (this) {
    SabModeWelcome.OFF -> stringResource(R.string.settings_welcome_off_desc)
    SabModeWelcome.ON_TIMEOUT -> stringResource(R.string.settings_welcome_on_timeout_desc)
    SabModeWelcome.BEFORE_REQUEST -> stringResource(R.string.settings_welcome_before_request_desc)
}

/** Each language by its own name, and anything that is not one of them as what it does: follow the app. */
@Composable
internal fun clusterLanguageLabel(tag: String?): String =
    if (tag in ClusterLanguage.TAGS) ClusterLanguage.nameOf(tag.orEmpty())
    else stringResource(R.string.settings_cluster_language_app)

/** The strings of [id] as the cluster offers them, which may not be the language of this screen. */
@Composable
internal fun clusterStringArray(@ArrayRes id: Int, tag: String?): List<String> {
    val here = stringArrayResource(id).toList()
    val locale = ClusterLanguage.localeOf(tag) ?: return here
    val context = LocalContext.current
    return remember(context, locale, id) { context.speaking(locale).resources.getStringArray(id).toList() }
}
