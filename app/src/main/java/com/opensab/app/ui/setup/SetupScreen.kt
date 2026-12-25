package com.opensab.app.ui.setup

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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.opensab.app.R
import com.opensab.app.ui.common.signalGreen
import com.opensab.app.ui.permissions.PermissionId
import com.opensab.app.ui.settings.SelectionDialog
import com.opensab.app.ui.settings.SettingsSegmentedTabSelector
import com.opensab.app.ui.settings.SettingsSwitchItem
import com.opensab.app.ui.settings.SettingsValueSelectorItem
import com.opensab.app.ui.settings.appNameFor
import com.opensab.domain.music.MediaAppInfo
import com.opensab.domain.nav.NavigationReaders
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.InboundCallMode
import com.opensab.domain.settings.InboundMessageMode
import com.opensab.domain.settings.RidingProfile
import com.opensab.domain.settings.RidingProfilePolicy
import com.opensab.domain.settings.VoiceVerbosity

@Composable
internal fun SetupScreen(state: SetupState, players: List<MediaAppInfo>, onIntent: (SetupUiIntent) -> Unit) {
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
            step != null -> Heading(stringResource(step.question), step.explanation?.let { stringResource(it) })
            state.isSummary -> SummaryHeading(state)
            else -> Heading(
                stringResource(if (state.isReview) R.string.setup_review_title else R.string.setup_welcome_title),
                stringResource(if (state.isReview) R.string.setup_review_text else R.string.setup_welcome_text),
                MaterialTheme.typography.headlineMedium,
            )
        }
    }
    val body: @Composable ColumnScope.() -> Unit = {
        when {
            step != null -> StepContent(step, scene, state, players, onIntent) { interruption = it }
            state.isSummary -> Summary(state, players, onIntent)
        }
    }

    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
        if (state.page > 0) TopLine(state, onIntent)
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
                        Footer(state, onIntent)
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
        if (!isSplit) Footer(state, onIntent, Modifier.padding(horizontal = 24.dp))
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
private fun TopLine(state: SetupState, onIntent: (SetupUiIntent) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { onIntent(SetupUiIntent.Back(state.page)) }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.cd_back)) }
        Text(
            text = if (state.isSummary) stringResource(R.string.setup_summary)
            else stringResource(R.string.setup_step, state.page, state.steps.size),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f).padding(start = 4.dp),
        )
        if (!state.isSummary) TextButton(onClick = { onIntent(SetupUiIntent.Pause) }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.setup_later)) }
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
private fun Footer(state: SetupState, onIntent: (SetupUiIntent) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().padding(vertical = 8.dp), Arrangement.spacedBy(4.dp)) {
        val next = when {
            state.page == 0 -> R.string.setup_start
            state.isSummary -> R.string.setup_finish
            else -> R.string.setup_next
        }
        Button({ onIntent(if (state.isSummary) SetupUiIntent.Finish else SetupUiIntent.Next(state.page)) }, Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text(stringResource(next)) }
        if (state.page == 0) TextButton({ onIntent(SetupUiIntent.Finish) }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(R.string.setup_not_now)) }
    }
}

@Composable
private fun ColumnScope.StepContent(
    step: SetupStep,
    scene: DashScene?,
    state: SetupState,
    players: List<MediaAppInfo>,
    onIntent: (SetupUiIntent) -> Unit,
    onInterruption: (Interruption) -> Unit,
) {
    when (step) {
        SetupStep.CONNECTION, SetupStep.RIDES -> Unit
        SetupStep.PHONE -> {
            PhoneChoice(state, onIntent)
            VoiceChoice(state.draft, onIntent)
        }
        SetupStep.MUSIC -> MusicChoice(state.draft, players, onIntent)
        SetupStep.NAVIGATION -> NavigationChoice(state.draft, onIntent)
        SetupStep.CALLS -> CallsChoice(state.draft, onIntent, onInterruption)
        SetupStep.CRASH -> CrashChoice(state, onIntent)
    }
    scene?.spoken?.let { SpokenLine(it, state.draft.voiceVerbosity) }
    if (step == SetupStep.PHONE && !state.isVoiceChosen && RidingProfilePolicy.keepsSilence(state.saved, state.draft.ridingProfile)) {
        Text(stringResource(R.string.setup_voice_kept), style = MaterialTheme.typography.bodyMedium)
    }
    val asks = state.asks(step)
    if (asks.isEmpty()) return
    Column {
        for (ask in asks) {
            Hairline()
            Ask(ask, state, onIntent)
        }
    }
}

@Composable
private fun Hairline() = HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f))

