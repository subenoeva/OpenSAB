package com.opensab.app.source.safety

import android.content.Context
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.opensab.app.di.SafetyModule
import com.opensab.cluster.safety.CrashAlertController
import com.opensab.cluster.safety.CrashDetectionParticipant
import com.opensab.domain.audio.NoCuePlayer
import com.opensab.domain.message.SmsSender
import com.opensab.domain.safety.AccelerometerSource
import com.opensab.domain.safety.CrashAlertSettings
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.SettingsRepository
import com.opensab.sab.session.CloseReason
import com.opensab.sab.session.SabSession
import com.opensab.sab.session.SessionOrigin
import com.opensab.sab.session.closeForTest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger

/** The wake lock of crash detection as Android sees it, with the screen off and the phone forced to doze. */
@RunWith(AndroidJUnit4::class)
class CrashWatchWakeLockTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val received = AtomicInteger()

    private val settings = object : SettingsRepository {
        override val settingsFlow = MutableStateFlow(
            AppSettings(safety = CrashAlertSettings(enabled = true, emergencyContactPhone = "000"))
        )

        override suspend fun getSettings() = settingsFlow.value
        override suspend fun updateSettings(transform: (AppSettings) -> AppSettings) = settingsFlow.update(transform)
        override suspend fun resetToDefaults() = error("not here")
    }

    private val controller = CrashAlertController(
        alertScope = scope,
        smsSender = object : SmsSender {
            override suspend fun send(recipientNumber: String, text: String) = true
        },
        cuePlayer = NoCuePlayer,
        currentSettings = { settings.settingsFlow.value.safety },
        clockMillis = android.os.SystemClock::elapsedRealtime,
    )

    private val sensor = AndroidAccelerometerSource(context)

    private val participant: CrashDetectionParticipant = SafetyModule.provideCrashDetectionParticipant(
        context = context,
        controller = controller,
        settingsRepository = settings,
        accelerometerSource = object : AccelerometerSource {
            override fun samples() = sensor.samples().onEach { received.incrementAndGet() }
            override fun describe() = sensor.describe()
        },
        applicationScope = scope,
    )

    /** The tests that come after need the screen on and unlocked. */
    @After
    fun wakeUp() {
        shell("cmd deviceidle unforce")
        shell("cmd battery reset")
        shell("input keyevent KEYCODE_WAKEUP")
        shell("wm dismiss-keyguard")
        scope.cancel()
    }

    @Test
    fun theProcessorIsHeldInDozeWhileThereIsSomethingToWatchForAndNoLonger() = runBlocking {
        assertFalse(isHeld())
        val session = connect()
        await("connected") { isHeld() }

        sleepAndDoze()
        assertTrue("held in doze: ${lock()}", isHeld() && "DISABLED" !in lock())
        val before = received.get()
        delay(3_000)
        assertTrue("samples with the screen off", received.get() - before > 100)

        enable(false)
        await("detection off") { !isHeld() }
        enable(true)
        await("detection on") { isHeld() }

        disconnect(session)
        await("disconnected") { !isHeld() }
        await("nothing awaited") { !participant.catchingUp.value }
    }

    private fun connect() = SabSession(
        id = 1,
        macAddress = "02:00:00:00:00:AB",
        origin = SessionOrigin.RECEIVER,
        parent = scope.coroutineContext,
        stallThreshold = null,
        onCloseRequested = { _, _ -> },
    ).also(participant::onSessionStarted)

    private suspend fun disconnect(session: SabSession) {
        participant.onSessionClosing(session)
        session.closeForTest(CloseReason.LINK_LOST)
    }

    private suspend fun enable(on: Boolean) =
        settings.updateSettings { it.copy(safety = it.safety.copy(enabled = on)) }

    private fun sleepAndDoze() {
        shell("input keyevent KEYCODE_SLEEP")
        shell("cmd battery unplug")
        shell("cmd deviceidle force-idle")
    }

    private suspend fun await(what: String, condition: () -> Boolean) {
        repeat(50) {
            if (condition()) return
            delay(100)
        }
        throw AssertionError("$what: ${lock()}")
    }

    private fun isHeld() = lock().isNotEmpty()

    /** The line of the lock among those held now, or empty. */
    private fun lock(): String = shell("dumpsys power").lineSequence()
        .dropWhile { !it.startsWith("Wake Locks:") }
        .takeWhile { it.isNotBlank() }
        .firstOrNull { "OpenSAB:CrashWatch" in it }
        .orEmpty()

    private fun shell(command: String): String {
        val output = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(output).bufferedReader().use { it.readText() }
    }
}
