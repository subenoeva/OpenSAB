package com.opensab.sab.session.projection

import com.opensab.sab.protocol.projection.ProjectionFrame

sealed interface RenderState {

    data object Idle : RenderState

    data class Projecting(
        val baseFrame: ProjectionFrame,
        /** What covers the page. The strip with the next turn does not. */
        val activePopUp: PopUpContent? = null
    ) : RenderState
}
