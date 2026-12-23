package com.opensab.app.debug.setup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.foundation.selection.selectableGroup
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
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.opensab.app.R
import com.opensab.app.ui.common.OpenSabCard
import com.opensab.app.ui.common.PermissionNotice
import com.opensab.app.ui.common.signalGreen
import com.opensab.app.ui.permissions.PermissionId
import com.opensab.app.ui.settings.Outcome
import com.opensab.app.ui.settings.ProfileOption
import com.opensab.app.ui.settings.SelectionDialog
import com.opensab.app.ui.settings.SettingsHubDivider
import com.opensab.app.ui.settings.SettingsHubRow
import com.opensab.app.ui.settings.SettingsSegmentedTabSelector
import com.opensab.app.ui.settings.SettingsSwitchItem
import com.opensab.app.ui.settings.SettingsValueSelectorItem
import com.opensab.app.ui.settings.appNameFor
import com.opensab.app.ui.settings.descriptionRes
import com.opensab.app.ui.settings.localizedDescription
import com.opensab.app.ui.settings.localizedLabel
import com.opensab.app.ui.settings.safetySummary
import com.opensab.domain.music.MediaAppInfo
import com.opensab.domain.nav.NavigationApp
import com.opensab.domain.safety.SosProblem
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.InboundCallMode
import com.opensab.domain.settings.InboundMessageMode
import com.opensab.domain.settings.RidingProfile
import com.opensab.domain.settings.VoiceVerbosity

/** What the person can do in the assistant; the host decides what each one does. */
internal class SetupActions(
    val onEdit: ((AppSettings) -> AppSettings) -> Unit,
    val onNext: () -> Unit,
    val onSkip: () -> Unit,
    val onBack: () -> Unit,
    val onOpen: (SetupStep) -> Unit,
    val onAsk: (SetupAsk) -> Unit,
    val onLeave: () -> Unit,
    val onAllPermissions: () -> Unit,
)

@Composable
internal fun SetupScreen(state: SetupState, isUpdate: Boolean, players: List<MediaAppInfo>, actions: SetupActions) {
    val window = LocalWindowInfo.current.containerSize
    val isWide = with(LocalDensity.current) { window.width.toDp() >= 600.dp } && window.width > window.height
    val step = state.step
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
        if (state.page > 0) TopLine(state, actions)
        val heading: @Composable () -> Unit = {
            when {
                step != null -> Heading(step.question, step.explanation, hint(isUpdate))
                state.isSummary -> Heading("Listo", "Así queda OpenSAB. Toca una fila para cambiarla.")
                isUpdate -> Heading(
                    "¿Revisamos tu configuración?",
                    "Estos son los ajustes que más se notan en marcha, como los tienes ahora. Lo que no toques se queda igual.",
                )
                else -> Heading(
                    "Deja OpenSAB a tu gusto",
                    "Son ${state.steps.size} pasos cortos. Puedes saltar cualquiera y cambiarlo todo después en Ajustes.",
                )
            }
        }
        val body: @Composable ColumnScope.() -> Unit = {
            when {
                step != null -> StepContent(step, state, players, actions)
                state.isSummary -> Summary(state, players, actions)
                else -> Contents(state.steps)
            }
        }
        // Keyed by page: each one starts at its top.
        key(state.page) {
            if (isWide) {
                Row(Modifier.weight(1f).padding(horizontal = 16.dp), Arrangement.spacedBy(24.dp)) {
                    Column(Modifier.weight(0.4f).verticalScroll(rememberScrollState()).padding(vertical = 8.dp)) { heading() }
                    Column(
                        Modifier.weight(0.6f).verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
                        Arrangement.spacedBy(12.dp),
                        content = body,
                    )
                }
            } else {
                Column(
                    Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
                    Arrangement.spacedBy(12.dp),
                ) {
                    heading()
                    body()
                }
            }
        }
        Footer(state, actions)
    }
}

private fun hint(isUpdate: Boolean): String? = "Así lo tienes ahora. Si no tocas nada, se queda igual.".takeIf { isUpdate }

@Composable
private fun TopLine(state: SetupState, actions: SetupActions) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = actions.onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Atrás") }
        Text(
            text = if (state.isSummary) "Resumen" else "Paso ${state.page} de ${state.steps.size}",
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.weight(1f),
        )
        if (!state.isSummary) TextButton(onClick = actions.onLeave) { Text("Seguir luego") }
    }
    LinearProgressIndicator(
        progress = { state.page.toFloat() / (state.steps.size + 1) },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
    )
}

