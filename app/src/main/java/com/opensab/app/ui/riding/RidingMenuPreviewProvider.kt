package com.opensab.app.ui.riding

import androidx.compose.ui.tooling.preview.PreviewParameterProvider
import com.opensab.cluster.mirror.MirrorAction
import com.opensab.cluster.mirror.MirrorActionToken
import com.opensab.cluster.mirror.MirrorContent
import com.opensab.cluster.mirror.MirrorDelivery
import com.opensab.cluster.mirror.MirrorForecastHour
import com.opensab.cluster.mirror.MirrorItem
import com.opensab.cluster.mirror.MirrorPage
import com.opensab.cluster.mirror.MirrorSlot
import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.mirror.MirrorStrip
import com.opensab.domain.call.CallStatus
import com.opensab.domain.nav.ManeuverType
import com.opensab.domain.weather.WeatherConditionType
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.projection.IconId
import com.opensab.sab.session.projection.PopUpFunction

/** Every state without a page and one page of each template. */
class RidingMenuPreviewProvider : PreviewParameterProvider<RidingMenuUiState> {

    override val values: Sequence<RidingMenuUiState> = sequenceOf(
        RidingStage.Disconnected,
        RidingStage.Connecting,
        RidingStage.DashKeepsScreen(overdue = false),
        RidingStage.DashKeepsScreen(overdue = true),
        RidingStage.WaitingForDash,
        carousel,
        live(
            "Music", ColorId.ORANGE,
            MirrorContent.Music("Highway to Hell", "AC/DC", "Highway to Hell", playing = true),
            action(MirrorActionToken.PAUSE, FunctionId.BACK, MirrorSlot.PRIMARY),
            action(MirrorActionToken.NEXT_TRACK, FunctionId.SELECT, MirrorSlot.RIGHT)
        ),
        live(
            "Navigation", ColorId.GREEN,
            MirrorContent.Navigation(ManeuverType.TURN_RIGHT, "300 m", "Turn right", "Main Street", "18:42"),
            action(MirrorActionToken.REPEAT_MANEUVER, FunctionId.SELECT, MirrorSlot.PRIMARY),
            back,
            delivery = MirrorDelivery.TimedOut
        ),
        live(
            "Weather", ColorId.GREY,
            MirrorContent.Weather(
                "Santiago", 14, "°C", "Rain", WeatherConditionType.RAIN,
                List(3) { MirrorForecastHour(10_800_000L * (it + 4), 13 - it, "Cloudy", WeatherConditionType.CLOUDY) }
            ),
            action(MirrorActionToken.REFRESH_WEATHER, FunctionId.SELECT, MirrorSlot.PRIMARY),
            back
        ),
        live(
            "Phone", ColorId.PURPLE,
            MirrorContent.Call("Alice", "+00 000 000 000", CallStatus.RINGING),
            action(MirrorActionToken.ACCEPT_CALL, FunctionId.SELECT, MirrorSlot.PRIMARY),
            action(MirrorActionToken.REJECT_CALL, FunctionId.BACK, MirrorSlot.LEFT)
        ),
        live(
            "Phone", ColorId.PURPLE,
            MirrorContent.Call("Alice", "+00 000 000 000", CallStatus.ACTIVE),
            action(MirrorActionToken.HANG_UP, FunctionId.BACK, MirrorSlot.LEFT)
        ),
        live("Messages", ColorId.BLUE, MirrorContent.Busy, back),
        live(
            "Messages", ColorId.BLUE,
            MirrorContent.Message("Alice", "Chat", "We are at the viewpoint past the second tunnel, take your time."),
            action(MirrorActionToken.REPLY_MESSAGE, FunctionId.SELECT, MirrorSlot.PRIMARY),
            action(MirrorActionToken.DISMISS_MESSAGE, FunctionId.BACK, MirrorSlot.LEFT)
        ),
        live(
            "Volume", ColorId.GREY,
            MirrorContent.Volume(55, muted = false),
            back
        ),
        withStrip("Alice: see you at the viewpoint", PopUpFunction.MESSAGE_PREVIEW),
        withStrip("AC/DC - Highway to Hell", PopUpFunction.NOW_PLAYING),
        withStrip("42.3 km  0:38  67 km/h", PopUpFunction.RIDE_SUMMARY)
    ).map { RidingMenuUiState(it) }

    private companion object {

        fun action(token: MirrorActionToken, functionId: FunctionId, slot: MirrorSlot) =
            MirrorAction(token, functionId, slot)

        val back = action(MirrorActionToken.GO_BACK, FunctionId.BACK, MirrorSlot.LEFT)
        val menu = action(MirrorActionToken.OPEN_ROOT_MENU, FunctionId.MENU, MirrorSlot.HEADER)
        val volume = listOf(
            action(MirrorActionToken.VOLUME_DOWN, FunctionId.NEXT, MirrorSlot.DOWN),
            action(MirrorActionToken.VOLUME_MUTE, FunctionId.VOLUME_MUTE, MirrorSlot.RIGHT),
            action(MirrorActionToken.VOLUME_UP, FunctionId.PREVIOUS, MirrorSlot.UP)
        )

        fun live(
            title: String,
            accent: ColorId,
            content: MirrorContent,
            vararg actions: MirrorAction,
            delivery: MirrorDelivery = MirrorDelivery.Confirmed,
            strip: MirrorStrip? = null
        ): RidingStage = RidingStage.Live(
            MirrorState.Projecting(
                page = MirrorPage(title, title, emptyList(), accent, actions.toList() + volume + menu, content),
                trail = listOf("RootMenu", title),
                delivery = delivery,
                strip = strip
            )
        )

        fun withStrip(text: String, function: PopUpFunction) =
            live("Volume", ColorId.GREY, MirrorContent.Volume(55, muted = false), back, strip = MirrorStrip(text, function))

        val carousel: RidingStage = RidingStage.Live(
            MirrorState.Projecting(
                page = MirrorPage(
                    pageName = "RootMenu",
                    title = "Music",
                    lines = listOf("Highway to Hell", "AC/DC"),
                    accent = ColorId.ORANGE,
                    actions = listOf(action(MirrorActionToken.OPEN, FunctionId.SELECT, MirrorSlot.PRIMARY), menu),
                    content = MirrorContent.Items(
                        entries = listOf(
                            MirrorItem("Weather", listOf("14°C"), IconId.WEATHER_SUN_AND_CLOUD, ColorId.GREY, subject = "Weather"),
                            MirrorItem("Navigation", listOf("300 m"), IconId.NAVIGATION, ColorId.GREEN, subject = "Navigation"),
                            MirrorItem("Phone", emptyList(), IconId.CALL, ColorId.PURPLE, subject = "Phone"),
                            MirrorItem("Messages", emptyList(), IconId.MESSAGE, ColorId.BLUE, enabled = false, subject = "Messages"),
                            MirrorItem("Music", listOf("Highway to Hell", "AC/DC"), IconId.MUSIC, ColorId.ORANGE, subject = "Music"),
                            MirrorItem("Volume", emptyList(), IconId.VOLUME, ColorId.GREY, subject = "Volume")
                        ),
                        selectedIndex = 4
                    )
                ),
                trail = listOf("RootMenu"),
                delivery = MirrorDelivery.Confirmed
            )
        )
    }
}
