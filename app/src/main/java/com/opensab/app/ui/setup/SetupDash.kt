package com.opensab.app.ui.setup

import androidx.annotation.StringRes
import com.opensab.app.R
import com.opensab.app.ui.common.DpadDirection
import com.opensab.app.ui.common.DpadGesture
import com.opensab.cluster.PageProvider
import com.opensab.cluster.call.CallPageProvider
import com.opensab.cluster.message.MessagePageProvider
import com.opensab.cluster.message.MessagePromptPageProvider
import com.opensab.cluster.music.MusicPageProvider
import com.opensab.cluster.nav.NavigationPageProvider
import com.opensab.cluster.rootmenu.RootMenuPageProvider
import com.opensab.cluster.safety.CrashAlertState
import com.opensab.cluster.safety.CrashCountdownPageProvider
import com.opensab.cluster.text.ClusterTextResolver
import com.opensab.cluster.text.WeatherCaptionResolver
import com.opensab.cluster.weather.WeatherPageProvider
import com.opensab.domain.call.CallInfo
import com.opensab.domain.call.CallStatus
import com.opensab.domain.message.MessageInfo
import com.opensab.domain.music.MusicState
import com.opensab.domain.music.PlaybackStatus
import com.opensab.domain.music.TrackMetadata
import com.opensab.domain.nav.ManeuverType
import com.opensab.domain.nav.NavInstruction
import com.opensab.domain.nav.route.RouteInstructionWriter
import com.opensab.domain.settings.InboundCallMode
import com.opensab.domain.settings.InboundMessageMode
import com.opensab.domain.settings.RootMenuEntry
import com.opensab.domain.speech.SpeechArg
import com.opensab.domain.speech.SpeechRequest
import com.opensab.domain.speech.SpeechToken
import com.opensab.domain.weather.WeatherConditionType
import com.opensab.domain.weather.WeatherInfo
import com.opensab.domain.weather.WmoCaption
import com.opensab.sab.protocol.projection.ActiveIndicator
import com.opensab.sab.protocol.projection.ProjectionFrame
import kotlinx.coroutines.flow.MutableStateFlow

/** A page the dash can be on. Each one is drawn by the page of the engine, given sample data. */
internal enum class DashPage { MENU, MUSIC, MUSIC_PAUSED, MUSIC_UNKNOWN, ROUTE, MESSAGE_ASKED, MESSAGE_READ, CALL, WEATHER, WEATHER_EMPTY, COUNTDOWN }

/** What the step about interruptions shows: whichever was touched last. */
internal enum class Interruption { MESSAGE, CALL }

/**
 * @param caption what happens there, and [key] the press that does it, when there is one.
 * @param isReachable false while OpenSAB could not put anything on the dash.
 */
internal data class DashScene(
    val page: DashPage,
    @param:StringRes val caption: Int,
    val indicators: Set<ActiveIndicator> = Playing,
    val key: DpadDirection? = null,
    val gesture: DpadGesture = DpadGesture.TAP,
    val spoken: SpeechRequest? = null,
    val isReachable: Boolean = true,
)

private val Playing = setOf(ActiveIndicator.MUSIC)

/** The dash with what is chosen in the step in view, or null on the summary. */
internal fun SetupState.scene(interruption: Interruption): DashScene? = when (step) {
    null -> DashScene(DashPage.MENU, R.string.setup_scene_menu, key = DpadDirection.RIGHT).takeUnless { isSummary }
    SetupStep.CONNECTION ->
        if (isGranted(SetupAsk.BLUETOOTH)) {
            DashScene(DashPage.MENU, R.string.setup_scene_connected, key = DpadDirection.RIGHT, gesture = DpadGesture.HOLD)
        } else {
            DashScene(DashPage.MENU, R.string.setup_scene_unreachable, isReachable = false)
        }
    SetupStep.PHONE -> DashScene(
        DashPage.MENU,
        if (draft.keepScreenOnWhileRiding) R.string.setup_scene_screen_on else R.string.setup_scene_screen_off,
        spoken = SpeechRequest(SpeechToken.ROOT_MUSIC_PLAYING, SpeechArg.Text(SONG.title)),
    )
    SetupStep.MUSIC -> when {
        isRefused(SetupAsk.MUSIC_ACCESS) -> DashScene(DashPage.MUSIC_UNKNOWN, R.string.setup_scene_music_unknown, emptySet())
        draft.startsMusic -> DashScene(DashPage.MUSIC, R.string.setup_scene_music, key = DpadDirection.LEFT)
        else -> DashScene(DashPage.MUSIC_PAUSED, R.string.setup_scene_music_paused, emptySet(), DpadDirection.LEFT)
    }
    SetupStep.NAVIGATION -> when {
        !draft.interceptGpsNotifications -> DashScene(DashPage.MUSIC, R.string.setup_scene_undisturbed)
        isRefused(SetupAsk.MUSIC_ACCESS) -> DashScene(DashPage.MUSIC_UNKNOWN, R.string.setup_scene_turns_unknown, emptySet())
        else -> DashScene(DashPage.ROUTE, R.string.setup_scene_turn, setOf(ActiveIndicator.NAVIGATION))
    }
    SetupStep.CALLS -> interrupted(interruption)
    SetupStep.RIDES -> when {
        !isRefused(SetupAsk.RIDES) || hasForecast -> DashScene(DashPage.WEATHER, R.string.setup_scene_weather)
        else -> DashScene(DashPage.WEATHER_EMPTY, R.string.setup_scene_weather_empty)
    }
    SetupStep.CRASH ->
        if (draft.safety.enabled) DashScene(DashPage.COUNTDOWN, R.string.setup_scene_countdown, key = DpadDirection.LEFT)
        else DashScene(DashPage.MUSIC, R.string.setup_scene_undisturbed)
}

