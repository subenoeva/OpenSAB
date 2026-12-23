package com.opensab.app.debug.setup

import com.opensab.app.ui.common.DpadDirection
import com.opensab.app.ui.common.DpadGesture
import com.opensab.cluster.PageProvider
import com.opensab.cluster.call.CallPageProvider
import com.opensab.cluster.message.MessagePageProvider
import com.opensab.cluster.message.MessagePromptPageProvider
import com.opensab.cluster.music.MusicPageProvider
import com.opensab.cluster.nav.NavigationPageProvider
import com.opensab.cluster.rootmenu.RootMenuPageProvider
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
import com.opensab.domain.settings.InboundCallMode
import com.opensab.domain.settings.InboundMessageMode
import com.opensab.domain.settings.RootMenuEntry
import com.opensab.domain.speech.SpeechArg
import com.opensab.domain.speech.SpeechRequest
import com.opensab.domain.speech.SpeechToken
import com.opensab.domain.weather.WeatherConditionType
import com.opensab.domain.weather.WeatherInfo
import com.opensab.domain.weather.WmoCaption
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.projection.ActiveIndicator
import com.opensab.sab.protocol.projection.IconId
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
    val caption: String,
    val indicators: Set<ActiveIndicator> = Playing,
    val key: DpadDirection? = null,
    val gesture: DpadGesture = DpadGesture.TAP,
    val spoken: SpeechRequest? = null,
    val isReachable: Boolean = true,
)

private val Playing = setOf(ActiveIndicator.MUSIC)

/** The dash with what is chosen in the step in view, or null on the summary. */
internal fun SetupState.scene(interruption: Interruption): DashScene? = when (step) {
    null -> DashScene(DashPage.MENU, "Arriba y abajo recorren el menú, derecha abre", key = DpadDirection.RIGHT).takeUnless { isSummary }
    SetupStep.CONNECTION ->
        if (isGranted(SetupAsk.BLUETOOTH)) {
            DashScene(
                DashPage.MENU,
                "Mantén derecha unos segundos y el cuadro pasa a OpenSAB",
                key = DpadDirection.RIGHT,
                gesture = DpadGesture.HOLD,
            )
        } else {
            DashScene(DashPage.MENU, "Aquí saldrá OpenSAB cuando permitas el Bluetooth", isReachable = false)
        }
    SetupStep.PHONE -> DashScene(
        DashPage.MENU,
        if (accepted.keepScreenOnWhileRiding) "En marcha, la pantalla del móvil sigue encendida" else "En marcha, la pantalla del móvil se apaga sola",
        spoken = SpeechRequest(SpeechToken.ROOT_MUSIC_PLAYING, SpeechArg.Text(SONG.title)),
    )
    SetupStep.MUSIC -> when {
        isRefused(SetupAsk.MUSIC_ACCESS) -> DashScene(DashPage.MUSIC_UNKNOWN, "Sin leer notificaciones no se sabe qué suena", emptySet())
        draft.startsMusic -> DashScene(DashPage.MUSIC, "Izquierda pausa, derecha pasa de canción", key = DpadDirection.LEFT)
        else -> DashScene(DashPage.MUSIC_PAUSED, "Izquierda la pone en marcha", emptySet(), DpadDirection.LEFT)
    }
    SetupStep.NAVIGATION -> DashScene(DashPage.ROUTE, "La próxima maniobra", setOf(ActiveIndicator.NAVIGATION))
    SetupStep.CALLS -> interrupted(interruption)
    SetupStep.RIDES ->
        if (isRefused(SetupAsk.RIDES)) DashScene(DashPage.WEATHER_EMPTY, "Sin ubicación no hay previsión")
        else DashScene(DashPage.WEATHER, "El tiempo de donde estás")
    SetupStep.CRASH ->
        if (draft.safety.enabled) DashScene(DashPage.COUNTDOWN, "Cualquier botón del manillar la para", key = DpadDirection.LEFT)
        else DashScene(DashPage.MUSIC, "Apagada, el cuadro sigue a lo suyo")
}

