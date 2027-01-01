package com.opensab.domain.ride.store

import com.opensab.domain.ride.GnssRequest
import com.opensab.domain.ride.MarkerKind
import com.opensab.domain.ride.RideEvent
import com.opensab.domain.ride.RoutePreview
import com.opensab.domain.ride.T0
import com.opensab.domain.ride.rideResource
import com.opensab.domain.weather.WeatherConditionType
import com.opensab.domain.weather.WmoCaption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RideDocumentsTest {

    private val marker = RideEvent.Marker(T0, 42.5, -8.8, MarkerKind.CALL_INCOMING)
    private val weather = RideEvent.Weather(T0 + 1, null, null, 21.0, WeatherConditionType.CLEAR, WmoCaption.CLEAR, "Fisterra")
    private val sampling = RideEvent.SamplingChanged(T0 + 2, 42.5, -8.8, GnssRequest(10_000, 0.0, 10_000))

    @Test
    fun everyEventKindSurvivesItsLine() {
        listOf(marker, weather, sampling).forEach { event ->
            assertEquals(event, RideEventCodec.decodeLines(RideEventCodec.encodeLine(event)).events.single())
        }
    }

    @Test
    fun aTrialSurvivesTheRoundTrip() {
        val trial = RideTrial(listOf("a", "b"), T0)
        assertEquals(trial, RideJson.decodeTrial(RideJson.encodeTrial(trial)))
    }

    @Test
    fun aLineHoldsNoNewline() {
        assertEquals(false, RideEventCodec.encodeLine(weather).contains('\n'))
    }

    @Test
    fun aCorruptLineIsSkippedAndCounted() {
        val text = listOf(marker, sampling).joinToString("\n") { RideEventCodec.encodeLine(it) }
            .replaceFirst("\n", "\n{\"type\":\"marker\",\"time\n")

        val decoded = RideEventCodec.decodeLines(text)

        assertEquals(listOf(marker, sampling), decoded.events)
        assertEquals(1, decoded.corruptLines)
    }

    @Test
    fun aMarkerWithoutAFixIndexIsWrittenAsBefore() {
        assertEquals(
            """{"type":"marker","timeMillis":1,"latitude":42.5,"longitude":-8.8,"kind":"CALL_INCOMING"}""",
            RideEventCodec.encodeLine(RideEvent.Marker(1, 42.5, -8.8, MarkerKind.CALL_INCOMING)),
        )
    }

    @Test
    fun anOldMarkerLineReadsWithoutAFixIndex() {
        val decoded = RideEventCodec.decodeLines("""{"type":"marker","timeMillis":1,"latitude":42.5,"longitude":-8.8,"kind":"LOW_BATTERY"}""")

        assertEquals(listOf(RideEvent.Marker(1, 42.5, -8.8, MarkerKind.LOW_BATTERY, fixIndex = null)), decoded.events)
        assertEquals(0, decoded.corruptLines)
    }

    @Test
    fun aPauseKeepsItsFixIndex() {
        val pause = RideEvent.Marker(T0, 42.5, -8.8, MarkerKind.RIDER_PAUSED, fixIndex = 12)

        assertEquals(pause, RideEventCodec.decodeLines(RideEventCodec.encodeLine(pause)).events.single())
    }

    @Test
    fun anOldSegmentDocumentStillReads() {
        val old = """{"id":"s1","sessionId":7,"startMillis":1,"endMillis":2,"closeKind":"SESSION_CLOSED","closeReason":"DISCONNECT","fixCount":3,"endLatitude":42.5,"endLongitude":-8.8}"""

        assertEquals(SegmentDocument("s1", 7, 1, 2, CloseKind.SESSION_CLOSED, "DISCONNECT", 3, 42.5, -8.8), RideJson.decodeSegment(old))
    }

    @Test
    fun aRiderEndedSegmentSurvivesTheRoundTrip() {
        val segment = SegmentDocument("s1", startMillis = T0, endMillis = T0 + 1, closeKind = CloseKind.RIDER_ENDED, fixCount = 2)

        assertEquals(segment, RideJson.decodeSegment(RideJson.encodeSegment(segment)))
    }

    @Test
    fun aRideDocumentWrittenBeforeAnyNewFieldStillReads() {
        val document = RideJson.decodeRide("""{"id":"r1","segmentIds":["s1"],"someFutureField":3}""")

        assertEquals("r1", document.id)
        assertEquals(listOf("s1"), document.segmentIds)
        assertEquals(false, document.favorite)
        assertNull(document.summary)
    }

    @Test
    fun aVersionFiveRideReadsWithoutPreviewBreaks() {
        val ride = RideJson.decodeRide(rideResource("ride-v5.json"))

        val summary = ride.summary!!
        assertEquals(5, summary.summaryVersion)
        assertEquals(2_640.266, summary.distanceMeters, 0.001)
        assertEquals(3, summary.splits.size)
        assertEquals("Costa da Morte", ride.title)
        assertEquals(1, ride.mileage.size)
        assertEquals(emptyList<Int>(), summary.previewBreaks)
        assertEquals(listOf(RoutePreview.decode(summary.preview)), summary.previewLines())
    }

    @Test
    fun aRideWithoutPausesIsWrittenAsBefore() {
        val ride = RideJson.decodeRide(rideResource("ride-v5.json"))

        assertEquals(false, "previewBreaks" in RideJson.encodeRide(ride))
        assertEquals(ride, RideJson.decodeRide(RideJson.encodeRide(ride)))
    }

    @Test
    fun aSegmentDocumentSurvivesTheRoundTrip() {
        val segment = SegmentDocument("s1", sessionId = 7, startMillis = T0, endMillis = T0 + 60_000, closeKind = CloseKind.TRUNCATED, closeReason = null, fixCount = 61)

        assertEquals(segment, RideJson.decodeSegment(RideJson.encodeSegment(segment)))
    }
}
