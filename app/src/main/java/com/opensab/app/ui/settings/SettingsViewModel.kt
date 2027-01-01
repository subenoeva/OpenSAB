package com.opensab.app.ui.settings

import androidx.annotation.StringRes
import androidx.lifecycle.viewModelScope
import com.opensab.app.R
import com.opensab.app.logging.DebuggableBuild
import com.opensab.app.logging.JournalUsageSource
import com.opensab.app.source.ai.DeviceAiHardwareReader
import com.opensab.app.source.ai.LocalModelCoordinator
import com.opensab.app.source.ai.LocalModelLibrary
import com.opensab.app.source.ai.ModelImportProblem
import com.opensab.app.source.ai.ModelOperationResult
import com.opensab.app.source.ai.ModelTrialResult
import com.opensab.app.source.ai.blocksModelChanges
import com.opensab.app.source.music.FavoriteMediaRepository
import com.opensab.app.source.music.MediaAppScanner
import com.opensab.app.source.update.AppUpdateController
import com.opensab.app.ui.base.BaseViewModel
import com.opensab.app.ui.permissions.PermissionEntry
import com.opensab.app.ui.permissions.PermissionId
import com.opensab.app.ui.permissions.PermissionStatus
import com.opensab.app.ui.permissions.PermissionStatusReader
import com.opensab.app.ui.permissions.isAnsweringBlocked
import com.opensab.app.source.garage.LocalNetworkAccess
import com.opensab.app.source.garage.OkHttpGarageWebhookClient
import com.opensab.cluster.garage.GaragePromptController
import com.opensab.cluster.safety.CrashAlertController
import com.opensab.domain.ai.LocalAiEngine
import com.opensab.domain.ai.ModelCatalogRepository
import com.opensab.domain.garage.GarageAction
import com.opensab.domain.garage.GarageFailureReason
import com.opensab.domain.garage.GarageSecretStore
import com.opensab.domain.garage.GarageTriggerResult
import com.opensab.domain.garage.GarageUrlOrigin
import com.opensab.domain.garage.GarageWebhookClient
import com.opensab.domain.music.MediaControllerAdapter
import com.opensab.domain.music.MediaLibraryBrowser
import com.opensab.domain.safety.sosLocationGaps
import com.opensab.domain.safety.sosProblems
import com.opensab.domain.settings.SessionLogLimit
import com.opensab.domain.settings.RidingProfilePolicy
import com.opensab.domain.settings.SettingsRepository
import com.opensab.domain.settings.resolveVerboseLogging
import com.opensab.logging.DeviceAlias
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.SabSessions
import com.opensab.sab.session.crypto.SecureKeyStore
import com.opensab.sab.session.vehicle.VehicleRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject
import kotlin.time.Duration.Companion.seconds

/**
 * Owns the settings screen: user preferences, paired motorcycle management and key material reset.
 */
