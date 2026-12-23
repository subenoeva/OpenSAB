package com.opensab.app.debug.setup

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.SupportAgent
import androidx.compose.material.icons.filled.VoiceOverOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.opensab.app.ui.common.signalGreen
import com.opensab.app.ui.permissions.PermissionId
import com.opensab.app.ui.settings.SelectionDialog
import com.opensab.app.ui.settings.SettingsSegmentedTabSelector
import com.opensab.app.ui.settings.SettingsSwitchItem
import com.opensab.app.ui.settings.SettingsValueSelectorItem
import com.opensab.app.ui.settings.appNameFor
import com.opensab.domain.music.MediaAppInfo
import com.opensab.domain.nav.NavigationApp
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.InboundCallMode
import com.opensab.domain.settings.InboundMessageMode
import com.opensab.domain.settings.RidingProfile
import com.opensab.domain.settings.RidingProfilePolicy
import com.opensab.domain.settings.VoiceVerbosity

/** What the person can do in the assistant; the host decides what each one does. */
internal class SetupActions(
    val onEdit: ((AppSettings) -> AppSettings) -> Unit,
    val onProfile: (RidingProfile) -> Unit,
    val onVoice: (VoiceVerbosity) -> Unit,
    val onNext: () -> Unit,
    val onBack: () -> Unit,
    val onOpen: (SetupStep) -> Unit,
    val onAsk: (SetupAsk) -> Unit,
    /** Put aside until later, where it was. */
    val onPause: () -> Unit,
    /** Done with it, to the end or without starting. */
    val onDone: () -> Unit,
    val onAllPermissions: () -> Unit,
)

@Composable
internal fun SetupScreen(state: SetupState, isUpdate: Boolean, players: List<MediaAppInfo>, actions: SetupActions) {
    val window = LocalWindowInfo.current.containerSize
    val density = LocalDensity.current
    val isWide = with(density) { window.width.toDp() >= 600.dp } && window.width > window.height
    val hasLargeText = density.fontScale > 1.3f
    // The picture of the dash is the first thing to go when the controls need its room.
    val hasRoom = !hasLargeText && (isWide || with(density) { window.height.toDp() } >= 700.dp)
    var interruption by rememberSaveable { mutableStateOf(Interruption.MESSAGE) }
    val scene = state.scene(interruption)
    val step = state.step
    val isSplit = isWide && scene != null && !hasLargeText

    val dash: @Composable () -> Unit = {
        if (scene != null) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (hasRoom) DashView(scene, state.draft.safety.normalizedCountdownSeconds())
                CaptionLine(scene)
            }
        }
    }
    val heading: @Composable () -> Unit = {
        when {
            step != null -> Heading(step.question, step.explanation)
            state.isSummary -> SummaryHeading(state)
            else -> Heading(
                if (isUpdate) "Así llega hoy tu móvil al cuadro" else "Tu móvil en el cuadro, a mano desde el manillar",
                if (isUpdate) "Repasa lo que más se nota en marcha. Lo que no toques se queda como lo tienes."
                else "Elige qué te llega en marcha. Todo se cambia luego en Ajustes.",
                MaterialTheme.typography.headlineMedium,
            )
        }
    }
    val body: @Composable ColumnScope.() -> Unit = {
        when {
            step != null -> StepContent(step, scene, state, players, actions) { interruption = it }
            state.isSummary -> Summary(state, players, actions)
        }
    }

    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
        if (state.page > 0) TopLine(state, actions)
        // Keyed by page: each one starts at its top.
        key(state.page) {
            when {
                isSplit -> Row(Modifier.weight(1f).padding(horizontal = 24.dp), Arrangement.spacedBy(24.dp)) {
                    Scrolling(Modifier.weight(1f)) { dash() }
                    // The button goes under what it accepts, and leaves the dash the whole height.
                    Column(Modifier.weight(1f)) {
                        Scrolling(Modifier.weight(1f)) {
                            heading()
                            body()
                        }
                        Footer(state, actions)
                    }
                }
                state.page == 0 -> Scrolling(Modifier.weight(1f).padding(horizontal = 24.dp), 32) {
                    heading()
                    dash()
                }
                else -> {
                    if (hasRoom && scene != null) Column(Modifier.padding(start = 24.dp, end = 24.dp, top = 16.dp)) { dash() }
                    Scrolling(Modifier.weight(1f).padding(horizontal = 24.dp)) {
                        heading()
                        if (!hasRoom) dash()
                        body()
                    }
                }
            }
        }
        if (!isSplit) Footer(state, actions, Modifier.padding(horizontal = 24.dp))
    }
}

