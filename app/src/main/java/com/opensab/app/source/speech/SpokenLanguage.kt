package com.opensab.app.source.speech

import android.content.Context
import com.opensab.app.source.text.AppLanguageState
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.ClusterLanguage
import com.opensab.domain.settings.resolveVoiceLanguage
import java.util.Locale

/** What the voice speaks: the [locale] of the engine and the [context] its words come from, always together. */
class SpokenLanguage(val locale: Locale, val context: Context)

/** The voice to ask the engine for. With nothing chosen it is the one of the app, region included. */
internal fun voiceLocale(settings: AppSettings, app: AppLanguageState): Locale =
    ClusterLanguage.localeOf(resolveVoiceLanguage(settings)) ?: app.spoken

/** The languages to look for the words in, in order. */
internal fun wordLocales(settings: AppSettings, app: AppLanguageState): List<Locale> =
    ClusterLanguage.localeOf(resolveVoiceLanguage(settings))?.let(::listOf) ?: app.locales
