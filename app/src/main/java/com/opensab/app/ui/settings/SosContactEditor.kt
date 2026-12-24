package com.opensab.app.ui.settings

import com.opensab.domain.safety.CrashAlertSettings
import com.opensab.domain.settings.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration.Companion.seconds

/** Whom an SOS goes to, as it is being written. */
data class SosContact(val name: String = "", val phone: String = "") {
    override fun toString(): String = "SosContact(<redacted>)"
}

internal fun CrashAlertSettings.contact() = SosContact(emergencyContactName, emergencyContactPhone)

/**
 * Owns the emergency contact while it is written, so that what is saved is what is on screen.
 *
 * What the rider types counts at once and the settings catch up: each save takes the last of it, however
 * long the one before took, and one that fails is tried again. It lives as long as the app, so leaving the
 * screen loses nothing.
 *
 * The settings are only listened to again once everything typed is in them, and from the start: what the
 * earlier listening still had on its way may be older than what was typed.
 */
@Singleton
class SosContactEditor @Inject constructor(
    private val settings: SettingsRepository,
    private val scope: CoroutineScope,
) {
    private val lock = Any()

    /** Typed and not saved yet. Like the two below, only touched with [lock]. */
    private var waiting: SosContact? = null
    private var isSaving = false
    private val listening = MutableStateFlow(0)

    private val _contact = MutableStateFlow<SosContact?>(null)

    /** Null until the settings have been read: before that there is nothing to edit. */
    val contact: StateFlow<SosContact?> = _contact.asStateFlow()

    init {
        scope.launch {
            listening.collectLatest { turn ->
                settings.settingsFlow.collect { saved ->
                    synchronized(lock) {
                        if (waiting == null && listening.value == turn) _contact.value = saved.safety.contact()
                    }
                }
            }
        }
    }

    /** [contact] has the change when this returns. */
    fun edit(change: (SosContact) -> SosContact) = synchronized(lock) {
        val typed = change(_contact.value ?: return@synchronized)
        _contact.value = typed
        waiting = typed
        if (!isSaving) {
            isSaving = true
            scope.launch { save() }
        }
    }

    private suspend fun save() {
        while (true) {
            val typed = synchronized(lock) { waiting.also { if (it == null) isSaving = false } } ?: return
            try {
                settings.updateSettings {
                    it.copy(safety = it.safety.copy(emergencyContactName = typed.name, emergencyContactPhone = typed.phone))
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (failure: Exception) {
                Timber.e("The emergency contact was not saved, trying again: %s", failure.javaClass.simpleName)
                delay(RETRY)
                continue
            }
            synchronized(lock) {
                if (waiting === typed) {
                    waiting = null
                    listening.value++
                }
            }
        }
    }

    private companion object {
        val RETRY = 2.seconds
    }
}