@Composable
private fun Heading(title: String, text: String, hint: String? = null) {
    Column(Modifier.padding(vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
        Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (hint != null) Text(hint, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun Footer(state: SetupState, actions: SetupActions) {
    val next = when {
        state.page == 0 -> "Empezar"
        state.isSummary -> "Terminar"
        state.hasChanges -> "Guardar y seguir"
        else -> "Siguiente"
    }
    val skip = when {
        state.page == 0 -> "Ahora no"
        state.isSummary -> null
        else -> "Saltar"
    }
    val onSkip = if (state.page == 0) actions.onLeave else actions.onSkip
    val onNext = if (state.isSummary) actions.onLeave else actions.onNext
    val area = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
    if (LocalDensity.current.fontScale > 1.3f && LocalWindowInfo.current.containerSize.run { height > width }) {
        Column(area) {
            Button(onNext, Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text(next) }
            if (skip != null) TextButton(onSkip, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(skip) }
        }
    } else {
        Row(area, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            if (skip != null) TextButton(onSkip, Modifier.heightIn(min = 48.dp)) { Text(skip) }
            Button(onNext, Modifier.weight(1f).heightIn(min = 52.dp)) { Text(next) }
        }
    }
}

@Composable
private fun Contents(steps: List<SetupStep>) {
    OpenSabCard {
        Column(Modifier.padding(16.dp), Arrangement.spacedBy(16.dp)) {
            for (step in steps) {
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(step.icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Text(step.shortName, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }
}

@Composable
private fun ColumnScope.StepContent(step: SetupStep, state: SetupState, players: List<MediaAppInfo>, actions: SetupActions) {
    val draft = state.draft
    when (step) {
        SetupStep.CONNECTION -> Unit
        SetupStep.PHONE -> Card { PhoneChoice(state, actions) }
        SetupStep.MUSIC -> Card { MusicChoice(draft, players, actions) }
        SetupStep.NAVIGATION -> Card { NavigationChoice() }
        SetupStep.CALLS -> {
            Card { CallsChoice(draft, actions) }
            if (SetupAsk.MUSIC_ACCESS in state.refused) Notice(SetupAsk.CALLS_ACCESS.cost + " Falta el acceso a notificaciones.")
        }
        SetupStep.CRASH -> Card { CrashChoice(state, actions) }
    }
    for (ask in state.asks(step)) Ask(ask, state, actions)
}

@Composable
private fun Card(content: @Composable ColumnScope.() -> Unit) {
    OpenSabCard { Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), content = content) }
}

@Composable
private fun PhoneChoice(state: SetupState, actions: SetupActions) {
    Column(Modifier.selectableGroup()) {
        for (profile in RidingProfile.entries) {
            ProfileOption(profile, state.draft.ridingProfile == profile) { actions.onEdit { it.copy(ridingProfile = profile) } }
        }
    }
    if (state.hasChanges) {
        Column(Modifier.padding(vertical = 8.dp), Arrangement.spacedBy(4.dp)) {
            Outcome(state.saved, state.draft.ridingProfile, SetupState.PROFILE_OFFERS)
        }
    }
}

@Composable
private fun MusicChoice(settings: AppSettings, players: List<MediaAppInfo>, actions: SetupActions) {
    var isChoosing by rememberSaveable { mutableStateOf(false) }
    val systemPlayer = stringResource(R.string.media_player_system_default)
    SettingsValueSelectorItem(
        title = stringResource(R.string.settings_fav_music_player_title),
        value = players.appNameFor(settings.favoriteMediaPackage) ?: systemPlayer,
        subtitle = stringResource(R.string.settings_fav_music_player_desc),
        onClick = { isChoosing = true },
    )
    SettingsSwitchItem(
        title = stringResource(R.string.settings_auto_resume_title),
        subtitle = stringResource(R.string.settings_auto_resume_desc),
        checked = settings.autoResumeMusicOnConnect,
        onCheckedChange = { on -> actions.onEdit { it.copy(autoResumeMusicOnConnect = on) } },
    )
    if (isChoosing) {
        SelectionDialog(
            title = stringResource(R.string.settings_fav_music_player_title),
            options = listOf(null) + players.map { it.packageName },
            selected = settings.favoriteMediaPackage,
            optionLabel = { players.appNameFor(it) ?: systemPlayer },
            onSelect = { app ->
                isChoosing = false
                actions.onEdit { it.copy(favoriteMediaPackage = app) }
            },
            onDismiss = { isChoosing = false },
        )
    }
}

/** Waits for a second app that can take a route: there is no setting behind it yet, and today it never shows. */
@Composable
private fun NavigationChoice() {
    for (app in NavigationApp.entries) Text(app.packageName, Modifier.padding(vertical = 12.dp))
}

@Composable
private fun CallsChoice(settings: AppSettings, actions: SetupActions) {
    SettingsSegmentedTabSelector(
        title = stringResource(R.string.settings_inbound_calls_title),
        subtitle = stringResource(
            when (settings.inboundCallMode) {
                InboundCallMode.ALERT -> R.string.settings_inbound_calls_alert_desc
                InboundCallMode.IGNORE -> R.string.settings_inbound_calls_ignore_desc
            }
        ),
        options = InboundCallMode.entries,
        selected = settings.inboundCallMode,
        optionLabel = { stringResource(if (it == InboundCallMode.ALERT) R.string.settings_inbound_calls_alert else R.string.settings_inbound_calls_ignore) },
        optionIcon = { if (it == InboundCallMode.ALERT) Icons.Default.Call else Icons.Default.NotificationsOff },
        onSelect = { mode -> actions.onEdit { it.copy(inboundCallMode = mode) } },
    )
    SettingsSegmentedTabSelector(
        title = stringResource(R.string.settings_inbound_messages_title),
        subtitle = stringResource(
            when (settings.inboundMessageMode) {
                InboundMessageMode.PROMPT -> R.string.settings_inbound_messages_prompt_desc
                InboundMessageMode.READ_DIRECTLY -> R.string.settings_inbound_messages_read_desc
                InboundMessageMode.IGNORE -> R.string.settings_inbound_messages_ignore_desc
            }
        ),
        options = InboundMessageMode.entries,
        selected = settings.inboundMessageMode,
        optionLabel = { it.label() },
        optionIcon = {
            when (it) {
                InboundMessageMode.PROMPT -> Icons.AutoMirrored.Filled.Chat
                InboundMessageMode.READ_DIRECTLY -> Icons.Default.RecordVoiceOver
                InboundMessageMode.IGNORE -> Icons.Default.NotificationsOff
            }
        },
        onSelect = { mode -> actions.onEdit { it.copy(inboundMessageMode = mode) } },
    )
    SettingsSegmentedTabSelector(
        title = stringResource(R.string.settings_voice_verbosity_title),
        subtitle = settings.voiceVerbosity.localizedDescription(),
        options = VoiceVerbosity.entries,
        selected = settings.voiceVerbosity,
        optionLabel = { it.localizedLabel() },
        optionIcon = {
            when (it) {
                VoiceVerbosity.NONE -> Icons.Default.VoiceOverOff
                VoiceVerbosity.STANDARD -> Icons.Default.RecordVoiceOver
                VoiceVerbosity.ADVANCED -> Icons.Default.SupportAgent
            }
        },
        onSelect = { mode -> actions.onEdit { it.copy(voiceVerbosity = mode) } },
    )
}

@Composable
private fun InboundMessageMode.label(): String = stringResource(
    when (this) {
        InboundMessageMode.PROMPT -> R.string.settings_inbound_messages_prompt
        InboundMessageMode.READ_DIRECTLY -> R.string.settings_inbound_messages_read
        InboundMessageMode.IGNORE -> R.string.settings_inbound_messages_ignore
    }
)

@Composable
private fun CrashChoice(state: SetupState, actions: SetupActions) {
    val safety = state.draft.safety
    SettingsSwitchItem(
        title = stringResource(R.string.settings_safety_enable_title),
        subtitle = "Cuenta atrás de ${safety.normalizedCountdownSeconds()} segundos antes de avisar",
        checked = safety.enabled,
        onCheckedChange = { on -> actions.onEdit { it.copy(safety = it.safety.copy(enabled = on)) } },
    )
    if (!safety.enabled) return
    OutlinedTextField(
        value = safety.emergencyContactName,
        onValueChange = { name -> actions.onEdit { it.copy(safety = it.safety.copy(emergencyContactName = name)) } },
        label = { Text(stringResource(R.string.settings_safety_contact_name_label)) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = safety.emergencyContactPhone,
        onValueChange = { phone -> actions.onEdit { it.copy(safety = it.safety.copy(emergencyContactPhone = phone)) } },
        label = { Text(stringResource(R.string.settings_safety_contact_phone_label)) },
        supportingText = if (safety.dialablePhone() == null) {
            { Text("Sin un teléfono no se avisaría a nadie.") }
        } else {
            null
        },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
    )
}

@Composable
private fun Ask(ask: SetupAsk, state: SetupState, actions: SetupActions) {
    if (state.isGranted(ask)) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Icon(Icons.Default.CheckCircle, contentDescription = "Concedido", tint = MaterialTheme.colorScheme.signalGreen)
            Text(ask.title)
        }
        return
    }
    val isRefused = ask in state.refused
    PermissionNotice(
        title = ask.title,
        body = if (isRefused) "Sin conceder. ${ask.cost} Puedes seguir igualmente." else ask.reason,
        action = if (isRefused) "Volver a pedirlo" else stringResource(R.string.permission_grant_button),
        onAction = { actions.onAsk(ask) },
    )
}

@Composable
private fun Notice(text: String) {
    Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Icon(Icons.Default.Warning, contentDescription = null, modifier = Modifier.size(20.dp), tint = MaterialTheme.colorScheme.tertiary)
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun ColumnScope.Summary(state: SetupState, players: List<MediaAppInfo>, actions: SetupActions) {
    val chosen = state.steps - SetupStep.CONNECTION
    OpenSabCard {
        Column {
            chosen.forEachIndexed { index, step ->
                if (index > 0) SettingsHubDivider()
                SettingsHubRow(
                    icon = step.icon,
                    title = step.shortName,
                    subtitle = step.summary(state.saved, players, state),
                    onClick = { actions.onOpen(step) },
                )
            }
        }
    }
    val pending = state.pending
    val problems = state.sosProblems
    if (pending.isNotEmpty() || problems.isNotEmpty()) {
        Text("Lo que falta", Modifier.padding(top = 8.dp).semantics { heading() }, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        OpenSabCard {
            Column {
                val rows = problems.filter { problem -> pending.none { it == SetupAsk.SOS } || problem != SosProblem.SMS_NOT_ALLOWED }
                for (problem in rows) {
                    SettingsHubRow(Icons.Default.Warning, "Contacto de emergencia", stringResource(problem.descriptionRes()), { actions.onOpen(SetupStep.CRASH) })
                    SettingsHubDivider()
                }
                pending.forEachIndexed { index, ask ->
                    if (index > 0) SettingsHubDivider()
                    SettingsHubRow(ask.step.icon, ask.shortName, ask.cost, { actions.onOpen(ask.step) })
                }
            }
        }
    }
    if (PermissionId.LOCATION_RIDES !in state.granted) {
        Text(
            "El tiempo y el diario de rutas necesitan la ubicación. Está en Ajustes › Permisos, con el resto.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    TextButton(onClick = actions.onAllPermissions) { Text("Ver todos los permisos") }
}

@Composable
private fun SetupStep.summary(settings: AppSettings, players: List<MediaAppInfo>, state: SetupState): String {
    val now = when (this) {
        SetupStep.CONNECTION, SetupStep.NAVIGATION -> ""
        SetupStep.PHONE -> stringResource(
            when (settings.ridingProfile) {
                RidingProfile.MOUNT -> R.string.riding_profile_mount
                RidingProfile.POCKET -> R.string.riding_profile_pocket
                null -> R.string.riding_profile_none
            }
        )
        SetupStep.MUSIC -> (players.appNameFor(settings.favoriteMediaPackage) ?: "El reproductor activo") +
            if (settings.autoResumeMusicOnConnect) " · arranca al conectar" else " · no arranca sola"
        SetupStep.CALLS -> {
            val calls = stringResource(if (settings.inboundCallMode == InboundCallMode.ALERT) R.string.settings_inbound_calls_alert else R.string.settings_inbound_calls_ignore)
            "Llamadas: ${calls.lowercase()} · Mensajes: ${settings.inboundMessageMode.label().lowercase()} · Voz: ${settings.voiceVerbosity.localizedLabel().lowercase()}"
        }
        SetupStep.CRASH -> stringResource(
            safetySummary(settings.safety.enabled, state.sosProblems),
            settings.safety.emergencyContactName.ifBlank { settings.safety.emergencyContactPhone },
        )
    }
    return if (this in state.skipped) "$now\nSaltado: sin cambios" else now
}
