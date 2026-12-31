package com.opensab.app.service

import com.opensab.cluster.safety.CrashAlertState
import com.opensab.cluster.safety.CrashEmergency
import com.opensab.cluster.safety.RenewedWakeLock
import com.opensab.sab.session.ConnectionStep
import com.opensab.sab.session.LinkOpener
import com.opensab.sab.session.ReconnectPolicy
import com.opensab.sab.session.SabSession
import com.opensab.sab.session.SabSessionController
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.SessionCommand
import com.opensab.sab.session.SessionOrigin
import com.opensab.sab.session.SessionPipeline
import com.opensab.sab.session.VehiclePresence
import com.opensab.sab.session.ble.DeviceBonder
import com.opensab.sab.session.ble.GattTransport
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** The controller goes on while the main thread is busy, so its idles can pile up before anybody reads one. */
@OptIn(ExperimentalCoroutinesApi::class)
class SlowIdleTest {

    private val mac = "02:00:00:00:00:AB"

    private object NeverPairs : DeviceBonder {
        override suspend fun ensureBonded(macAddress: String): Result<Unit> = awaitCancellation()
    }

    private object NeverOpens : SessionPipeline {
        override suspend fun open(
            session: SabSession,
            transport: GattTransport,
            report: (ConnectionStep) -> Unit
        ): SabSessionState.Connected = error("Nothing links here")

        override fun announceOpened(session: SabSession) = Unit

        override fun announceClosing(session: SabSession) = Unit
    }

    @Test
    fun aRefusedStartStopsTheServiceAndLetsThePhoneSleep() = runTest {
        var held = 0
        val stops = mutableListOf<Int>()
        val foreground = SessionForeground()
        val awake = SessionAwake(
            RenewedWakeLock(SessionAwake.SLICE.inWholeMilliseconds, { 0 }, { held++; AutoCloseable { held-- } }),
            backgroundScope
        )
        val controller = SabSessionController(
            NeverPairs, LinkOpener { error("Nothing links here") }, NeverOpens, emptyList(),
            UnconfinedTestDispatcher(testScheduler), stallThreshold = null, ReconnectPolicy.NONE,
            VehiclePresence { MutableStateFlow(true) }, alertOngoing = { false }
        )
        val emergency = CrashEmergency(MutableStateFlow(CrashAlertState.Idle), MutableStateFlow(false))
        // As the service mounts them. Nothing here runs until the test lets it.
        backgroundScope.launch { controller.state.collect(awake::onState) }
        backgroundScope.launch { controller.idle.collect(awake::onIdle) }
        backgroundScope.launch { stopWhenIdle(controller.idle, emergency, foreground, onHeld = {}) { stops += it } }
        runCurrent()

        fun start(startId: Int, onlyIfFirst: Boolean = false) {
            foreground.delivered(startId)
            awake.onStart(startId)
            foreground.start(startId, mac, null)
            controller.submit(SessionCommand.Start(mac, SessionOrigin.RECEIVER, startId, onlyIfFirst = onlyIfFirst))
        }

        start(1)
        foreground.delivered(2)
        controller.submit(SessionCommand.Disconnect(SessionOrigin.DASHBOARD, 2))
        start(3, onlyIfFirst = true)
        assertEquals(1, held)
        runCurrent()

        assertEquals(listOf(3), stops)
        assertEquals(0, held)
        controller.shutdown()
    }
}
