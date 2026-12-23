package com.opensab.app.source.nav

import com.opensab.logging.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Where the texts of an installed app come from: Android in production. */
interface AppTextSource {

    /** Changes when the texts have to be read again; `null` if the app is not there. */
    fun edition(packageName: String): Any?

    /** Every language of the app, the phone's first. Slow, and it may throw. */
    fun read(packageName: String): List<Map<String, String>>
}

/**
 * The texts of each installed navigation app that its reader compares with, in every language the
 * app is translated to: the rider may have set it to another than the phone's.
 *
 * They are read away from the main thread, so the first notification finds none: [languages] is empty
 * until they are there, and stays so if they cannot be read.
 *
 * **Owner of [byPackage]**, touched only from the main thread, which is also where [scope] runs.
 */
class NavigationAppTexts(
    private val source: AppTextSource,
    private val scope: CoroutineScope,
    private val readOn: CoroutineDispatcher
) {
    private class Texts(val edition: Any) {
        var languages: List<Map<String, String>> = emptyList()
        var whenReady: (() -> Unit)? = null
        var ready = false
    }

    private val byPackage = mutableMapOf<String, Texts>()

    /** @param whenReady called once if they are still being read; only the last one asking is told. */
    fun languages(packageName: String, whenReady: () -> Unit): List<Map<String, String>> {
        val edition = try {
            source.edition(packageName)
        } catch (e: Exception) {
            Log.w(e, "%s texts: the app could not be asked for", packageName)
            null
        } ?: return emptyList()
        val texts = byPackage[packageName]?.takeIf { it.edition == edition }
            ?: Texts(edition).also {
                byPackage[packageName] = it
                read(packageName, it)
            }
        if (!texts.ready) texts.whenReady = whenReady
        return texts.languages
    }

    private fun read(packageName: String, texts: Texts) {
        scope.launch {
            val languages = try {
                withContext(readOn) { source.read(packageName) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(e, "%s texts could not be read, its turns will not be named", packageName)
                emptyList()
            }
            texts.languages = languages
            texts.ready = true
            val told = texts.whenReady
            texts.whenReady = null
            // Read again meanwhile, after an update of the app: that reading tells.
            if (byPackage[packageName] === texts && languages.isNotEmpty()) told?.invoke()
        }
    }
}