/** What is not let through leaves the dash on what it had, with its icon lit. */
private fun SetupState.interrupted(by: Interruption): DashScene {
    // Without the notifications there is no song to show, and little or nothing to interrupt with.
    if (isRefused(SetupAsk.CALLS_ACCESS)) {
        val isCallShown = hasOnlyNamelessCalls && draft.inboundCallMode == InboundCallMode.ALERT
        return DashScene(DashPage.MUSIC_UNKNOWN, if (isCallShown) R.string.setup_only_nameless_calls else R.string.setup_scene_nothing_arrives, emptySet())
    }
    return when (by) {
        Interruption.CALL -> when {
            draft.inboundCallMode == InboundCallMode.IGNORE ->
                DashScene(DashPage.MUSIC, R.string.setup_scene_call_ignored, Playing + ActiveIndicator.PHONE)
            isRefused(SetupAsk.ANSWERING) && isAnsweringBlocked ->
                DashScene(DashPage.CALL, R.string.setup_scene_call_on_phone, setOf(ActiveIndicator.PHONE), DpadDirection.LEFT)
            else -> DashScene(DashPage.CALL, R.string.setup_scene_call, setOf(ActiveIndicator.PHONE), DpadDirection.RIGHT)
        }
        Interruption.MESSAGE -> {
            val indicators = Playing + ActiveIndicator.MESSAGE
            when (draft.inboundMessageMode) {
                InboundMessageMode.PROMPT -> DashScene(DashPage.MESSAGE_ASKED, R.string.setup_scene_message_asked, indicators, DpadDirection.RIGHT)
                InboundMessageMode.READ_DIRECTLY -> DashScene(DashPage.MESSAGE_READ, R.string.setup_scene_message_read, indicators, DpadDirection.RIGHT)
                InboundMessageMode.IGNORE -> DashScene(DashPage.MUSIC, R.string.setup_scene_message_ignored, indicators)
            }
        }
    }
}

/** What the sample pages say, in the language of the rider. */
internal class DashSamples(val message: String, val street: String)

private const val PERSON = "Marta"
private const val APP = "WhatsApp"
private val SONG = TrackMetadata("Thunderstruck", "AC/DC")

/** The frame the motorcycle would receive for [page]. */
internal fun frameOf(
    page: DashPage,
    countdownSeconds: Int,
    samples: DashSamples,
    copy: ClusterTextResolver,
    captions: WeatherCaptionResolver,
    routeWriter: RouteInstructionWriter,
): ProjectionFrame {
    val message = MutableStateFlow(MessageInfo(PERSON, samples.message, APP))
    fun music(status: PlaybackStatus, song: TrackMetadata = SONG) =
        MusicPageProvider(MutableStateFlow(MusicState(song, status)), copy, MutableStateFlow(true), MutableStateFlow(null), null)
    fun weather(info: WeatherInfo?) = WeatherPageProvider(MutableStateFlow(info), copy, captions, null, null)
    val provider: PageProvider = when (page) {
        DashPage.MENU -> RootMenuPageProvider(
            navigationStop = null,
            entries = MutableStateFlow(listOf(RootMenuEntry.MESSAGE, RootMenuEntry.MUSIC, RootMenuEntry.VOLUME)),
            musicState = MutableStateFlow(MusicState(SONG, PlaybackStatus.PLAYING)),
            navInstruction = null,
            activeCall = null,
            currentWeather = null,
            currentMessage = null,
            pageFactory = { error("the preview opens nothing") },
            copy = copy,
            musicLoadingPageFactory = null,
            messageMenuPageFactory = null,
            routeWriter = routeWriter,
        ).also { it.onItemSelected(1) }
        DashPage.MUSIC -> music(PlaybackStatus.PLAYING)
        DashPage.MUSIC_PAUSED -> music(PlaybackStatus.PAUSED)
        DashPage.MUSIC_UNKNOWN -> music(PlaybackStatus.NONE, TrackMetadata())
        DashPage.ROUTE -> NavigationPageProvider(
            MutableStateFlow(NavInstruction(samples.street, samples.street, "300 m", ManeuverType.TURN_RIGHT)), copy, null, null, navigationStop = null,
            routeWriter = routeWriter,
        )
        DashPage.MESSAGE_ASKED -> MessagePromptPageProvider(message, copy, null, null) { error("the preview opens nothing") }
        DashPage.MESSAGE_READ -> MessagePageProvider(message, copy, null, MutableStateFlow(true), null)
        DashPage.CALL -> CallPageProvider(MutableStateFlow(CallInfo(PERSON, "", CallStatus.RINGING)), copy, null, null)
        DashPage.WEATHER -> weather(WeatherInfo("Santiago", 14, caption = WmoCaption.RAIN, type = WeatherConditionType.RAIN))
        DashPage.WEATHER_EMPTY -> weather(null)
        DashPage.COUNTDOWN -> return CrashCountdownPageProvider.frameOf(0, CrashAlertState.Countdown(countdownSeconds), copy)
    }
    return provider.render(requestId = 0)
}
