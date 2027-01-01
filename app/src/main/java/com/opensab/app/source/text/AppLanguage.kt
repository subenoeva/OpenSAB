package com.opensab.app.source.text

import android.app.LocaleManager
import android.content.Context
import android.os.Build
import android.os.LocaleList
import com.opensab.domain.settings.ClusterLanguage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.Locale

/**
 * [chosen] as Android has it, null for the system's. [locales] are those of the resources and [spoken]
 * is the default of the process, region included. Read together, so they always match.
 */
data class AppLanguageState(
    val isSelectable: Boolean,
    val chosen: String?,
    val locales: List<Locale>,
    val spoken: Locale,
) {
    /** Empty on a phone with no locales at all, which must not keep the app from starting. */
    val effective: String get() = locales.firstOrNull()?.toLanguageTag().orEmpty()
}

/** The language of the app. Android keeps it, and the rider can change it from outside too. */
interface AppLanguage {
    val state: StateFlow<AppLanguageState>

    /** One of [ClusterLanguage.TAGS], or null for the one of the system. */
    fun choose(tag: String?)

    /** Android may have changed it from outside. */
    fun refresh()
}

/** Before Android 13 there is no language for one app alone, so it is the phone's and cannot be chosen. */
class AndroidAppLanguage(context: Context) : AppLanguage {

    private val appContext = context.applicationContext
    private val current = MutableStateFlow(read())
    override val state: StateFlow<AppLanguageState> = current.asStateFlow()

    /** The words change later, all at once, when the new configuration arrives and [refresh] reads it. */
    override fun choose(tag: String?) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || tag == chosen()) return
        appContext.getSystemService(LocaleManager::class.java).applicationLocales =
            if (tag == null) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(tag)
        current.update { it.copy(chosen = tag) }
    }

    override fun refresh() {
        current.value = read()
    }

    private fun read(): AppLanguageState {
        val locales = appContext.resources.configuration.locales
        return AppLanguageState(
            isSelectable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU,
            chosen = chosen(),
            locales = List(locales.size()) { locales[it] },
            spoken = Locale.getDefault(),
        )
    }

    private fun chosen(): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        val locales = appContext.getSystemService(LocaleManager::class.java).applicationLocales
        return if (locales.isEmpty) null else locales[0].toLanguageTag()
    }
}
