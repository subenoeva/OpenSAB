package com.opensab.app.ui.settings

import androidx.annotation.StringRes
import com.opensab.app.source.ai.AiModelTestStatus
import com.opensab.app.source.ai.LocalModels
import com.opensab.app.source.ai.ModelDownloadState
import com.opensab.app.source.ai.ModelImportState
import com.opensab.app.source.ai.ModelOperation
import com.opensab.app.source.ai.ModelSlot
import com.opensab.cluster.safety.AlertRunId
import com.opensab.cluster.safety.AlertSnapshot
import com.opensab.cluster.safety.CrashAlertState
import com.opensab.domain.ai.AiModelCatalog
import com.opensab.domain.ai.AiModelCatalogEntry
import com.opensab.domain.ai.AiModelState
import com.opensab.domain.ai.DeviceAiHardware
import com.opensab.domain.garage.GarageAction
import com.opensab.domain.music.MediaAppInfo
import com.opensab.domain.music.MediaLibraryNode
import com.opensab.domain.safety.SosProblem
import com.opensab.domain.safety.SosLocationGap
import com.opensab.domain.safety.sosProblems
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.RidingProfile
import com.opensab.domain.update.AppUpdateState
import com.opensab.sab.session.vehicle.KnownVehicle

/** Both numbers exclude the `UNSUPPORTED` rows: this phone cannot grant them at all. */
data class PermissionSummary(val granted: Int = 0, val total: Int = 0)

/** One level of the browse path, kept so the picker can draw a breadcrumb and walk back. */
data class MediaLibraryCrumb(val mediaId: String, val title: String)

/**
 * The picker's own state. Null in [SettingsUiState] means closed, which is also what keeps the
 * browser disconnected: there is no open picker without a live connection.
 */
data class MediaLibraryPickerState(
    val isLoading: Boolean = false,
    val nodes: List<MediaLibraryNode> = emptyList(),
    val stack: List<MediaLibraryCrumb> = emptyList()
)

/** State of the «Session log» section in Settings. */
data class JournalSettingsUi(
    val usedBytes: Long,
    val limitMb: Int,
    val overLimit: Boolean,
    val enabled: Boolean = true,
)

data class SettingsUiState(
    val settings: AppSettings = AppSettings(),

    /** `settings.verboseLogging` resolved against the build: what the switch shows. */
    val verboseLogging: Boolean = false,
    val knownVehicles: List<KnownVehicle> = emptyList(),
    val installedMediaApps: List<MediaAppInfo> = emptyList(),
    val permissions: PermissionSummary = PermissionSummary(),
    val isLoading: Boolean = false,
    val coldStartCountdown: Int? = null,
    val libraryPicker: MediaLibraryPickerState? = null,
    val journal: JournalSettingsUi? = null,

    /**
     * The player that refused a browse connection, if one did. Learned from the refusal rather than
     * a hardcoded list, because whether an app hands out its tree can change with any release
     * (Spotify answers the bind and then returns no root). Not persisted: a refusal can also be a
     * player whose session died.
     */
    val libraryUnavailableFor: String? = null,
    val aiModelState: AiModelState = AiModelState.NotInstalled,
    val aiDeviceHardware: DeviceAiHardware? = null,
    val aiDownloadState: ModelDownloadState = ModelDownloadState.Idle,
    val aiModelTestStatus: AiModelTestStatus? = null,
    val aiLatestModel: AiModelCatalogEntry = AiModelCatalog.ASSIST_MODEL,
    val aiModels: LocalModels = LocalModels(),
    val aiImportState: ModelImportState = ModelImportState.Idle,

    /** Why the last import did not work, until the next attempt. */
    @param:StringRes val aiImportProblem: Int? = null,

    /** What is being done to the models, from this screen or from any other. */
    val aiOperation: ModelOperation? = null,

    /** There is a motorcycle connected or connecting, and a model that crashes would take it down. */
    val aiChangesBlocked: Boolean = false,
    val crashAlert: AlertSnapshot = AlertSnapshot.NONE,

    /** `SEND_SMS`, read with the rest of the permissions. */
    val smsAllowed: Boolean = false,

    /** Calls are shown and Android would not let them be answered. */
    val answeringBlocked: Boolean = false,

    /** What would keep an SOS from saying where, read with the rest of the permissions. */
    val sosLocationGaps: List<SosLocationGap> = emptyList(),

    /** Android may close the app in the background, and crash detection with it. */
    val batteryRestricted: Boolean = false,
    val garageTestingActionId: String? = null,
    val appUpdateState: AppUpdateState = AppUpdateState.Idle,
    val appVersionTag: String = "",
) {
    val crashAlertState: CrashAlertState get() = crashAlert.state

    val sosProblems: List<SosProblem> get() = settings.safety.sosProblems(smsAllowed)
}

