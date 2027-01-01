package com.opensab.domain.settings

import java.util.Locale

/*
 * Each language follows the one before until the rider chooses another: the system, the app, the
 * cluster and the voice. Null is always "whatever comes before".
 */

/** [chosen] as Android has it, region included. Null follows the system. */
fun resolveAppLanguage(chosen: String?): String? =
    chosen?.takeIf { it.isNotBlank() }
        ?.let { Locale.forLanguageTag(it).language }
        ?.takeIf { it in ClusterLanguage.TAGS }

/** Null is the language of the app. */
fun resolveClusterLanguage(settings: AppSettings): String? =
    settings.clusterLanguageTag?.takeIf { it in ClusterLanguage.TAGS }

/** Null is the language of the app, once neither the voice nor the cluster has one of its own. */
fun resolveVoiceLanguage(settings: AppSettings): String? =
    settings.voiceLanguageTag?.takeIf { it in ClusterLanguage.TAGS } ?: resolveClusterLanguage(settings)

/** What the AI writes a ride in. [appLanguage] is read only when nothing was chosen. */
fun resolveRideTextLanguage(settings: AppSettings, appLanguage: () -> String): String =
    resolveVoiceLanguage(settings) ?: appLanguage().ifBlank { "en" }
