package com.opensab.app.ui.rides

import com.opensab.app.ui.rides.map.RideColoring
import com.opensab.app.ui.rides.map.RideMapScenes
import com.opensab.domain.ride.Fix
import com.opensab.domain.ride.RideSummarizer
import com.opensab.domain.ride.store.CloseKind
import com.opensab.domain.ride.store.LoadedRide
import com.opensab.domain.ride.store.LoadedSegment
import com.opensab.domain.ride.store.RideDocument
import com.opensab.domain.ride.store.SegmentDocument
import java.time.ZoneOffset
import kotlin.math.cos
import kotlin.math.sin

/** A made-up ride for the preview only. */
internal object RideDetailPreviewData {

    fun state(): RideDetailUiState {
        val t0 = 1_781_429_400_000L
        val fixes = (0 until 600).map { i ->
            val a = i / 40.0
            Fix(
                timeMillis = t0 + i * 2_000L,
                latitude = 42.5 + i * 0.00012 + sin(a) * 0.002,
                longitude = -8.8 + i * 0.0001 + cos(a * 1.4) * 0.002,
                altitudeMeters = 40 + sin(a / 2) * 35,
                speedMps = 14 + sin(a * 2) * 8,
                bearingDegrees = (i * 3.0) % 360,
            )
        }
        val segment = SegmentDocument("s", startMillis = t0, endMillis = fixes.last().timeMillis, closeKind = CloseKind.SESSION_CLOSED)
        val ride = LoadedRide(
            RideDocument("r", title = "A Illa & Cambados", favorite = true, segmentIds = listOf("s"), summary = RideSummarizer.summarize(listOf(fixes))),
            listOf(LoadedSegment(segment, fixes, emptyList())),
        )
        return RideDetailUiState(
            loading = false,
            document = ride.document,
            zone = ZoneOffset.UTC,
            scene = RideMapScenes.detail(ride, RideColoring.SPEED, cursor = 250, stops = emptyList()),
            charts = RideCharts.of(ride.pieces),
            cursor = 250,
            reading = CursorReading(fixes[250].timeMillis, 4_200.0, 19.0, 61.0),
        )
    }
}
