package com.opensab.domain.settings

import com.opensab.domain.ai.AiSettings
import com.opensab.domain.audio.CueLoudness
import com.opensab.domain.garage.GarageSettings
import com.opensab.domain.safety.CrashAlertSettings
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class AppSettings(
    val autoConnect: Boolean = true,
    val autoDisconnect: Boolean = true,

    val keepScreenOnWhileRiding: Boolean = true,
    val showOnLockScreen: Boolean = true,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,

    /**
     * The language of the cluster and of its voice, one of [ClusterLanguage.TAGS]. Null follows the app.
     */
    val clusterLanguageTag: String? = null,

    /**
     * The root carousel as the rider arranged it, stored as names.
     *
     * Empty means untouched: [resolveRootMenu] answers with the factory order, every entry visible.
     */
    val rootMenuOrder: List<String> = emptyList(),
    val rootMenuHidden: Set<String> = emptySet(),

    val favoriteMediaPackage: String? = null,
    val autoResumeMusicOnConnect: Boolean = false,
    val autoPauseMusicOnDisconnect: Boolean = false,
    val handlebarVolumeControl: Boolean = true,
    val muteAction: MuteAction = MuteAction.PAUSE_MUSIC,

    /** What holding ▼ does. The default is the one it always had: whatever [muteAction] says. */
    val holdDownAction: HoldDownAction = HoldDownAction.MUTE,

    /** Stored as written; [MusicAutoReturn] normalizes it on read, never on write. */
    val musicAutoReturnSeconds: Int = MusicAutoReturn.DEFAULT_SECONDS,

    /**
     * What the favourite player is told to play on a headless cold start.
     *
     * [coldStartMediaPackage] is what makes this per-app without a map: a media ID means nothing
     * outside the app that issued it, so a pin whose package no longer matches the favourite is
     * ignored rather than dispatched. [coldStartMediaLabel] is kept so the settings row can name
     * the pinned content without connecting to the player just to draw a title.
     */
    val coldStartMediaId: String? = null,
    val coldStartMediaLabel: String? = null,
    val coldStartMediaPackage: String? = null,

    val interceptGpsNotifications: Boolean = true,

    /** null means the rider has not chosen: `resolveTemperatureUnit` falls back to the country. */
    val temperatureUnit: TemperatureUnit? = null,

    val inboundCallMode: InboundCallMode = InboundCallMode.ALERT,

    val inboundMessageMode: InboundMessageMode = InboundMessageMode.PROMPT,

    /**
     * The earcons' switch, and only theirs: silencing the voice does not silence the beeps and
     * vice versa. Read by nothing but `GatedCuePlayer`, the one place a cue is decided.
     */
    val soundCuesEnabled: Boolean = true,

    /** How loud the earcons are, next to the volume of the phone. The tones of a crash alert do not follow it. */
    val soundCueLoudness: CueLoudness = CueLoudness.NORMAL,

    /**
     * In [VoiceVerbosity.NONE] nothing is spoken, but earcons still follow [soundCuesEnabled].
     *
     * The default is only for a new installation. Stores written before carry `"voiceVerbosity"`, whose
     * default was `STANDARD`, and the adapter reads that level into this name.
     */
    @SerialName("voiceVerbosityChoice")
    val voiceVerbosity: VoiceVerbosity = VoiceVerbosity.ADVANCED,

    /**
     * Whether the voice names the entries of menus and lists as the rider moves through them, at any
     * level that speaks. Off, everything else is still said: calls, messages, weather and directions.
     */
    val readMenusAloud: Boolean = true,

    /**
     * The fixed replies the rider wrote for himself, in his order.
     *
     * Empty means he has not touched them, and [resolveQuickReplies] falls back to the ones the app
     * ships translated. A `List` and not a `Set`: the order is the rider's.
     */
    val quickReplies: List<String> = emptyList(),

    /** Whether the message menu offers predefined messages to favorites. Off until the rider asks. */
    val quickMessagesEnabled: Boolean = false,

    /** The rider's own quick messages; empty means untouched, like [quickReplies]. */
    val quickMessages: List<String> = emptyList(),

    /** Stored as written; [Tunable.REPLY_SENT_LINGER] clamps it on read, never on write. */
    val replySentLingerSeconds: Int = Tunable.REPLY_SENT_LINGER.default,

    /** Stored as written; [Tunable.WEATHER_REFRESH] clamps it on read, never on write. */
    val weatherRefreshMinutes: Int = Tunable.WEATHER_REFRESH.default,

    /** Stored as written; [Tunable.SAB_MODE_WAIT] clamps it on read, never on write. */
    val sabModeWaitSeconds: Int = Tunable.SAB_MODE_WAIT.default,

    val ctsClockSync: Boolean = true,

    /**
     * Whether the rider is done with the setup assistant, which comes up by itself until then. It is
     * written when they finish or leave it and never when it is drawn, so one that was killed or that
     * the motorcycle put aside is offered again.
     */
    val setupSeen: Boolean = false,

    /** The page the assistant was left on, to go on from there. A name of the app's own; null is its start. */
    val setupPage: String? = null,

    /**
     * The rider's choice for the byte-by-byte frame dumps (level V), or null if never made:
     * [resolveVerboseLogging] then answers by build. Never filters level D: the session journal's
     * summary counts debug lines.
     *
     * Serialized under a new name on purpose. Every store written before carries an explicit
     * `"verboseLogging":false` (`encodeDefaults`), a value that never had any effect; read as a choice it
     * would keep the dumps off on the debug phone that needs them.
     */
    @SerialName("verboseLoggingChoice")
    val verboseLogging: Boolean? = null,

    /** Normalized on read by [SessionLogLimit], never on write. */
    val sessionLogLimitMb: Int = SessionLogLimit.DEFAULT_MB,

    /** Whether on-device session logging is active. Enabled by default in all builds. */
    val sessionJournalEnabled: Boolean = true,

    /**
     * Developer switch, off unless the rider turns it on: while the cluster has not handed the
     * screen over in a session, every HU_MODE it notifies asks for it again. Read at session open.
     */
    val sabModeRerequestOnHuMode: Boolean = false,

    /**
     * Developer switch, off unless the rider turns it on: when the cluster has not confirmed the
     * handover by the end of the opening window, frames are written anyway. Read at session open.
     */
    val projectWithoutSabModeGrant: Boolean = false,

    /**
     * Whether a motorcycle that keeps its screen gets a welcome before it is asked again. On by default
     * at the timeout only: one that hands its screen over sooner never notices. Read at session open.
     */
    val sabModeWelcome: SabModeWelcome = SabModeWelcome.ON_TIMEOUT,

    /** Whether the next turn stays in sight under the other pages of the cluster. */
    val navigationStripMode: NavigationStripMode = NavigationStripMode.ALWAYS,

    /** The ride log: whether each session records the ride, and how. */
    val rides: RideSettings = RideSettings(),
    val ai: AiSettings = AiSettings(),
    /** Active inertial crash detection and emergency SOS countdown settings. */
    val safety: CrashAlertSettings = CrashAlertSettings(),
    /** Rider-configured garage / IoT webhook quick actions and geofences. */
    val garage: GarageSettings = GarageSettings(),
    /** Whether OpenSAB checks GitHub Releases automatically on startup when not riding. */
    val autoCheckUpdates: Boolean = true,
    /**
     * The restore of a backup that wrote these settings, in that same write, so undoing it can tell
     * whether it ever did. Cleared by the undo and never in a backup.
     */
    val restoredBy: String? = null,

    /** How the rider carries the phone, or null if they never said. See [RidingProfilePolicy]. */
    val ridingProfile: RidingProfile? = null,

    /** What of a new message goes at the bottom of the cluster. See [messagePreviewInUse]. */
    val messagePreviewMode: MessagePreviewMode = MessagePreviewMode.OFF,

    /** Whether each new song is shown for a moment at the bottom of the cluster. */
    val nowPlayingStrip: Boolean = false,

    /** Whether the ride being recorded stays in sight under the other pages of the cluster. */
    val rideSummaryStrip: Boolean = false,
) {
    override fun toString(): String =
        "AppSettings(rides=$rides, safety=$safety, garage=$garage, quickReplies=${quickReplies.size}, " +
            "quickMessages=${quickMessages.size})"

    constructor(interceptIncomingCalls: Boolean) : this(
        inboundCallMode = if (interceptIncomingCalls) InboundCallMode.ALERT else InboundCallMode.IGNORE
    )

    fun copy(interceptIncomingCalls: Boolean): AppSettings =
        copy(inboundCallMode = if (interceptIncomingCalls) InboundCallMode.ALERT else InboundCallMode.IGNORE)

    /** Derived, not serialized. */
    val interceptIncomingCalls: Boolean
        get() = inboundCallMode == InboundCallMode.ALERT
}

enum class ThemeMode(val label: String) {
    SYSTEM("System Default"),
    DARK("Dark Theme (Recommended)"),
    LIGHT("Light Theme")
}
