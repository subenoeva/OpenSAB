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

/** Reads the strings its reader names from the resources of an installed navigation app. */
class AndroidAppTextSource(private val context: Context) : AppTextSource {

    private data class Edition(val version: Long, val phone: LocaleList)

    override fun edition(packageName: String): Any? = try {
        val version = PackageInfoCompat.getLongVersionCode(context.packageManager.getPackageInfo(packageName, 0))
        Edition(version, Resources.getSystem().configuration.locales)
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    override fun read(packageName: String): List<Map<String, String>> {
        val reader = NavigationReaders.readerFor(packageName)
        val names = reader?.stringNames.orEmpty() + setOfNotNull(reader?.stopButtonString)
        val app = context.createPackageContext(packageName, 0)
        val ids = names.mapNotNull { name ->
            @Suppress("DiscouragedApi")
            app.resources.getIdentifier(name, "string", packageName).takeIf { it != 0 }?.let { name to it }
        }
        if (ids.size < names.size) Log.w("%s texts: only %d of %d found", packageName, ids.size, names.size)
        val phone = Resources.getSystem().configuration.locales
        val translated = app.assets.locales.filter { it.isNotEmpty() }.map(Locale::forLanguageTag)
        return (List(phone.size()) { phone[it] } + translated).distinct().map { locale ->
            val configuration = Configuration(app.resources.configuration).apply { setLocales(LocaleList(locale)) }
            val resources = app.createConfigurationContext(configuration).resources
            ids.associate { (name, id) -> name to resources.getString(id) }
        }
    }
}