sealed interface SettingsUiIntent {
    data class EditSosContactName(val name: String) : SettingsUiIntent
    data class EditSosContactPhone(val phone: String) : SettingsUiIntent
    data class UpdateSettings(val transform: (AppSettings) -> AppSettings) : SettingsUiIntent
    /** [shown] is the settings whose changes were on screen as the rider accepted. */
    data class ApplyRidingProfile(val profile: RidingProfile?, val shown: AppSettings) : SettingsUiIntent
    data class SetFavoriteMediaPackage(val packageName: String?) : SettingsUiIntent
    /** [eraseKey] also drops our half of the key, and then the rider has to reset the cluster. */
    data class ForgetVehicle(val macAddress: String, val eraseKey: Boolean = false) : SettingsUiIntent
    data class SaveVehicleProfile(val macAddress: String, val draft: VehicleProfileDraft) : SettingsUiIntent
    data object ResetSessionKeys : SettingsUiIntent
    data object ResetSettingsToDefaults : SettingsUiIntent
    data object RefreshInstalledMediaApps : SettingsUiIntent
    data object StartColdStartCountdown : SettingsUiIntent

    data object OpenColdStartPicker : SettingsUiIntent
    data class BrowseColdStartNode(val mediaId: String, val title: String) : SettingsUiIntent
    data object ColdStartPickerBack : SettingsUiIntent
    data class PinColdStartMedia(val mediaId: String, val label: String) : SettingsUiIntent
    data object CloseColdStartPicker : SettingsUiIntent

    /** Sent on ON_RESUME. */
    data object RefreshPermissions : SettingsUiIntent
    data object OpenPermissions : SettingsUiIntent
    data object OpenRootMenu : SettingsUiIntent
    data object OpenRideLog : SettingsUiIntent
    data object OpenMaintenance : SettingsUiIntent
    data object NavigateBack : SettingsUiIntent

    data class SetSessionLogLimit(val mb: Int) : SettingsUiIntent
    data class SetSessionJournalEnabled(val enabled: Boolean) : SettingsUiIntent
    data object OpenSessions : SettingsUiIntent
    data class ImportAiModel(val document: String) : SettingsUiIntent {
        override fun toString(): String = "ImportAiModel"
    }
    data object AiModelPickerMissing : SettingsUiIntent
    data object CancelAiModelImport : SettingsUiIntent

    /** [installId] is the imported model that was on screen: if it is another one by now, nothing happens. */
    data class UseAiModel(val slot: ModelSlot, val installId: String? = null) : SettingsUiIntent
    data class DeleteAiModel(val slot: ModelSlot, val installId: String? = null) : SettingsUiIntent
    data object DownloadAiModel : SettingsUiIntent
    data object CancelAiModelDownload : SettingsUiIntent
    data object TestAiModel : SettingsUiIntent

    data object SimulateCrashAlert : SettingsUiIntent

    /** Both name the alert whose button was pressed, and reach no other. */
    data class CancelSimulatedCrashAlert(val runId: AlertRunId) : SettingsUiIntent
    data class CancelCrashAlert(val runId: AlertRunId) : SettingsUiIntent

    // Failed intents are logged, so neither of these prints the action's URL or coordinates.
    data class SaveGarageAction(val action: GarageAction, val bearerToken: String?) : SettingsUiIntent {
        override fun toString(): String =
            "SaveGarageAction(id=${action.id}, bearerToken=${if (bearerToken == null) "null" else "<redacted>"})"
    }
    data class DeleteGarageAction(val actionId: String) : SettingsUiIntent
    data class TestGarageAction(val action: GarageAction) : SettingsUiIntent {
        override fun toString(): String = "TestGarageAction(id=${action.id})"
    }

    /** The system dialog closed. The answer is read again from the system, not carried here. */
    data object LocalNetworkRequestFinished : SettingsUiIntent
}

sealed interface SettingsUiEvent {
    data class ShowToast(@StringRes val messageResId: Int) : SettingsUiEvent
    data object RequestLocalNetwork : SettingsUiEvent
    data object NavigateToPermissions : SettingsUiEvent
    data object NavigateToRootMenu : SettingsUiEvent
    data object NavigateToRideLog : SettingsUiEvent
    data object NavigateToMaintenance : SettingsUiEvent
    data object NavigateBack : SettingsUiEvent
    data object NavigateToSessions : SettingsUiEvent
}
