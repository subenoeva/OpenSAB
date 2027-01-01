package com.opensab.cluster.text

import com.opensab.domain.nav.route.RouteInstructionWriter

data class ClusterPresentation(
    val text: ClusterTextResolver,
    val captions: WeatherCaptionResolver,
    /** One for the pages and for the strip: both write the own route in the language of the cluster. */
    val route: RouteInstructionWriter
)
