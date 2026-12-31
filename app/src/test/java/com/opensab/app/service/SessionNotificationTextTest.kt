package com.opensab.app.service

import com.opensab.app.R
import com.opensab.app.ui.preview.PreviewMockData
import com.opensab.sab.session.ConnectionStep.NEGOTIATING_MTU
import com.opensab.sab.session.ConnectionStep.RECOVERING_LINK
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.SabSessionState.Connecting
import com.opensab.sab.session.SabSessionState.Disconnected
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class SessionNotificationTextTest {

    private val connected = SabSessionState.Connected(PreviewMockData.sampleVehicle1, PreviewMockData.sampleSession1)

    private suspend fun changes(vararg states: SabSessionState) = SessionNotificationText.changes(flowOf(*states)).toList()

    @Test
    fun aCutIsWrittenOnceAndSoIsItsEnd() = runTest {
        assertEquals(
            listOf(R.string.notification_connected_text, R.string.notification_reconnecting_text, R.string.notification_connected_text),
            changes(
                Disconnected,
                Connecting(NEGOTIATING_MTU),
                connected,
                Connecting(RECOVERING_LINK, recovering = true),
                Connecting(NEGOTIATING_MTU, recovering = true),
                connected,
            )
        )
    }

    /** The START of the second one wrote "connecting" over it. */
    @Test
    fun anotherConnectionIsWrittenAgain() = runTest {
        assertEquals(
            listOf(R.string.notification_connected_text, R.string.notification_connected_text),
            changes(connected, Disconnected, connected)
        )
    }

    @Test
    fun theTextIsAboutTheMotorcycleBeforeTheAlert() {
        assertEquals(R.string.notification_connected_text, SessionNotificationText.of(connected, alertOngoing = true))
        assertEquals(
            R.string.notification_reconnecting_text,
            SessionNotificationText.of(Connecting(RECOVERING_LINK, recovering = true), alertOngoing = true)
        )
        assertEquals(R.string.notification_crash_alert_text, SessionNotificationText.of(Disconnected, alertOngoing = true))
        assertEquals(R.string.notification_connecting_text, SessionNotificationText.of(Connecting(NEGOTIATING_MTU), alertOngoing = false))
    }
}
