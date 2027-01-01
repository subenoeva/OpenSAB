package com.opensab.app.source.text

import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import com.opensab.domain.settings.ClusterLanguage
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale

/**
 * The resources in the language of the cluster, which is the one of the app until the rider chooses
 * another. Ask for it every time and keep none: both languages can change during a ride.
 *
 * The `applicationContext` is kept and not the one handed in: this lives as long as the process
 * does, and holding an activity's context would pin that activity for the whole ride.
 */
class ClusterContext(context: Context, private val language: StateFlow<String?>) {

    private val appContext = context.applicationContext

    /** The last one made, as every line of every page asks for it. */
    @Volatile
    private var chosen: Pair<Locale, Context>? = null

    fun current(): Context = of(language.value)

    /** The one for [tag], a value of [ClusterLanguage.TAGS] or null for the one of the app. */
    fun of(tag: String?): Context {
        val locale = ClusterLanguage.localeOf(tag) ?: return appContext
        chosen?.let { (madeFor, context) -> if (madeFor == locale) return context }
        return appContext.speaking(locale).also { chosen = locale to it }
    }
}

/** This context with its resources in [locale], and nothing else changed for anybody. */
internal fun Context.speaking(locale: Locale): Context = speaking(listOf(locale))

/** The same with several, in the order they are to be looked in. With none, it stays as it is. */
internal fun Context.speaking(locales: List<Locale>): Context =
    if (locales.isEmpty()) this
    else createConfigurationContext(Configuration(resources.configuration).apply { setLocales(LocaleList(*locales.toTypedArray())) })