@Composable
private fun PhoneChoice(state: SetupState, onIntent: (SetupUiIntent) -> Unit) {
    Column(Modifier.selectableGroup()) {
        for (profile in RidingProfile.entries) {
            val isSelected = state.draft.ridingProfile == profile
            Row(
                Modifier
                    .fillMaxWidth()
                    .selectable(isSelected, role = Role.RadioButton) { onIntent(SetupUiIntent.ChooseProfile(profile)) }
                    .heightIn(min = 64.dp)
                    .padding(vertical = 8.dp),
                Arrangement.spacedBy(16.dp),
                Alignment.CenterVertically,
            ) {
                RadioButton(isSelected, onClick = null)
                Words(stringResource(profile.title), stringResource(profile.text), Modifier.weight(1f))
            }
        }
    }
}

private val RidingProfile.title: Int get() = if (this == RidingProfile.MOUNT) R.string.setup_mount else R.string.setup_pocket
private val RidingProfile.text: Int get() = if (this == RidingProfile.MOUNT) R.string.setup_mount_text else R.string.setup_pocket_text

@Composable
private fun Words(title: String, text: String, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
        Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun MusicChoice(settings: AppSettings, players: List<MediaAppInfo>, onIntent: (SetupUiIntent) -> Unit) {
    var isChoosing by rememberSaveable { mutableStateOf(false) }
    SettingsValueSelectorItem(
        title = stringResource(R.string.setup_player),
        value = players.appNameFor(settings.favoriteMediaPackage) ?: stringResource(R.string.setup_any_player),
        subtitle = stringResource(R.string.setup_player_text),
        onClick = { isChoosing = true },
    )
    SettingsSwitchItem(
        title = stringResource(R.string.setup_music_starts),
        subtitle = stringResource(
            if (settings.favoriteMediaPackage == null) R.string.setup_music_starts_needs_player else R.string.setup_music_starts_text
        ),
        checked = settings.autoResumeMusicOnConnect,
        onCheckedChange = { on -> onIntent(SetupUiIntent.Edit { it.copy(autoResumeMusicOnConnect = on) }) },
    )
    if (isChoosing) {
        SelectionDialog(
            title = stringResource(R.string.setup_player),
            options = listOf(null) + players.map { it.packageName },
            selected = settings.favoriteMediaPackage,
            optionLabel = { players.appNameFor(it) ?: stringResource(R.string.setup_any_player) },
            onSelect = { app ->
                isChoosing = false
                onIntent(SetupUiIntent.Edit { it.copy(favoriteMediaPackage = app) })
            },
            onDismiss = { isChoosing = false },
        )
    }
}

/** Any app with a reader works, with nothing to choose between them. */
@Composable
private fun NavigationChoice(settings: AppSettings, onIntent: (SetupUiIntent) -> Unit) {
    SettingsSwitchItem(
        title = stringResource(R.string.setup_turns),
        subtitle = stringResource(R.string.setup_turns_text, NavigationReaders.all.flatMap { it.appNames }.joinToString(", ")),
        checked = settings.interceptGpsNotifications,
        onCheckedChange = { on -> onIntent(SetupUiIntent.Edit { it.copy(interceptGpsNotifications = on) }) },
    )
}

@Composable
private fun CallsChoice(settings: AppSettings, onIntent: (SetupUiIntent) -> Unit, onInterruption: (Interruption) -> Unit) {
    SettingsSegmentedTabSelector(
        title = stringResource(R.string.setup_messages),
        subtitle = stringResource(
            when (settings.inboundMessageMode) {
                InboundMessageMode.PROMPT -> R.string.setup_messages_asked_text
                InboundMessageMode.READ_DIRECTLY -> R.string.setup_messages_read_text
                InboundMessageMode.IGNORE -> R.string.setup_messages_ignored_text
            }
        ),
        options = InboundMessageMode.entries,
        selected = settings.inboundMessageMode,
        optionLabel = { stringResource(it.label) },
        optionIcon = {
            when (it) {
                InboundMessageMode.PROMPT -> Icons.AutoMirrored.Filled.Chat
                InboundMessageMode.READ_DIRECTLY -> Icons.Default.RecordVoiceOver
                InboundMessageMode.IGNORE -> Icons.Default.NotificationsOff
            }
        },
        onSelect = { mode ->
            onInterruption(Interruption.MESSAGE)
            onIntent(SetupUiIntent.Edit { it.copy(inboundMessageMode = mode) })
        },
    )
    SettingsSegmentedTabSelector(
        title = stringResource(R.string.setup_calls),
        subtitle = stringResource(
            if (settings.inboundCallMode == InboundCallMode.ALERT) R.string.setup_calls_shown_text else R.string.setup_calls_ignored_text
        ),
        options = InboundCallMode.entries,
        selected = settings.inboundCallMode,
        optionLabel = { stringResource(it.label) },
        optionIcon = { if (it == InboundCallMode.ALERT) Icons.Default.Call else Icons.Default.NotificationsOff },
        onSelect = { mode ->
            onInterruption(Interruption.CALL)
            onIntent(SetupUiIntent.Edit { it.copy(inboundCallMode = mode) })
        },
    )
}

private val InboundMessageMode.label: Int
    get() = when (this) {
        InboundMessageMode.PROMPT -> R.string.setup_messages_asked
        InboundMessageMode.READ_DIRECTLY -> R.string.setup_messages_read
        InboundMessageMode.IGNORE -> R.string.setup_hidden
    }

private val InboundCallMode.label: Int get() = if (this == InboundCallMode.ALERT) R.string.setup_shown else R.string.setup_hidden

private val VoiceVerbosity.label: Int
    get() = when (this) {
        VoiceVerbosity.NONE -> R.string.setup_voice_none
        VoiceVerbosity.STANDARD -> R.string.setup_voice_standard
        VoiceVerbosity.ADVANCED -> R.string.setup_voice_advanced
    }

@Composable
private fun CrashChoice(state: SetupState, onIntent: (SetupUiIntent) -> Unit) {
    val safety = state.draft.safety
    SettingsSwitchItem(
        title = stringResource(R.string.setup_crash),
        subtitle = stringResource(R.string.setup_crash_text, safety.normalizedCountdownSeconds()),
        checked = safety.enabled,
        onCheckedChange = { on -> onIntent(SetupUiIntent.Edit { it.copy(safety = it.safety.copy(enabled = on)) }) },
    )
    if (!safety.enabled) return
    OutlinedTextField(
        value = safety.emergencyContactName,
        onValueChange = { name -> onIntent(SetupUiIntent.Edit { it.copy(safety = it.safety.copy(emergencyContactName = name)) }) },
        label = { Text(stringResource(R.string.setup_contact_name)) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = safety.emergencyContactPhone,
        onValueChange = { phone -> onIntent(SetupUiIntent.Edit { it.copy(safety = it.safety.copy(emergencyContactPhone = phone)) }) },
        label = { Text(stringResource(R.string.setup_contact_phone)) },
        supportingText = if (safety.dialablePhone() == null) {
            { Text(stringResource(R.string.setup_no_contact)) }
        } else {
            null
        },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun VoiceChoice(settings: AppSettings, onIntent: (SetupUiIntent) -> Unit) {
    SettingsSegmentedTabSelector(
        title = stringResource(R.string.setup_voice),
        subtitle = stringResource(
            when (settings.voiceVerbosity) {
                VoiceVerbosity.NONE -> R.string.setup_voice_none_text
                VoiceVerbosity.STANDARD -> R.string.setup_voice_standard_text
                VoiceVerbosity.ADVANCED -> R.string.setup_voice_advanced_text
            }
        ),
        options = VoiceVerbosity.entries,
        selected = settings.voiceVerbosity,
        optionLabel = { stringResource(it.label) },
        optionIcon = {
            when (it) {
                VoiceVerbosity.NONE -> Icons.Default.VoiceOverOff
                VoiceVerbosity.STANDARD -> Icons.Default.RecordVoiceOver
                VoiceVerbosity.ADVANCED -> Icons.Default.SupportAgent
            }
        },
        onSelect = { mode -> onIntent(SetupUiIntent.ChooseVoice(mode)) },
    )
}

/** A permission as a quiet row: what for, and a button that says what it allows. */
@Composable
private fun Ask(ask: SetupAsk, state: SetupState, onIntent: (SetupUiIntent) -> Unit) {
    val row = Modifier.fillMaxWidth().heightIn(min = 72.dp).padding(vertical = 8.dp)
    if (state.isGranted(ask)) {
        Row(row, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Text(stringResource(ask.title), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
            Icon(Icons.Default.CheckCircle, contentDescription = stringResource(R.string.setup_allowed), Modifier.size(24.dp), MaterialTheme.colorScheme.signalGreen)
        }
        return
    }
    val text = stringResource(if (state.isRefused(ask)) state.costOf(ask) else ask.reason)
    val hasLargeText = LocalDensity.current.fontScale > 1.3f
    val button: @Composable () -> Unit = {
        // Its words line up with the edge they are against.
        val padding = if (hasLargeText) PaddingValues(end = 12.dp) else PaddingValues(start = 12.dp)
        TextButton({ onIntent(SetupUiIntent.Ask(ask)) }, Modifier.heightIn(min = 48.dp), contentPadding = padding) { Text(stringResource(ask.action)) }
    }
    if (hasLargeText) {
        Column(row) {
            Words(stringResource(ask.title), text)
            button()
        }
    } else {
        Row(row, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Words(stringResource(ask.title), text, Modifier.weight(1f))
            button()
        }
    }
}

@Composable
private fun SummaryHeading(state: SetupState) {
    val missing = state.pending.size + if (state.lacksContact) 1 else 0
    if (missing == 0) {
        Heading(stringResource(R.string.setup_ready), stringResource(R.string.setup_ready_text))
    } else {
        Heading(pluralStringResource(R.plurals.setup_missing, missing, missing), stringResource(R.string.setup_missing_text))
    }
}

@Composable
private fun ColumnScope.Summary(state: SetupState, players: List<MediaAppInfo>, onIntent: (SetupUiIntent) -> Unit) {
    val amber = MaterialTheme.colorScheme.tertiary
    val pending = state.pending
    if (pending.isNotEmpty() || state.lacksContact) {
        Column(Modifier.padding(bottom = 24.dp)) {
            for (ask in pending.filter { it == SetupAsk.BLUETOOTH }) SummaryRow(Icons.Default.Warning, amber, stringResource(ask.title), stringResource(state.costOf(ask))) { onIntent(SetupUiIntent.GoTo(ask.step)) }
            if (state.lacksContact) SummaryRow(Icons.Default.Warning, amber, stringResource(R.string.setup_contact), stringResource(R.string.setup_no_contact)) { onIntent(SetupUiIntent.GoTo(SetupStep.CRASH)) }
            for (ask in pending - SetupAsk.BLUETOOTH) SummaryRow(Icons.Default.Warning, amber, stringResource(ask.title), stringResource(state.costOf(ask))) { onIntent(SetupUiIntent.GoTo(ask.step)) }
        }
        Text(stringResource(R.string.setup_chosen), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
    }
    Column {
        for (step in state.steps - SetupStep.CONNECTION) {
            SummaryRow(step.icon, MaterialTheme.colorScheme.onSurfaceVariant, stringResource(step.shortName), step.summary(state, players)) { onIntent(SetupUiIntent.GoTo(step)) }
        }
    }
    TextButton(onClick = { onIntent(SetupUiIntent.SeePermissions) }, Modifier.heightIn(min = 48.dp), contentPadding = PaddingValues(end = 12.dp)) { Text(stringResource(R.string.setup_all_permissions)) }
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

@Composable
private fun SetupStep.summary(state: SetupState, players: List<MediaAppInfo>): String {
    val settings = state.saved
    val parts = when (this) {
        SetupStep.CONNECTION -> emptyList()
        SetupStep.PHONE -> listOf(
            settings.ridingProfile?.title ?: R.string.setup_sum_unchosen,
            when (settings.voiceVerbosity) {
                VoiceVerbosity.NONE -> R.string.setup_sum_voice_none
                VoiceVerbosity.STANDARD -> R.string.setup_sum_voice_standard
                VoiceVerbosity.ADVANCED -> R.string.setup_sum_voice_advanced
            },
        )
        SetupStep.MUSIC -> listOf(if (settings.startsMusic) R.string.setup_sum_music_starts else R.string.setup_sum_music_waits)
        SetupStep.NAVIGATION -> listOf(if (settings.interceptGpsNotifications) R.string.setup_sum_turns_shown else R.string.setup_sum_turns_hidden)
        SetupStep.CALLS -> listOf(
            when (settings.inboundMessageMode) {
                InboundMessageMode.PROMPT -> R.string.setup_sum_messages_asked
                InboundMessageMode.READ_DIRECTLY -> R.string.setup_sum_messages_read
                InboundMessageMode.IGNORE -> R.string.setup_sum_messages_hidden
            },
            if (settings.inboundCallMode == InboundCallMode.ALERT) R.string.setup_sum_calls_shown else R.string.setup_sum_calls_hidden,
        )
        SetupStep.RIDES -> listOf(
            when {
                PermissionId.LOCATION_RIDES !in state.missing -> R.string.setup_sum_rides
                state.hasForecast -> R.string.setup_sum_rides_rough
                else -> R.string.setup_sum_rides_none
            }
        )
        SetupStep.CRASH -> when {
            !settings.safety.enabled -> listOf(R.string.setup_sum_crash_off)
            state.sosProblems.isNotEmpty() -> listOf(R.string.setup_sum_crash_unable)
            else -> emptyList()
        }
    }.map { stringResource(it) }
    val named = when {
        this == SetupStep.MUSIC -> players.appNameFor(settings.favoriteMediaPackage) ?: stringResource(R.string.setup_any_player)
        this == SetupStep.CRASH && parts.isEmpty() ->
            stringResource(R.string.setup_sum_crash_on, settings.safety.emergencyContactName.ifBlank { settings.safety.emergencyContactPhone })
        else -> null
    }
    return (listOfNotNull(named) + parts).joinToString(" · ")
}