/** Fills its place when what it holds is shorter, and scrolls when it is longer. */
@Composable
private fun Scrolling(modifier: Modifier, gap: Int? = null, content: @Composable ColumnScope.() -> Unit) {
    BoxWithConstraints(modifier) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = maxHeight).padding(vertical = 8.dp),
            verticalArrangement = if (gap == null) Arrangement.spacedBy(8.dp) else Arrangement.spacedBy(gap.dp, Alignment.CenterVertically),
            content = content,
        )
    }
}

@Composable
private fun TopLine(state: SetupState, actions: SetupActions) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = actions.onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Atrás") }
        Text(
            text = if (state.isSummary) "Resumen" else "Paso ${state.page} de ${state.steps.size}",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f).padding(start = 4.dp),
        )
        if (!state.isSummary) TextButton(onClick = actions.onPause, Modifier.heightIn(min = 48.dp)) { Text("Seguir luego") }
    }
    LinearProgressIndicator(
        progress = { state.page.toFloat() / (state.steps.size + 1) },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp),
        gapSize = 0.dp,
        drawStopIndicator = {},
    )
}

@Composable
private fun Heading(title: String, text: String?, style: TextStyle = MaterialTheme.typography.headlineSmall) {
    Column(Modifier.padding(vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
        Text(title, Modifier.semantics { heading() }, style = style, fontWeight = FontWeight.Medium)
        if (text != null) Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** One thing to press on every page, and it always goes on. */
@Composable
private fun Footer(state: SetupState, actions: SetupActions, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().padding(vertical = 8.dp), Arrangement.spacedBy(4.dp)) {
        val next = when {
            state.page == 0 -> "Empezar"
            state.isSummary -> "Terminar"
            else -> "Siguiente"
        }
        Button(if (state.isSummary) actions.onDone else actions.onNext, Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text(next) }
        if (state.page == 0) TextButton(actions.onDone, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Ahora no") }
    }
}

@Composable
private fun ColumnScope.StepContent(
    step: SetupStep,
    scene: DashScene?,
    state: SetupState,
    players: List<MediaAppInfo>,
    actions: SetupActions,
    onInterruption: (Interruption) -> Unit,
) {
    when (step) {
        SetupStep.CONNECTION, SetupStep.RIDES -> Unit
        SetupStep.PHONE -> {
            PhoneChoice(state, actions)
            VoiceChoice(state.draft, actions)
        }
        SetupStep.MUSIC -> MusicChoice(state.draft, players, actions)
        SetupStep.NAVIGATION -> NavigationChoice()
        SetupStep.CALLS -> CallsChoice(state.draft, actions, onInterruption)
        SetupStep.CRASH -> CrashChoice(state, actions)
    }
    scene?.spoken?.let { SpokenLine(it, state.draft.voiceVerbosity) }
    if (step == SetupStep.PHONE && !state.isVoiceChosen && RidingProfilePolicy.keepsSilence(state.saved, state.draft.ridingProfile)) {
        Text("Tenías la voz apagada, y así sigue", style = MaterialTheme.typography.bodyMedium)
    }
    val asks = state.asks(step)
    if (asks.isEmpty()) return
    Column {
        for (ask in asks) {
            Hairline()
            Ask(ask, state, actions)
        }
    }
}

@Composable
private fun Hairline() = HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f))

@Composable
private fun PhoneChoice(state: SetupState, actions: SetupActions) {
    Column(Modifier.selectableGroup()) {
        for (profile in RidingProfile.entries) {
            val isSelected = state.draft.ridingProfile == profile
            Row(
                Modifier
                    .fillMaxWidth()
                    .selectable(isSelected, role = Role.RadioButton) { actions.onProfile(profile) }
                    .heightIn(min = 64.dp)
                    .padding(vertical = 8.dp),
                Arrangement.spacedBy(16.dp),
                Alignment.CenterVertically,
            ) {
                RadioButton(isSelected, onClick = null)
                Words(profile.title, if (profile == RidingProfile.MOUNT) "A la vista, en el manillar" else "Guardado, te guías por el cuadro y la voz", Modifier.weight(1f))
            }
        }
    }
}

private val RidingProfile.title: String get() = if (this == RidingProfile.MOUNT) "En un soporte" else "En el bolsillo"

@Composable
private fun Words(title: String, text: String, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
        Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun MusicChoice(settings: AppSettings, players: List<MediaAppInfo>, actions: SetupActions) {
    var isChoosing by rememberSaveable { mutableStateOf(false) }
    SettingsValueSelectorItem(
        title = "Tu app de música",
        value = players.appNameFor(settings.favoriteMediaPackage) ?: ANY_PLAYER,
        subtitle = "La que se abre desde el manillar",
        onClick = { isChoosing = true },
    )
    SettingsSwitchItem(
        title = "Que empiece sola",
        subtitle = if (settings.favoriteMediaPackage == null) "Para eso, elige antes tu app" else "En cuanto el móvil conecta con la moto",
        checked = settings.autoResumeMusicOnConnect,
        onCheckedChange = { on -> actions.onEdit { it.copy(autoResumeMusicOnConnect = on) } },
    )
    if (isChoosing) {
        SelectionDialog(
            title = "Tu app de música",
            options = listOf(null) + players.map { it.packageName },
            selected = settings.favoriteMediaPackage,
            optionLabel = { players.appNameFor(it) ?: ANY_PLAYER },
            onSelect = { app ->
                isChoosing = false
                actions.onEdit { it.copy(favoriteMediaPackage = app) }
            },
            onDismiss = { isChoosing = false },
        )
    }
}

private const val ANY_PLAYER = "La que esté activa"

/** Waits for a second app that can take a route: there is no setting behind it yet, and today it never shows. */
@Composable
private fun NavigationChoice() {
    for (app in NavigationApp.entries) Text(app.packageName, Modifier.padding(vertical = 12.dp))
}

@Composable
private fun CallsChoice(settings: AppSettings, actions: SetupActions, onInterruption: (Interruption) -> Unit) {
    SettingsSegmentedTabSelector(
        title = "Si te escriben",
        subtitle = when (settings.inboundMessageMode) {
            InboundMessageMode.PROMPT -> "Te dice quién es y tú decides"
            InboundMessageMode.READ_DIRECTLY -> "Sale el texto y lo lee en voz alta"
            InboundMessageMode.IGNORE -> "Queda en el menú, para cuando quieras"
        },
        options = InboundMessageMode.entries,
        selected = settings.inboundMessageMode,
        optionLabel = { it.label },
        optionIcon = {
            when (it) {
                InboundMessageMode.PROMPT -> Icons.AutoMirrored.Filled.Chat
                InboundMessageMode.READ_DIRECTLY -> Icons.Default.RecordVoiceOver
                InboundMessageMode.IGNORE -> Icons.Default.NotificationsOff
            }
        },
        onSelect = { mode ->
            onInterruption(Interruption.MESSAGE)
            actions.onEdit { it.copy(inboundMessageMode = mode) }
        },
    )
    SettingsSegmentedTabSelector(
        title = "Si te llaman",
        subtitle = if (settings.inboundCallMode == InboundCallMode.ALERT) "Ves quién es y contestas desde el manillar" else "Queda en el menú mientras suena",
        options = InboundCallMode.entries,
        selected = settings.inboundCallMode,
        optionLabel = { it.label },
        optionIcon = { if (it == InboundCallMode.ALERT) Icons.Default.Call else Icons.Default.NotificationsOff },
        onSelect = { mode ->
            onInterruption(Interruption.CALL)
            actions.onEdit { it.copy(inboundCallMode = mode) }
        },
    )
}

private val InboundMessageMode.label: String
    get() = when (this) {
        InboundMessageMode.PROMPT -> "Pregunta"
        InboundMessageMode.READ_DIRECTLY -> "Lo lee"
        InboundMessageMode.IGNORE -> "No sale"
    }

private val InboundCallMode.label: String get() = if (this == InboundCallMode.ALERT) "Sale" else "No sale"

private val VoiceVerbosity.label: String
    get() = when (this) {
        VoiceVerbosity.NONE -> "Nada"
        VoiceVerbosity.STANDARD -> "Lo justo"
        VoiceVerbosity.ADVANCED -> "Con ayuda"
    }

@Composable
private fun CrashChoice(state: SetupState, actions: SetupActions) {
    val safety = state.draft.safety
    SettingsSwitchItem(
        title = "Detectar caídas",
        subtitle = "Tienes ${safety.normalizedCountdownSeconds()} segundos para parar el aviso",
        checked = safety.enabled,
        onCheckedChange = { on -> actions.onEdit { it.copy(safety = it.safety.copy(enabled = on)) } },
    )
    if (!safety.enabled) return
    OutlinedTextField(
        value = safety.emergencyContactName,
        onValueChange = { name -> actions.onEdit { it.copy(safety = it.safety.copy(emergencyContactName = name)) } },
        label = { Text("A quién avisar") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = safety.emergencyContactPhone,
        onValueChange = { phone -> actions.onEdit { it.copy(safety = it.safety.copy(emergencyContactPhone = phone)) } },
        label = { Text("Su teléfono") },
        supportingText = if (safety.dialablePhone() == null) {
            { Text("Sin teléfono no se avisa a nadie") }
        } else {
            null
        },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun VoiceChoice(settings: AppSettings, actions: SetupActions) {
    SettingsSegmentedTabSelector(
        title = "Cuánto te habla",
        subtitle = when (settings.voiceVerbosity) {
            VoiceVerbosity.NONE -> "Todo se queda en el cuadro"
            VoiceVerbosity.STANDARD -> "Quién llama, quién escribe y el tiempo"
            VoiceVerbosity.ADVANCED -> "Y además, qué hace cada botón"
        },
        options = VoiceVerbosity.entries,
        selected = settings.voiceVerbosity,
        optionLabel = { it.label },
        optionIcon = {
            when (it) {
                VoiceVerbosity.NONE -> Icons.Default.VoiceOverOff
                VoiceVerbosity.STANDARD -> Icons.Default.RecordVoiceOver
                VoiceVerbosity.ADVANCED -> Icons.Default.SupportAgent
            }
        },
        onSelect = { mode -> actions.onVoice(mode) },
    )
}

/** A permission as a quiet row: what for, and a button that says what it allows. */
@Composable
private fun Ask(ask: SetupAsk, state: SetupState, actions: SetupActions) {
    val row = Modifier.fillMaxWidth().heightIn(min = 72.dp).padding(vertical = 8.dp)
    if (state.isGranted(ask)) {
        Row(row, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Text(ask.title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
            Icon(Icons.Default.CheckCircle, contentDescription = "Permitido", Modifier.size(24.dp), MaterialTheme.colorScheme.signalGreen)
        }
        return
    }
    val text = if (state.isRefused(ask)) ask.cost else ask.reason
    val hasLargeText = LocalDensity.current.fontScale > 1.3f
    val button: @Composable () -> Unit = {
        // Its words line up with the edge they are against.
        val padding = if (hasLargeText) PaddingValues(end = 12.dp) else PaddingValues(start = 12.dp)
        TextButton({ actions.onAsk(ask) }, Modifier.heightIn(min = 48.dp), contentPadding = padding) { Text(ask.action) }
    }
    if (hasLargeText) {
        Column(row) {
            Words(ask.title, text)
            button()
        }
    } else {
        Row(row, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Words(ask.title, text, Modifier.weight(1f))
            button()
        }
    }
}

@Composable
private fun SummaryHeading(state: SetupState) {
    val missing = state.pending.size + if (state.lacksContact) 1 else 0
    when (missing) {
        0 -> Heading("Todo listo para salir", "Toca una línea para cambiarla")
        1 -> Heading("Falta una cosa", "Sin ella, parte de esto no funciona")
        else -> Heading("Faltan $missing cosas", "Sin ellas, parte de esto no funciona")
    }
}

@Composable
private fun ColumnScope.Summary(state: SetupState, players: List<MediaAppInfo>, actions: SetupActions) {
    val amber = MaterialTheme.colorScheme.tertiary
    val pending = state.pending
    if (pending.isNotEmpty() || state.lacksContact) {
        Column(Modifier.padding(bottom = 24.dp)) {
            for (ask in pending.filter { it == SetupAsk.BLUETOOTH }) SummaryRow(Icons.Default.Warning, amber, ask.title, ask.cost) { actions.onOpen(ask.step) }
            if (state.lacksContact) SummaryRow(Icons.Default.Warning, amber, "Contacto de emergencia", "Sin teléfono no se avisa a nadie") { actions.onOpen(SetupStep.CRASH) }
            for (ask in pending - SetupAsk.BLUETOOTH) SummaryRow(Icons.Default.Warning, amber, ask.title, ask.cost) { actions.onOpen(ask.step) }
        }
        Text("Así queda", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
    }
    Column {
        for (step in state.steps - SetupStep.CONNECTION) {
            SummaryRow(step.icon, MaterialTheme.colorScheme.onSurfaceVariant, step.shortName, step.summary(state, players)) { actions.onOpen(step) }
        }
    }
    TextButton(onClick = actions.onAllPermissions, Modifier.heightIn(min = 48.dp), contentPadding = PaddingValues(end = 12.dp)) { Text("Ver todos los permisos") }
}

@Composable
private fun SummaryRow(icon: ImageVector, tint: Color, title: String, text: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).heightIn(min = 64.dp).padding(vertical = 8.dp),
        Arrangement.spacedBy(16.dp),
        Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, Modifier.size(24.dp), tint)
        Words(title, text, Modifier.weight(1f))
    }
    Hairline()
}

private fun SetupStep.summary(state: SetupState, players: List<MediaAppInfo>): String {
    val settings = state.saved
    return when (this) {
        SetupStep.CONNECTION, SetupStep.NAVIGATION -> ""
        SetupStep.PHONE -> (settings.ridingProfile?.title ?: "Sin elegir") + when (settings.voiceVerbosity) {
            VoiceVerbosity.NONE -> ", sin voz"
            VoiceVerbosity.STANDARD -> ", voz con lo justo"
            VoiceVerbosity.ADVANCED -> ", voz con ayuda"
        }
        SetupStep.MUSIC -> (players.appNameFor(settings.favoriteMediaPackage) ?: ANY_PLAYER) +
            if (settings.startsMusic) ", empieza sola" else ", no empieza sola"
        SetupStep.CALLS -> {
            val messages = when (settings.inboundMessageMode) {
                InboundMessageMode.PROMPT -> "Pregunta antes de leer"
                InboundMessageMode.READ_DIRECTLY -> "Lee los mensajes"
                InboundMessageMode.IGNORE -> "Los mensajes no salen"
            }
            "$messages, ${if (settings.inboundCallMode == InboundCallMode.ALERT) "avisa de llamadas" else "las llamadas no salen"}"
        }
        SetupStep.RIDES -> if (PermissionId.LOCATION_RIDES in state.granted) "Diario y previsión" else "Sin ubicación"
        SetupStep.CRASH -> when {
            !settings.safety.enabled -> "Apagada"
            state.sosProblems.isNotEmpty() -> "Encendida, pero no avisaría a nadie"
            else -> "Avisa a ${settings.safety.emergencyContactName.ifBlank { settings.safety.emergencyContactPhone }}"
        }
    }
}
