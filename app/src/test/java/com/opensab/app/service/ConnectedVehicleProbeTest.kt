package com.opensab.app.service

import com.opensab.app.service.ConnectedVehicleProbe.Decision
import com.opensab.app.service.ConnectedVehicleProbe.Facts
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

@OptIn(ExperimentalCoroutinesApi::class)
class ConnectedVehicleProbeTest {

    private val mac = "02:00:00:00:00:AB"
    private val other = "02:00:00:00:00:CD"
    private val now = 48.hours.inWholeMilliseconds

    private fun marker(closed: Boolean, age: Duration, of: String = mac) =
        SessionMarker(of, now - age.inWholeMilliseconds, closed)

    /** Everything in place to connect, and no motorcycle. */
    private val nobody = Facts(
        autoConnect = true, canConnect = true, busy = false, marker = null,
        knownMacs = setOf(mac, other), bondedMacs = setOf(mac, other), linkedMacs = emptySet(),
        visible = true, canDrawOverlays = false, nowMillis = now
    )
    private val linked = nobody.copy(linkedMacs = setOf(mac))
    private val cutShort = nobody.copy(marker = marker(closed = false, age = 3.minutes))

    private var facts: suspend () -> Facts = { linked }
    private val recorded = mutableListOf<String>()
    private val connected = mutableListOf<String>()
    private val told = mutableListOf<String>()
    private val probe = ConnectedVehicleProbe({ facts() }, { recorded += it }, { connected.add(it) }, { told += it })

    private fun assertDecides(expected: Decision, facts: Facts) = assertEquals(expected, ConnectedVehicleProbe.decide(facts))

    @Test
    fun aRecentMarkerResumesTheSession() = assertDecides(Decision.Connect(mac), cutShort)

    @Test
    fun aLinkedMotorcycleResumesWithoutAMarker() {
        assertDecides(Decision.Connect(mac), linked)
        assertDecides(Decision.Connect(mac), linked.copy(knownMacs = setOf(mac.lowercase())))
    }

    @Test
    fun aSessionClosedOnPurposeStaysClosed() {
        val closed = linked.copy(marker = marker(closed = true, age = 5.minutes))

        assertDecides(Decision.Nothing, closed)
        assertDecides(Decision.Connect(other), closed.copy(linkedMacs = setOf(mac, other)))
    }

    @Test
    fun anOldMarkerIsNotEnough() =
        assertDecides(Decision.Nothing, nobody.copy(marker = marker(closed = false, age = 10.minutes)))

    @Test
    fun theOneCutShortGoesFirst() {
        val both = nobody.copy(linkedMacs = setOf(other, mac))

        assertDecides(Decision.Connect(mac), both)
        assertDecides(Decision.Connect(other), both.copy(marker = marker(closed = false, age = 3.minutes, of = other)))
    }

    @Test
    fun anUnknownOrUnpairedMotorcycleIsLeftAlone() {
        for (found in listOf(linked, cutShort)) {
            assertDecides(Decision.Nothing, found.copy(knownMacs = setOf(other)))
            assertDecides(Decision.Nothing, found.copy(bondedMacs = setOf(other)))
        }
    }

    @Test
    fun automaticConnectionOffMeansNothing() = assertDecides(Decision.Nothing, linked.copy(autoConnect = false))

    @Test
    fun withoutPermissionNothing() = assertDecides(Decision.Nothing, linked.copy(canConnect = false))

    @Test
    fun aLiveOrPendingSessionIsNotDisturbed() = assertDecides(Decision.Nothing, linked.copy(busy = true))

    @Test
    fun fromTheBackgroundItOnlyTells() = runTest {
        facts = { linked.copy(visible = false) }

        probe.run()

        assertEquals(listOf(mac), told)
        assertTrue(connected.isEmpty())
        assertDecides(Decision.Connect(mac), linked.copy(visible = false, canDrawOverlays = true))
    }

    @Test
    fun itActsOncePerProcess() = runTest {
        repeat(2) { probe.run() }

        assertEquals(listOf(mac), connected)
    }

    @Test
    fun findingNobodyAlsoSpendsIt() = runTest {
        facts = { nobody }
        probe.run()
        facts = { linked }
        probe.run()

        assertTrue(connected.isEmpty())
    }

    @Test
    fun tellingDoesNotSpendIt() = runTest {
        facts = { linked.copy(visible = false) }
        probe.run()
        facts = { linked }
        repeat(2) { probe.run() }

        assertEquals(listOf(mac), told)
        assertEquals(listOf(mac), connected)
    }

    @Test
    fun twoTriggersAtOnceConnectOnce() = runTest {
        val ready = CompletableDeferred<Unit>()
        facts = { ready.await(); linked }
        repeat(2) { launch { probe.run() } }
        runCurrent()

        ready.complete(Unit)
        runCurrent()

        assertEquals(listOf(mac), connected)
    }

    @Test
    fun itFeedsThePresenceOnlyWithWhatIsLinked() = runTest {
        facts = { cutShort.copy(linkedMacs = setOf(other)) }

        probe.run()

        assertEquals(listOf(other), recorded)
        assertEquals(listOf(mac), connected)
    }

    @Test
    fun factsThatThrowChangeNothing() = runTest {
        facts = { throw SecurityException("Need android.permission.BLUETOOTH_CONNECT") }
        probe.run()
        assertTrue(connected.isEmpty())

        facts = { linked }
        probe.run()
        assertEquals("a failure to look does not spend it", listOf(mac), connected)
    }
}
