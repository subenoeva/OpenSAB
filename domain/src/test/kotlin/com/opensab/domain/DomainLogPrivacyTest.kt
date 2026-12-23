package com.opensab.domain

import com.opensab.domain.ai.RideSummarySuggestion
import com.opensab.domain.autoconnect.AutoConnectDecision
import com.opensab.domain.backup.RestoreJournal
import com.opensab.domain.backup.SensitiveSettings
import com.opensab.domain.backup.TokenSlot
import com.opensab.domain.call.CallInfo
import com.opensab.domain.call.CallNotification
import com.opensab.domain.call.CallNotificationEvent
import com.opensab.domain.contacts.CallMenuGates
import com.opensab.domain.contacts.CallTarget
import com.opensab.domain.contacts.Contact
import com.opensab.domain.contacts.PhoneKind
import com.opensab.domain.contacts.PhoneNumber
import com.opensab.domain.garage.GarageAction
import com.opensab.domain.garage.GarageGeofence
import com.opensab.domain.garage.GarageSettings
import com.opensab.domain.garage.TokenChange
import com.opensab.domain.geo.LatLon
import com.opensab.domain.message.HistoricMessage
import com.opensab.domain.message.MessageInfo
import com.opensab.domain.message.MessageMenuGates
import com.opensab.domain.message.MessageNotification
import com.opensab.domain.message.MessageNotificationEvent
import com.opensab.domain.nav.DefaultNavigationManager
import com.opensab.domain.nav.ManeuverType
import com.opensab.domain.nav.NavInstruction
import com.opensab.domain.nav.NavigationNotification
import com.opensab.domain.nav.NavigationNotificationBus
import com.opensab.domain.nav.route.GpxReadResult
import com.opensab.domain.nav.route.GpxRoute
import com.opensab.domain.nav.route.RouteFollowState
import com.opensab.domain.nav.route.RouteGuidance
import com.opensab.domain.nav.route.RouteKind
import com.opensab.domain.nav.route.RoutePhase
import com.opensab.domain.nav.route.RoutePoint
import com.opensab.domain.nav.route.RouteStatus
import com.opensab.domain.notifications.ListenedNotification
import com.opensab.domain.notifications.NotificationPerson
import com.opensab.domain.ride.Fix
import com.opensab.domain.ride.MarkerKind
import com.opensab.domain.ride.RideEvent
import com.opensab.domain.ride.RideSummary
import com.opensab.domain.ride.importer.GpxTrack
import com.opensab.domain.ride.metrics.Stop
import com.opensab.domain.ride.metrics.StopKind
import com.opensab.domain.ride.store.CloseKind
import com.opensab.domain.ride.store.RideDocument
import com.opensab.domain.ride.store.SegmentDocument
import com.opensab.domain.ride.store.SegmentMileage
import com.opensab.domain.safety.CrashAlertSettings
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.PrivateZone
import com.opensab.domain.settings.RideSettings
import com.opensab.domain.weather.GeoPosition
import com.opensab.domain.weather.OpenMeteoResponseParser
import com.opensab.domain.weather.WeatherConditionType
import com.opensab.domain.weather.WeatherInfo
import com.opensab.domain.weather.WmoCaption
import com.opensab.logging.Log
import com.opensab.logging.LogSink
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** No log line and no `toString()` may carry a name, a number, a message, a place or an address. */
@OptIn(ExperimentalCoroutinesApi::class)
class DomainLogPrivacyTest {

    private val lines = mutableListOf<String>()
    private val sink = LogSink { _, t, message, args ->
        lines += (if (args.isEmpty()) message.orEmpty() else String.format(message.orEmpty(), *args)) +
            t?.stackTraceToString().orEmpty()
    }

    @Before
    fun install() = Log.install(sink)

    @After
    fun uninstall() = Log.uninstall(sink)

    private fun assertPrivate(texts: List<String>) {
        assertTrue("nothing was recorded", texts.isNotEmpty())
        val leaks = texts.filter { text -> SECRETS.any { text.contains(it) } }
        assertEquals("personal data in clear", emptyList<String>(), leaks)
    }

    @Test
    fun `guidance is logged without the street`() = runTest {
        val bus = NavigationNotificationBus()
        val manager = DefaultNavigationManager(bus)
        manager.start(backgroundScope)
        runCurrent()
        bus.post(INSTRUCTION)
        runCurrent()
        manager.repeatManeuver()
        manager.stop()

        assertPrivate(lines)
        assertTrue("the maneuver is what a diagnosis needs, got $lines", lines.any { "TURN_LEFT" in it })
    }

    /** The parser quotes its input in the message, and the forecast says where the rider is. */
    @Test
    fun `a broken forecast is logged without its content`() {
        val broken = """{"latitude":$LATITUDE,"longitude":$LONGITUDE,"""
        OpenMeteoResponseParser.parse(broken)
        OpenMeteoResponseParser.parseHourly(broken)
        assertPrivate(lines)
    }

