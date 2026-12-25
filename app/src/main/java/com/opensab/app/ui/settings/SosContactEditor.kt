package com.opensab.app.ui.settings

import com.opensab.domain.safety.CrashAlertSettings
import com.opensab.domain.settings.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Whom an SOS goes to, as it is on screen. [isPhoneLate] is when an SOS would still use another number. */
data class SosContact(
    val name: String = "",
    val phone: String = "",
    val isNameLate: Boolean = false,
    val isPhoneLate: Boolean = false,
) {
    override fun toString(): String = "SosContact(<redacted>)"
}

internal fun CrashAlertSettings.contact() = SosContact(emergencyContactName, emergencyContactPhone)

/**
 * Owns the emergency contact while it is written, so that what is saved is what is on screen, or the screen
 * says that it is not yet. It lives as long as the app: leaving the screen loses nothing.
 *
 * What is typed counts at once and goes over what is saved, each field on its own: a save only writes the
 * fields that were typed in, over whatever the settings have by then.
 */
@Singleton
class SosContactEditor @Inject constructor(
    private val settings: SettingsRepository,
    private val scope: CoroutineScope,
) {
    /** Told apart by identity: the same text typed again is another edit. */
    private class Edit(val text: String)
    private data class Typed(val name: Edit? = null, val phone: Edit? = null)

    /** Guards every change of what follows. */
    private val lock = Any()
    private var saved: SosContact? = null
    private val typed = MutableStateFlow(NOTHING)
    private var isLate = false
    private var lateTimer: Job? = null

    /** Moves with each save. What an earlier listening still has on its way may be older than the save. */
    private val listening = MutableStateFlow(0)

    private val _contact = MutableStateFlow<SosContact?>(null)

    /** Null until the settings have been read: before that there is nothing to edit. */
    val contact: StateFlow<SosContact?> = _contact.asStateFlow()

    init {
        scope.launch { listening.collectLatest(::listen) }
        scope.launch { keepSaving() }
    }

    /** [contact] has it when this returns. */
    fun editName(text: String) = edit { it.copy(name = Edit(text)) }

    /** [contact] has it when this returns. */
    fun editPhone(text: String) = edit { it.copy(phone = Edit(text)) }

    /**
     * Something else replaces the contact, and wins over what was typed before. To be called from inside the
     * write that does it, so that what is typed later wins over that.
     */
    fun discard() = synchronized(lock) { waitFor(NOTHING) }

    private fun edit(change: (Typed) -> Typed) = synchronized(lock) {
        if (saved != null) waitFor(change(typed.value))
    }

    /** Caller holds [lock]. */
    private fun waitFor(next: Typed) {
        if (next == NOTHING) {
            lateTimer?.cancel()
            isLate = false
        } else if (typed.value == NOTHING) {
            lateTimer = scope.launch {
                delay(LATE)
                synchronized(lock) { if (isActive) tellLate() }
            }
        }
        typed.value = next
        show()
    }

    /** Caller holds [lock]. */
    private fun tellLate() {
        isLate = typed.value != NOTHING
        show()
    }

    /** Caller holds [lock]. */
    private fun show() {
        val (name, phone) = typed.value
        _contact.value = saved?.let {
            SosContact(name?.text ?: it.name, phone?.text ?: it.phone, isLate && name != null, isLate && phone != null)
        }
    }

    private suspend fun listen(turn: Int) {
        var wait = FIRST_WAIT
        while (true) {
            try {
                settings.settingsFlow.collect { now ->
                    wait = FIRST_WAIT
                    synchronized(lock) {
                        if (listening.value == turn) {
                            saved = now.safety.contact()
                            show()
                        }
                    }
                }
                return
            } catch (failure: Exception) {
                currentCoroutineContext().ensureActive()
                Timber.e("The emergency contact was not read, trying again: %s", failure.javaClass.simpleName)
                delay(wait)
                wait = wait.longer()
            }
        }
    }

    private suspend fun keepSaving() {
        var wait = FIRST_WAIT
        while (true) {
            val now = typed.first { it != NOTHING }
            // Something typed meanwhile is worth another try at once.
            val isOver = save() || withTimeoutOrNull(wait) { typed.first { it != now } } != null
            wait = if (isOver) FIRST_WAIT else wait.longer()
        }
    }

    private suspend fun save(): Boolean = try {
        var written = NOTHING
        var result = SosContact()
        settings.updateSettings {
            written = typed.value
            val safety = it.safety.copy(
                emergencyContactName = written.name?.text ?: it.safety.emergencyContactName,
                emergencyContactPhone = written.phone?.text ?: it.safety.emergencyContactPhone,
            )
            result = safety.contact()
            it.copy(safety = safety)
        }
        synchronized(lock) {
            saved = result
            listening.value++
            val (name, phone) = typed.value
            waitFor(Typed(name.takeIf { it !== written.name }, phone.takeIf { it !== written.phone }))
        }
        true
    } catch (failure: Exception) {
        // Only the end of the app is a reason to stop: a write that was cancelled alone is one that failed.
        currentCoroutineContext().ensureActive()
        Timber.e("The emergency contact was not saved, trying again: %s", failure.javaClass.simpleName)
        synchronized(lock) { tellLate() }
        false
    }

    private fun Duration.longer(): Duration = (this * 2).coerceAtMost(LONGEST_WAIT)

    private companion object {
        val NOTHING = Typed()
        val LATE = 1.seconds
        val FIRST_WAIT = 1.seconds
        val LONGEST_WAIT = 30.seconds
    }
}