/** What is not let through leaves the dash on what it had, with its icon lit. */
private fun SetupState.interrupted(by: Interruption): DashScene {
    // Without the notifications there is nothing to interrupt with, nor a song to show.
    if (isRefused(SetupAsk.CALLS_ACCESS)) return DashScene(DashPage.MUSIC_UNKNOWN, "Sin leer notificaciones no llega nada de esto", emptySet())
    return when (by) {
        Interruption.CALL -> when (draft.inboundCallMode) {
            InboundCallMode.ALERT -> DashScene(
                DashPage.CALL,
                "Derecha contesta, izquierda rechaza",
                setOf(ActiveIndicator.PHONE),
                DpadDirection.RIGHT,
                spoken = SpeechRequest(SpeechToken.CALL_RINGING, SpeechArg.Text(PERSON)),
            )
            InboundCallMode.IGNORE -> DashScene(DashPage.MUSIC, "La llamada solo enciende su icono", Playing + ActiveIndicator.PHONE)
        }
        Interruption.MESSAGE -> when (draft.inboundMessageMode) {
            InboundMessageMode.PROMPT -> DashScene(
                DashPage.MESSAGE_ASKED,
                "Derecha lo lee, izquierda lo deja",
                Playing + ActiveIndicator.MESSAGE,
                DpadDirection.RIGHT,
                spoken = SpeechRequest(SpeechToken.MESSAGE_PROMPT, SpeechArg.Text(PERSON), SpeechArg.Text(APP)),
            )
            InboundMessageMode.READ_DIRECTLY -> DashScene(
                DashPage.MESSAGE_READ,
                "Derecha contesta, izquierda lo cierra",
                Playing + ActiveIndicator.MESSAGE,
                DpadDirection.RIGHT,
                spoken = SpeechRequest(SpeechToken.MESSAGE_READ, SpeechArg.Text(TEXT)),
            )
            InboundMessageMode.IGNORE -> DashScene(DashPage.MUSIC, "El mensaje solo enciende su icono", Playing + ActiveIndicator.MESSAGE)
        }
    }
}

internal const val PERSON = "Marta"
private const val APP = "WhatsApp"
private const val TEXT = "¿Paramos a repostar?"
private val SONG = TrackMetadata("Thunderstruck", "AC/DC")

/** The frame the motorcycle would receive for [page]. */
internal fun frameOf(page: DashPage, countdownSeconds: Int, copy: ClusterTextResolver, captions: WeatherCaptionResolver): ProjectionFrame {
    val message = MutableStateFlow(MessageInfo(PERSON, TEXT, APP))
    fun music(status: PlaybackStatus, song: TrackMetadata = SONG) =
        MusicPageProvider(MutableStateFlow(MusicState(song, status)), copy, MutableStateFlow(true), MutableStateFlow(null), null)
    fun weather(info: WeatherInfo?) = WeatherPageProvider(MutableStateFlow(info), copy, captions, null, null)
    val provider: PageProvider = when (page) {
        DashPage.MENU -> RootMenuPageProvider(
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
        ).also { it.onItemSelected(1) }
        DashPage.MUSIC -> music(PlaybackStatus.PLAYING)
        DashPage.MUSIC_PAUSED -> music(PlaybackStatus.PAUSED)
        DashPage.MUSIC_UNKNOWN -> music(PlaybackStatus.NONE, TrackMetadata())
        DashPage.ROUTE -> NavigationPageProvider(
            MutableStateFlow(NavInstruction("Gira a la derecha", "Calle Mayor", "300 m", ManeuverType.TURN_RIGHT)), copy, null, null,
        )
        DashPage.MESSAGE_ASKED -> MessagePromptPageProvider(message, copy, null, null) { error("the preview opens nothing") }
        DashPage.MESSAGE_READ -> MessagePageProvider(message, copy, null, MutableStateFlow(true), null)
        DashPage.CALL -> CallPageProvider(MutableStateFlow(CallInfo(PERSON, "", CallStatus.RINGING)), copy, null, null)
        DashPage.WEATHER -> weather(WeatherInfo("Santiago", 14, caption = WmoCaption.RAIN, type = WeatherConditionType.RAIN))
        DashPage.WEATHER_EMPTY -> weather(null)
        DashPage.COUNTDOWN -> return countdownFrame(countdownSeconds)
    }
    return provider.render(requestId = 0)
}

/**
 * The page of a crash needs a live alert behind it, so this one is a copy; a test holds it to the original.
 * Its words are the ones the motorcycle gets today, which are English in every language.
 */
private fun countdownFrame(seconds: Int) = ProjectionFrame.LiveScreen(
    requestId = 0,
    headerBgColorId = ColorId.NEGATIVE,
    headerText = "SOS",
    headerTextColorId = ColorId.PURE_WHITE,
    bodyBgColorId = ColorId.NEGATIVE,
    leftActionIconId = IconId.LIVE_ARROW_LEFT,
    leftActionIconTintColorId = ColorId.PURE_BLACK,
    leftActionContentIconId = IconId.LIVE_CANCEL_ONE_BUTTON,
    leftActionContentIconTintColorId = ColorId.PURE_WHITE,
    leftActionBgColorId = ColorId.GREY_DARK,
    rightActionIconId = IconId.IC_NONE,
    rightActionIconTintColorId = null,
    rightActionContentIconId = null,
    rightActionContentIconTintColorId = null,
    rightActionBgColorId = null,
    contentBgColorId = ColorId.GREY_DARK,
    contentIconId = IconId.IC_NONE,
    contentIconTintColorId = null,
    contentTextLine1 = "Crash? Cancel",
    contentTextColorIdLine1 = ColorId.PURE_WHITE,
    contentTextLine2 = "${seconds}s",
    contentTextColorIdLine2 = ColorId.PURE_WHITE,
)