    @Test
    fun `no model prints personal data`() {
        val target = CallTarget(NAME, PHONE, PhoneKind.MOBILE)
        val call = CallNotification(PHONE, "dialer", "call", null, 1, NAME, NAME, "tel:$PHONE")
        val history = HistoricMessage(NAME, TEXT, 1L)
        val message = MessageNotification("chat", PHONE, NAME, TEXT, NAME, false, false, false, false, 1L, listOf(history))
        val zone = PrivateZone(LATITUDE, LONGITUDE, 200)
        val garage = GarageAction("id", NAME, URL, body = TEXT, geofence = GarageGeofence(LATITUDE, LONGITUDE))
        val safety = CrashAlertSettings(emergencyContactName = NAME, emergencyContactPhone = PHONE)
        val mileage = SegmentMileage("segment", MAC, 10.0)
        val point = RoutePoint(LatLon(LATITUDE, LONGITUDE), STREET)
        val route = GpxRoute(NAME, RouteKind.TRACK, listOf(point), listOf(point))
        val guidance = RouteGuidance(RouteStatus.ON_ROUTE, 120.0, 90.0, STREET)
        val models = listOf(
            point,
            route,
            GpxReadResult.Success(route),
            guidance,
            RouteFollowState(RoutePhase.FOLLOWING, NAME, guidance),
            target,
            CallMenuGates(true, listOf(target)),
            MessageMenuGates(true, listOf(target)),
            PhoneNumber(PHONE, PhoneKind.HOME),
            Contact(1L, NAME, true, listOf(PhoneNumber(PHONE, PhoneKind.HOME))),
            CallInfo(NAME, PHONE),
            CallInfo(NAME, PHONE).identity,
            call,
            CallNotificationEvent.Removed(PHONE),
            MessageNotificationEvent.Removed(PHONE),
            MessageInfo(NAME, TEXT, notificationKey = PHONE),
            history,
            message,
            NotificationPerson(NAME, "tel:$PHONE"),
            ListenedNotification<Any, Any>(PHONE, "chat", texts = mapOf("t" to TEXT), conversationTitle = NAME),
            NavigationNotification("maps", null, STREET, STREET, STREET, null, null, STREET),
            INSTRUCTION,
            garage.geofence,
            garage,
            GarageSettings(true, listOf(garage)),
            safety,
            zone,
            RideSettings(privateZones = listOf(zone)),
            AppSettings(
                quickReplies = listOf(TEXT),
                quickMessages = listOf(TEXT),
                coldStartMediaLabel = NAME,
                coldStartMediaId = NAME,
                rides = RideSettings(privateZones = listOf(zone)),
                safety = safety,
                garage = GarageSettings(true, listOf(garage))
            ),
            LatLon(LATITUDE, LONGITUDE),
            GeoPosition(LATITUDE, LONGITUDE, STREET),
            Fix(1L, LATITUDE, LONGITUDE),
            WeatherInfo(STREET, 20, latitude = LATITUDE, longitude = LONGITUDE),
            mileage,
            SegmentDocument("s", 1L, 1L, 2L, CloseKind.NO_FIX, endLatitude = LATITUDE, endLongitude = LONGITUDE),
            RideDocument("r", NAME, TEXT, vehicleAddress = MAC, vehicleName = NAME, mileage = listOf(mileage)),
            RideSummarySuggestion(NAME, TEXT),
            Stop(StopKind.STOPPED, LATITUDE, LONGITUDE, 1L, 2L),
            RideEvent.Marker(1L, LATITUDE, LONGITUDE, MarkerKind.LOW_BATTERY),
            RideEvent.Weather(1L, LATITUDE, LONGITUDE, 20.0, WeatherConditionType.SUNNY, WmoCaption.UNKNOWN, STREET),
            RideSummary(1, 1L, 2L, 3.0, 4L, 5L, preview = POLYLINE),
            AutoConnectDecision.Connect(MAC),
            AutoConnectDecision.Disconnect(MAC)
        )
        assertPrivate(models.map { it.toString() })
    }

    @Test
    fun `nothing of a backup or an import prints personal data`() {
        val track = GpxTrack(NAME, listOf(listOf(Fix(1L, LATITUDE, LONGITUDE), Fix(2L, LATITUDE, LONGITUDE))))
        val ride = track.toRide()
        val settings = AppSettings(garage = GarageSettings(true, listOf(GarageAction("id", NAME, URL, body = TEXT))), quickReplies = listOf(TEXT))
        val slot = TokenSlot("id", URL)
        assertPrivate(
            listOf(
                track, ride, ride.segments.single(), slot, RestoreJournal("folder", settings, settings, listOf(slot)),
                SensitiveSettings(NAME, PHONE, tokens = mapOf("id" to TEXT)), TokenChange("id", URL, TEXT, NAME),
            ).map { it.toString() }
        )
    }

    private companion object {
        const val NAME = "Laura Costa"
        const val PHONE = "600123456"
        const val TEXT = "Llego tarde a casa"
        const val STREET = "Avenida Finisterre"
        const val URL = "https://garage.example/hook/s3cret"
        const val MAC = "02:00:00:AB:CD:EF"
        const val LATITUDE = 43.36234
        const val LONGITUDE = -8.41154
        const val POLYLINE = "_p~iF~ps|U"
        val SECRETS = listOf(POLYLINE, NAME, PHONE, TEXT, STREET, "garage.example", MAC, "43.36", "8.41")
        val INSTRUCTION = NavInstruction(STREET, STREET, "200 m", ManeuverType.TURN_LEFT)
    }
}
