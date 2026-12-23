package com.opensab.app.ui.common

import com.opensab.sab.session.vehicle.ClusterDisplay
import com.opensab.sab.session.vehicle.KnownVehicle

/** Which cluster the rider declared, as the garage badges it. */
enum class ClusterBadge { COLOR, SEGMENT }

/** The composables read this and never the domain entity. */
data class VehicleCardUi(
    val title: String,
    val clusterBadge: ClusterBadge,
    val seriesCode: String?
) {
    /** Null when the title already says it, as the name a motorcycle gets by default does. */
    val seriesBesidesTitle: String?
        get() = seriesCode?.takeUnless { code -> title.split(NOT_A_WORD).any { it.equals(code, ignoreCase = true) } }

    private companion object {
        val NOT_A_WORD = Regex("[^\\p{L}\\p{N}]+")
    }
}

fun KnownVehicle.toCardUi(): VehicleCardUi = VehicleCardUi(
    title = displayName,
    clusterBadge = when (clusterDisplay) {
        ClusterDisplay.COLOR -> ClusterBadge.COLOR
        ClusterDisplay.SEGMENT -> ClusterBadge.SEGMENT
    },
    seriesCode = vehicleInfo.seriesCode.trim().takeIf { it.isNotEmpty() }
)
