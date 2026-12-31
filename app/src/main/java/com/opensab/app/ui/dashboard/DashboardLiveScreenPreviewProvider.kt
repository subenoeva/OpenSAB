package com.opensab.app.ui.dashboard

import androidx.compose.ui.tooling.preview.PreviewParameterProvider
import com.opensab.app.ui.preview.PreviewMockData
import com.opensab.cluster.mirror.MirrorContent
import com.opensab.cluster.mirror.MirrorDelivery
import com.opensab.cluster.mirror.MirrorPage
import com.opensab.cluster.mirror.MirrorPopUp
import com.opensab.cluster.mirror.MirrorState
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.projection.ActiveIndicator
import com.opensab.sab.session.ConnectionStep
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.SessionAttemptId
import com.opensab.sab.session.projection.PopUpPriority

class DashboardLiveScreenPreviewProvider : PreviewParameterProvider<DashboardUiState> {

    override val values: Sequence<DashboardUiState> = sequenceOf(
        connected(MirrorState.Idle),
        connected(MirrorState.ClusterOwnsScreen()).copy(mediaAccessGranted = false),
        connected(MirrorState.ClusterOwnsScreen(handoverPending = true)),
        connected(MirrorState.ClusterOwnsScreen(grantOverdue = true)),
        connected(MirrorState.ClusterOwnsScreen(refused = true)),
        connected(MirrorState.ClusterOwnsScreen(unanswered = true)),
        connected(music(MirrorDelivery.Confirmed)),
        connected(music(MirrorDelivery.Rejected(status = 2, errorPosition = 7))),
        connected(
            music(MirrorDelivery.Confirmed)
                .copy(popUp = MirrorPopUp("incoming-call", "Alice", PopUpPriority.INCOMING_CALL, emptyList()))
        ),
        // The link went down and is being rebuilt, with the last motorcycle still in sight.
        connected(music(MirrorDelivery.Confirmed))
            .copy(sessionState = SabSessionState.Connecting(ConnectionStep.ESTABLISHING_SECURITY)),
        connected(music(MirrorDelivery.Confirmed)).copy(
            sessionState = SabSessionState.Connecting(ConnectionStep.RECOVERING_LINK, SessionAttemptId("preview"), recovering = true)
        ),
    )

    private companion object {

        fun music(delivery: MirrorDelivery) = MirrorState.Projecting(
            page = MirrorPage(
                pageName = "MusicPage",
                title = "Music",
                lines = listOf("Highway to Hell", "AC/DC"),
                accent = ColorId.ORANGE,
                actions = emptyList(),
                content = MirrorContent.Music("Highway to Hell", "AC/DC", album = null, playing = true),
            ),
            trail = listOf("RootMenu", "MusicPage"),
            indicators = setOf(ActiveIndicator.MUSIC),
            delivery = delivery,
        )

        fun connected(mirror: MirrorState) = DashboardUiState(
            sessionState = SabSessionState.Connected(PreviewMockData.sampleVehicle1, PreviewMockData.sampleSession1),
            sessionGeneration = 1,
            activeVehicle = PreviewMockData.sampleVehicle1,
            mirrorState = mirror,
        )
    }
}
