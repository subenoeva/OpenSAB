package com.opensab.app.source.nav

import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.content.res.Resources
import android.os.LocaleList
import androidx.core.content.pm.PackageInfoCompat
import com.opensab.domain.nav.NavigationReaders
import com.opensab.logging.Log
import java.util.Locale

/**
 * The texts of each installed navigation app that its reader compares with, in every language the
 * app is translated to: the rider may have set it to another than the phone's.
 *
 * **Owner of the text tables**: a language is read the first time it is asked for, and all of them
 * again when the app's version or the phone's languages change. Called only from the notification
 * listener's main thread.
 */
class NavigationAppTexts(private val context: Context) {

    private class Texts(val version: Long, val phone: LocaleList, val languages: Sequence<Map<String, String>>)

    private val byPackage = mutableMapOf<String, Texts>()

    fun languages(packageName: String): Sequence<Map<String, String>> {
        val names = NavigationReaders.readerFor(packageName)?.stringNames.orEmpty()
        if (names.isEmpty()) return emptySequence()
        return try {
            val version = PackageInfoCompat.getLongVersionCode(context.packageManager.getPackageInfo(packageName, 0))
            val phone = Resources.getSystem().configuration.locales
            val known = byPackage[packageName]?.takeIf { it.version == version && it.phone == phone }
                ?: Texts(version, phone, read(packageName, names, phone)).also { byPackage[packageName] = it }
            known.languages
        } catch (_: PackageManager.NameNotFoundException) {
            byPackage.remove(packageName)
            emptySequence()
        }
    }

    private fun read(packageName: String, names: Set<String>, phone: LocaleList): Sequence<Map<String, String>> {
        val app = context.createPackageContext(packageName, 0)
        val ids = names.mapNotNull { name ->
            @Suppress("DiscouragedApi")
            app.resources.getIdentifier(name, "string", packageName).takeIf { it != 0 }?.let { name to it }
        }
        if (ids.size < names.size) Log.w("%s texts: only %d of %d found", packageName, ids.size, names.size)
        val translated = app.assets.locales.filter { it.isNotEmpty() }.map(Locale::forLanguageTag)
        val locales = (List(phone.size()) { phone[it] } + translated).distinct()
        return locales.asSequence().map { locale ->
            val configuration = Configuration(app.resources.configuration).apply { setLocales(LocaleList(locale)) }
            val resources = app.createConfigurationContext(configuration).resources
            ids.associate { (name, id) -> name to resources.getString(id) }
        }.remembered()
    }
}

/** This sequence worked out once, as far as anyone has read it. Not thread-safe. */
internal fun <T> Sequence<T>.remembered(): Sequence<T> {
    val source = iterator()
    val known = mutableListOf<T>()
    return Sequence {
        object : Iterator<T> {
            private var next = 0
            override fun hasNext(): Boolean = next < known.size || source.hasNext()
            override fun next(): T {
                if (next == known.size) known += source.next()
                return known[next++]
            }
        }
    }
}