@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
    private val vehicleRepository: VehicleRepository,
    private val favoriteMediaRepository: FavoriteMediaRepository,
    private val keyStore: SecureKeyStore,
    private val mediaAppScanner: MediaAppScanner,
    private val permissionEntries: List<PermissionEntry>,
    private val permissionStatusReader: PermissionStatusReader,
    private val journalUsage: JournalUsageSource,
    @DebuggableBuild private val isDebuggable: Boolean,
    private val mediaControllerAdapter: MediaControllerAdapter?,
    private val libraryBrowser: MediaLibraryBrowser?,
    private val sabSessions: SabSessions,
    private val localModelLibrary: LocalModelLibrary,
    private val localAiEngine: LocalAiEngine,
    private val deviceAiHardwareReader: DeviceAiHardwareReader,
    private val localModelCoordinator: LocalModelCoordinator,
    private val modelCatalogRepository: ModelCatalogRepository,
    private val crashAlertController: CrashAlertController,
    private val garageWebhookClient: GarageWebhookClient,
    private val garageSecretStore: GarageSecretStore,
    private val garagePromptController: GaragePromptController,
    private val localNetwork: LocalNetworkAccess,
    private val appUpdateController: AppUpdateController,
    private val sosContactEditor: SosContactEditor,
) : BaseViewModel<SettingsUiState, SettingsUiIntent, SettingsUiEvent>(
    SettingsUiState(
        appUpdateState = appUpdateController.state.value,
        appVersionTag = appUpdateController.installedVersion.tagName,
    )
) {

    init {
        // Nothing here drives navigation, so both streams idle while the screen is not observed.
        viewModelScope.launch {
            settingsRepository.settingsFlow.whileSubscribed().collect { appSettings ->
                updateState {
                    copy(
                        settings = appSettings,
                        verboseLogging = resolveVerboseLogging(appSettings.verboseLogging, isDebuggable)
                    )
                }
            }
        }

        viewModelScope.launch {
            vehicleRepository.vehiclesFlow.whileSubscribed().collect { vehicles ->
                updateState { copy(knownVehicles = vehicles) }
            }
        }

        viewModelScope.launch {
            combine(journalUsage.usage, settingsRepository.settingsFlow) { usage, appSettings ->
                // The journal's own limit can still read unbounded (no retain ran yet), so the
                // stored setting -- not `usage.overLimit` -- is what the rider judges the bar against.
                val limitMb = SessionLogLimit.normalize(appSettings.sessionLogLimitMb)
                JournalSettingsUi(
                    usedBytes = usage.usedBytes,
                    limitMb = limitMb,
                    overLimit = usage.usedBytes > SessionLogLimit.bytes(limitMb),
                    enabled = appSettings.sessionJournalEnabled,
                )
            }.whileSubscribed().collect { journal ->
                updateState { copy(journal = journal) }
            }
        }

        viewModelScope.launch {
            localAiEngine.modelState.whileSubscribed().collect { aiState ->
                updateState { copy(aiModelState = aiState) }
            }
        }
        observeAiModels()

        refreshInstalledMediaApps()
        refreshPermissions()
        updateState { copy(aiDeviceHardware = deviceAiHardwareReader.read()) }
        refreshLatestAiModel()

        viewModelScope.launch {
            crashAlertController.alert.whileSubscribed().collect { alert ->
                updateState { copy(crashAlert = alert) }
            }
        }

        viewModelScope.launch {
            appUpdateController.state.whileSubscribed().collect { update ->
                updateState { copy(appUpdateState = update) }
            }
        }
    }

    /** What the coordinator says is the same for every screen, whichever asked for it. */
    private fun observeAiModels() {
        fun <T> Flow<T>.show(change: SettingsUiState.(T) -> SettingsUiState) {
            viewModelScope.launch { whileSubscribed().collect { updateState { change(it) } } }
        }
        localModelLibrary.models.show { copy(aiModels = it) }
        localModelCoordinator.downloadState.show { copy(aiDownloadState = it) }
        localModelCoordinator.importState.show { copy(aiImportState = it) }
        localModelCoordinator.operation.show { copy(aiOperation = it) }
        localModelCoordinator.testStatus.show { copy(aiModelTestStatus = it) }
        sabSessions.state.show { copy(aiChangesBlocked = it.blocksModelChanges) }
    }

    val sosContact: StateFlow<SosContact?> = sosContactEditor.contact

    override fun handleAtOnce(intent: SettingsUiIntent): Boolean {
        when (intent) {
            is SettingsUiIntent.CancelSimulatedCrashAlert ->
                crashAlertController.cancelIfCurrent(intent.runId, simulationOnly = true)
            is SettingsUiIntent.CancelCrashAlert -> crashAlertController.cancelIfCurrent(intent.runId)
            is SettingsUiIntent.EditSosContactName -> sosContactEditor.editName(intent.name)
            is SettingsUiIntent.EditSosContactPhone -> sosContactEditor.editPhone(intent.phone)
            else -> return false
        }
        return true
    }

    override suspend fun handleIntent(intent: SettingsUiIntent) {
        when (intent) {
            is SettingsUiIntent.UpdateSettings -> {
                settingsRepository.updateSettings(intent.transform)
                if (!settingsRepository.getSettings().garage.enabled) {
                    garagePromptController.dismiss()
                }
            }
            is SettingsUiIntent.ApplyRidingProfile ->
                settingsRepository.updateSettings { RidingProfilePolicy.apply(it, intent.profile, intent.shown) }
            is SettingsUiIntent.SetFavoriteMediaPackage -> {
                setFavoriteMediaPackage(intent.packageName)
            }
            is SettingsUiIntent.ForgetVehicle -> {
                forgetVehicle(intent.macAddress, intent.eraseKey)
            }
            is SettingsUiIntent.SaveVehicleProfile -> {
                saveVehicleProfile(intent.macAddress, intent.draft)
            }
            is SettingsUiIntent.ResetSessionKeys -> {
                Timber.w("Clearing all cryptographic session keys from Keystore")
                keyStore.clear()
                sendEvent(SettingsUiEvent.ShowToast(R.string.settings_toast_session_keys_reset))
            }
            is SettingsUiIntent.ResetSettingsToDefaults -> {
                Timber.i("Resetting settings to default values")
                garagePromptController.dismiss()
                cancelActiveGarageTest()
                val actionIds = settingsRepository.getSettings().garage.actions.map { it.id }
                sosContactEditor.discard()
                settingsRepository.resetToDefaults()
                actionIds.forEach { garageSecretStore.removeAllForAction(it) }
                garagePromptController.dismiss()
                sendEvent(SettingsUiEvent.ShowToast(R.string.settings_toast_settings_reset))
            }
            is SettingsUiIntent.RefreshInstalledMediaApps -> {
                refreshInstalledMediaApps()
            }
            is SettingsUiIntent.StartColdStartCountdown -> {
                startColdStartCountdown()
            }
            is SettingsUiIntent.OpenColdStartPicker -> openColdStartPicker()
            is SettingsUiIntent.BrowseColdStartNode -> browseColdStartNode(intent.mediaId, intent.title)
            is SettingsUiIntent.ColdStartPickerBack -> coldStartPickerBack()
            is SettingsUiIntent.PinColdStartMedia -> pinColdStartMedia(intent.mediaId, intent.label)
            is SettingsUiIntent.CloseColdStartPicker -> closeColdStartPicker()
            is SettingsUiIntent.RefreshPermissions -> {
                refreshPermissions()
                updateState { copy(aiDeviceHardware = deviceAiHardwareReader.read()) }
                refreshLatestAiModel()
            }
            is SettingsUiIntent.OpenPermissions -> {
                sendEvent(SettingsUiEvent.NavigateToPermissions)
            }
            is SettingsUiIntent.OpenRideLog -> {
                sendEvent(SettingsUiEvent.NavigateToRideLog)
            }
            is SettingsUiIntent.OpenMaintenance -> {
                sendEvent(SettingsUiEvent.NavigateToMaintenance)
            }
            is SettingsUiIntent.OpenRootMenu -> {
                sendEvent(SettingsUiEvent.NavigateToRootMenu)
            }
            is SettingsUiIntent.NavigateBack -> {
                sendEvent(SettingsUiEvent.NavigateBack)
            }
            is SettingsUiIntent.SetSessionLogLimit -> {
                settingsRepository.updateSettings { it.copy(sessionLogLimitMb = intent.mb) }
            }
            is SettingsUiIntent.SetSessionJournalEnabled -> {
                settingsRepository.updateSettings { it.copy(sessionJournalEnabled = intent.enabled) }
            }
            is SettingsUiIntent.OpenSessions -> {
                sendEvent(SettingsUiEvent.NavigateToSessions)
            }
            is SettingsUiIntent.ImportAiModel -> {
                updateState { copy(aiImportProblem = null) }
                runAiModelOperation(activatedMessage = R.string.settings_ai_import_ok) {
                    localModelCoordinator.importModel(intent.document)
                }
            }
            is SettingsUiIntent.AiModelPickerMissing -> {
                updateState { copy(aiImportProblem = R.string.settings_ai_import_no_picker) }
            }
            is SettingsUiIntent.UseAiModel -> runAiModelOperation {
                localModelCoordinator.use(intent.slot, intent.installId)
            }
            is SettingsUiIntent.DeleteAiModel -> runAiModelOperation {
                localModelCoordinator.delete(intent.slot, intent.installId)
            }
            is SettingsUiIntent.DownloadAiModel -> {
                val entry = uiState.value.aiLatestModel
                runAiModelOperation(activatedMessage = R.string.settings_ai_download_ok) {
                    localModelCoordinator.download(entry)
                }
            }
            is SettingsUiIntent.CancelAiModelImport,
            is SettingsUiIntent.CancelAiModelDownload -> localModelCoordinator.cancel()
            // The result is already on screen, next to the button.
            is SettingsUiIntent.TestAiModel -> runAiModelOperation(failedTestMessage = null) {
                localModelCoordinator.test()
            }
            is SettingsUiIntent.SimulateCrashAlert -> {
                simulateCrashAlert()
            }
            is SettingsUiIntent.CancelSimulatedCrashAlert,
            is SettingsUiIntent.CancelCrashAlert,
            is SettingsUiIntent.EditSosContactName,
            is SettingsUiIntent.EditSosContactPhone -> Unit // Done in handleAtOnce.
            is SettingsUiIntent.SaveGarageAction -> {
                saveGarageAction(intent.action, intent.bearerToken)
            }
            is SettingsUiIntent.DeleteGarageAction -> {
                deleteGarageAction(intent.actionId)
            }
            is SettingsUiIntent.TestGarageAction -> {
                testGarageAction(intent.action)
            }
            is SettingsUiIntent.LocalNetworkRequestFinished -> {
                onLocalNetworkRequestFinished()
            }
        }
    }

    private var manifestJob: Job? = null
    private var garageTestJob: Job? = null
    private var garageTestRunId: Long = 0L

    /** The test waiting for the local network dialog. Any edit or newer test drops it. */
    private var testAwaitingLocalNetwork: GarageAction? = null

    private fun refreshLatestAiModel() {
        manifestJob?.cancel()
        manifestJob = viewModelScope.launch {
            val latest = modelCatalogRepository.resolveLatest()
            updateState { copy(aiLatestModel = latest) }
        }
    }

    /** On its own, because intents wait for each other and a copy has to be cancelled while it runs. */
    private fun runAiModelOperation(
        @StringRes activatedMessage: Int? = null,
        @StringRes failedTestMessage: Int? = R.string.settings_ai_test_failed,
        operation: suspend () -> ModelOperationResult,
    ) {
        viewModelScope.launch {
            val result = try {
                operation()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (failure: Exception) {
                Timber.e("The AI model operation failed: %s", failure.javaClass.simpleName)
                return@launch
            }
            updateState { copy(aiDeviceHardware = deviceAiHardwareReader.read()) }
            if (result is ModelOperationResult.ImportFailed) {
                updateState { copy(aiImportProblem = result.problem.messageRes()) }
            }
            val message = when (result) {
                ModelOperationResult.Activated -> activatedMessage
                is ModelOperationResult.NotActivated -> result.reason.messageRes()
                ModelOperationResult.DownloadFailed -> R.string.settings_ai_download_failed
                ModelOperationResult.NotSaved -> R.string.settings_ai_change_not_saved
                is ModelOperationResult.Tested -> failedTestMessage.takeIf { !result.answered }
                is ModelOperationResult.ImportFailed,
                ModelOperationResult.Busy,
                ModelOperationResult.Gone,
                ModelOperationResult.Cancelled,
                ModelOperationResult.Deleted -> null
            }
            message?.let { sendEvent(SettingsUiEvent.ShowToast(it)) }
        }
    }

    @StringRes
    private fun ModelImportProblem.messageRes(): Int = when (this) {
        ModelImportProblem.UNREADABLE -> R.string.settings_ai_import_failed
        ModelImportProblem.NOT_A_MODEL -> R.string.settings_ai_import_not_a_model
        ModelImportProblem.INCOMPLETE -> R.string.settings_ai_import_incomplete
        ModelImportProblem.TOO_LARGE -> R.string.settings_ai_import_too_large
        ModelImportProblem.NO_SPACE -> R.string.settings_ai_incompatible_storage
    }

    @StringRes
    private fun ModelTrialResult.messageRes(): Int = when (this) {
        ModelTrialResult.BikeConnected -> R.string.settings_ai_import_saved
        ModelTrialResult.LowMemory -> R.string.settings_ai_model_low_memory_desc
        ModelTrialResult.UnsupportedDevice -> R.string.settings_ai_model_unsupported_desc
        ModelTrialResult.Failed,
        ModelTrialResult.Interrupted,
        is ModelTrialResult.Passed -> R.string.settings_ai_import_not_activated
    }

    private suspend fun saveGarageAction(action: GarageAction, bearerToken: String?) {
        garagePromptController.dismiss()
        cancelActiveGarageTest()

        val previous = settingsRepository.getSettings().garage.actions.firstOrNull { it.id == action.id }
        val normalizedToken = bearerToken?.trim()?.ifEmpty { null }
        val previousOrigin = previous?.let { GarageUrlOrigin.of(it.url) }
        val newOrigin = GarageUrlOrigin.of(action.url)
        val originChanged = previous != null && (previousOrigin == null || newOrigin == null || previousOrigin != newOrigin)

        settingsRepository.updateSettings { current ->
            val existing = current.garage.actions
            val index = existing.indexOfFirst { it.id == action.id }
            val updated = if (index >= 0) {
                existing.toMutableList().apply { set(index, action) }
            } else {
                existing + action
            }
            current.copy(garage = current.garage.copy(actions = updated))
        }

        if (originChanged) {
            if (previousOrigin != null) {
                garageSecretStore.removeToken(action.id, previous.url)
            } else {
                garageSecretStore.removeAllForAction(action.id)
            }
        }
        if (normalizedToken != null) {
            garageSecretStore.setToken(action.id, action.url, normalizedToken)
        }
        garagePromptController.dismiss()
        sendEvent(SettingsUiEvent.ShowToast(R.string.settings_garage_saved_toast))
        if (OkHttpGarageWebhookClient.targetsLocalNetwork(action.url) && !localNetwork.isAllowed()) {
            sendEvent(SettingsUiEvent.RequestLocalNetwork)
        }
    }

    private suspend fun deleteGarageAction(actionId: String) {
        garagePromptController.dismiss()
        cancelActiveGarageTest()
        settingsRepository.updateSettings { current ->
            val updated = current.garage.actions.filterNot { it.id == actionId }
            current.copy(garage = current.garage.copy(actions = updated))
        }
        garageSecretStore.removeAllForAction(actionId)
        garagePromptController.dismiss()
        sendEvent(SettingsUiEvent.ShowToast(R.string.settings_garage_deleted_toast))
    }

    private fun cancelActiveGarageTest() {
        ++garageTestRunId
        garageTestJob?.cancel()
        garageTestJob = null
        testAwaitingLocalNetwork = null
        updateState { copy(garageTestingActionId = null) }
    }

    private fun testGarageAction(action: GarageAction) {
        cancelActiveGarageTest()
        val runId = garageTestRunId
        garageTestJob = viewModelScope.launch {
            val saved = settingsRepository.getSettings().garage.actions.firstOrNull { it.id == action.id }
            if (saved == null || saved != action) {
                Timber.w("Ignoring stale TestGarageAction for id=%s", action.id)
                return@launch
            }
            updateState { copy(garageTestingActionId = saved.id) }
            val result = try {
                val token = garageSecretStore.getToken(saved.id, saved.url)
                val latest = settingsRepository.getSettings().garage.actions.firstOrNull { it.id == saved.id }
                if (latest == null || latest != saved) {
                    Timber.w("Aborted garage test for id=%s because action changed", saved.id)
                    return@launch
                }
                garageWebhookClient.trigger(saved, token)
            } finally {
                if (garageTestRunId == runId) {
                    updateState { copy(garageTestingActionId = null) }
                }
            }
            if (garageTestRunId != runId) return@launch
            if (result is GarageTriggerResult.Failure && result.reason == GarageFailureReason.LOCAL_NETWORK_DENIED) {
                testAwaitingLocalNetwork = saved
                sendEvent(SettingsUiEvent.RequestLocalNetwork)
                return@launch
            }
            val toast = when (result) {
                is GarageTriggerResult.Success -> R.string.settings_garage_test_success
                is GarageTriggerResult.Failure -> if (result.reason == GarageFailureReason.ANSWER_LOST) {
                    R.string.settings_garage_test_uncertain
                } else {
                    R.string.settings_garage_test_failed
                }
            }
            sendEvent(SettingsUiEvent.ShowToast(toast))
        }
    }

    private fun onLocalNetworkRequestFinished() {
        val pendingTest = testAwaitingLocalNetwork
        testAwaitingLocalNetwork = null
        if (!localNetwork.isAllowed()) {
            sendEvent(SettingsUiEvent.ShowToast(R.string.settings_garage_local_network_denied))
        } else if (pendingTest != null) {
            testGarageAction(pendingTest)
        }
    }

    private var countdownJob: Job? = null

    private fun startColdStartCountdown() {
        countdownJob?.cancel()
        // A live session owns the adapter; attaching it here would take it from the session and
        // tie its collectors to this screen.
        if (sabSessions.state.value !is SabSessionState.Connected) {
            mediaControllerAdapter?.start(viewModelScope)
        }
        countdownJob = viewModelScope.launch {
            for (i in 5 downTo 1) {
                updateState { copy(coldStartCountdown = i) }
                delay(1.seconds)
            }
            updateState { copy(coldStartCountdown = null) }
            mediaControllerAdapter?.play()
        }
    }

    /** A test that sounds fine and could not have sent an SMS would be worse than no test. */
    private suspend fun simulateCrashAlert() {
        refreshPermissions()
        val problem = settingsRepository.getSettings().safety.sosProblems(uiState.value.smsAllowed).firstOrNull()
        if (problem != null) {
            sendEvent(SettingsUiEvent.ShowToast(problem.testRefusalRes()))
            return
        }
        crashAlertController.startCountdown(isSimulation = true, overrideScope = viewModelScope)
    }

    /**
     * `statusOf` does not suspend, so this runs from `init` too and the row is right in the first
     * state the screen ever sees.
     */
    private fun refreshPermissions() {
        val statuses = permissionEntries.map(permissionStatusReader::statusOf)
        val grantable = statuses.filter { it != PermissionStatus.UNSUPPORTED }
        fun isGranted(id: PermissionId) = permissionEntries.any {
            it.id == id && permissionStatusReader.statusOf(it) == PermissionStatus.GRANTED
        }

        updateState {
            copy(
                permissions = PermissionSummary(
                    granted = grantable.count { it == PermissionStatus.GRANTED },
                    total = grantable.size
                ),
                smsAllowed = isGranted(PermissionId.SEND_SMS),
                answeringBlocked = permissionStatusReader.isAnsweringBlocked(permissionEntries),
                batteryRestricted = !isGranted(PermissionId.BATTERY_UNRESTRICTED),
                sosLocationGaps = sosLocationGaps(
                    hasPrecise = isGranted(PermissionId.LOCATION_RIDES),
                    hasApproximate = isGranted(PermissionId.LOCATION_WEATHER),
                    isTurnedOn = isGranted(PermissionId.LOCATION_SERVICES),
                ),
            )
        }
    }

    /**
     * The chosen player lives in two places on purpose: [FavoriteMediaRepository] is what the media
     * adapter reads when it has to wake a player on connect, while `AppSettings` is what the screen
     * renders. Writing only one of them makes the setting look applied while the motorcycle keeps
     * launching the previous app.
     */
    private suspend fun setFavoriteMediaPackage(packageName: String?) {
        favoriteMediaRepository.setFavoritePackage(packageName)
        settingsRepository.updateSettings { it.copy(favoriteMediaPackage = packageName) }
        // A refusal belongs to the player that gave it, so the new favourite starts unjudged.
        updateState { copy(libraryUnavailableFor = null) }
    }

    /**
     * The cluster keeps its half of the AES key whatever happens here, and will not hand out another
     * one until the rider resets it. So ours stays unless [eraseKey] says otherwise, and a forgotten
     * motorcycle can be added again.
     */
    private suspend fun forgetVehicle(macAddress: String, eraseKey: Boolean) {
        Timber.i("Removing vehicle profile for ${DeviceAlias.of(macAddress)}")
        vehicleRepository.removeVehicle(macAddress)
        if (eraseKey) keyStore.removeSessionKey(macAddress)
        sendEvent(SettingsUiEvent.ShowToast(R.string.settings_toast_vehicle_forgotten))
    }

    /**
     * Writes only when [macAddress] still has an identity record: [VehicleRepository.updateProfile]
     * is a no-op otherwise, which is what stops a profile edit racing `ForgetVehicle` from
     * resurrecting a motorcycle the rider just removed.
     */
    private suspend fun saveVehicleProfile(macAddress: String, draft: VehicleProfileDraft) {
        val profile = draft.toProfile(seriesOf(macAddress))
        if (vehicleRepository.updateProfile(macAddress, profile)) {
            sendEvent(SettingsUiEvent.ShowToast(R.string.settings_toast_vehicle_saved))
        }
    }

    /** The series code behind [macAddress], read from what is already loaded before asking storage. */
    private suspend fun seriesOf(macAddress: String): String =
        currentState.knownVehicles.firstOrNull { it.macAddress == macAddress }?.vehicleInfo?.seriesCode
            ?: vehicleRepository.getVehicle(macAddress)?.vehicleInfo?.seriesCode
            ?: ""

    private suspend fun openColdStartPicker() {
        val browser = libraryBrowser ?: return
        val target = currentState.settings.favoriteMediaPackage ?: return

        updateState { copy(libraryPicker = MediaLibraryPickerState(isLoading = true)) }
        val rootId = browser.connect(target)
        if (rootId == null) {
            Timber.w("$target refused a browse connection; marking its library as unavailable")
            updateState { copy(libraryPicker = null, libraryUnavailableFor = target) }
            sendEvent(SettingsUiEvent.ShowToast(R.string.settings_cold_start_picker_failed))
            return
        }

        val nodes = browser.browse(rootId)
        updateState {
            copy(
                libraryPicker = MediaLibraryPickerState(
                    isLoading = false,
                    nodes = nodes,
                    stack = listOf(MediaLibraryCrumb(rootId, ""))
                )
            )
        }
    }

    private suspend fun browseColdStartNode(mediaId: String, title: String) {
        val browser = libraryBrowser ?: return
        val picker = currentState.libraryPicker ?: return

        updateState { copy(libraryPicker = picker.copy(isLoading = true)) }
        val nodes = browser.browse(mediaId)
        updateState {
            copy(
                libraryPicker = picker.copy(
                    isLoading = false,
                    nodes = nodes,
                    stack = picker.stack + MediaLibraryCrumb(mediaId, title)
                )
            )
        }
    }

    private suspend fun coldStartPickerBack() {
        val browser = libraryBrowser ?: return
        val picker = currentState.libraryPicker ?: return
        // One crumb left means we are at the root, and back out of the root closes the picker.
        if (picker.stack.size <= 1) {
            browser.disconnect()
            updateState { copy(libraryPicker = null) }
            return
        }

        val trimmed = picker.stack.dropLast(1)
        updateState { copy(libraryPicker = picker.copy(isLoading = true)) }
        val nodes = browser.browse(trimmed.last().mediaId)
        updateState {
            copy(libraryPicker = picker.copy(isLoading = false, nodes = nodes, stack = trimmed))
        }
    }

    private suspend fun pinColdStartMedia(mediaId: String, label: String) {
        val target = currentState.settings.favoriteMediaPackage
        settingsRepository.updateSettings {
            it.copy(
                coldStartMediaId = mediaId,
                coldStartMediaLabel = label,
                coldStartMediaPackage = target
            )
        }
        closeColdStartPicker()
    }

    private fun closeColdStartPicker() {
        libraryBrowser?.disconnect()
        updateState { copy(libraryPicker = null) }
    }

    private fun refreshInstalledMediaApps() {
        val apps = mediaAppScanner.getInstalledMediaApps()
        updateState { copy(installedMediaApps = apps) }
    }
}
