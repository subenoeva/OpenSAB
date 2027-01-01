package com.opensab.app.ui.settings

import com.opensab.app.source.ai.ModelOperation
import com.opensab.app.source.ai.ModelSlot
import com.opensab.domain.ai.AiModelCatalog
import com.opensab.domain.ai.AiModelState

// What the card of local models shows and allows, without Compose.

enum class AiModelRowStatus { IN_USE, IDLE, PENDING, NOT_INSTALLED }

data class AiModelRow(
    val slot: ModelSlot,
    val installId: String?,
    val name: String,
    val sizeBytes: Long,
    val status: AiModelRowStatus,
    val canUse: Boolean,
    val canDelete: Boolean,
    val canDownload: Boolean,
)

/** One row per model: the official one, the approved import and the one still to be tested. */
fun aiModelRows(state: SettingsUiState): List<AiModelRow> {
    val models = state.aiModels
    if (models.official == null && models.approved == null && models.candidate == null) return emptyList()
    val free = state.aiOperation == null
    val usable = free && state.supportsLocalAi

    val latest = state.aiLatestModel
    val official = AiModelRow(
        slot = ModelSlot.OFFICIAL,
        installId = null,
        name = models.official?.displayName ?: latest.displayName,
        sizeBytes = models.official?.sizeBytes ?: latest.sizeBytes,
        status = when {
            models.official == null -> AiModelRowStatus.NOT_INSTALLED
            models.active == ModelSlot.OFFICIAL -> AiModelRowStatus.IN_USE
            else -> AiModelRowStatus.IDLE
        },
        canUse = usable && models.official != null && models.active != ModelSlot.OFFICIAL,
        canDelete = free && models.official != null,
        canDownload = usable && models.official == null && state.canDownloadLatest,
    )
    val imported = listOfNotNull(
        models.approved?.let {
            it to if (models.active == ModelSlot.IMPORTED) AiModelRowStatus.IN_USE else AiModelRowStatus.IDLE
        },
        models.candidate?.let { it to AiModelRowStatus.PENDING },
    ).map { (model, status) ->
        AiModelRow(
            slot = ModelSlot.IMPORTED,
            installId = model.installId,
            name = model.descriptor.displayName,
            sizeBytes = model.descriptor.sizeBytes,
            status = status,
            canUse = usable && !state.aiChangesBlocked && status != AiModelRowStatus.IN_USE,
            canDelete = free,
            canDownload = false,
        )
    }
    return listOf(official) + imported
}

enum class AiToggleAction { ENABLE, DOWNLOAD, CONFIRM_METERED, NONE }

/** What switching local AI on does. Free storage only matters if there is something to download. */
fun aiToggleAction(state: SettingsUiState): AiToggleAction = when {
    !state.supportsLocalAi || state.aiOperation == ModelOperation.DOWNLOADING -> AiToggleAction.NONE
    state.aiModels.inUse != null -> AiToggleAction.ENABLE
    state.aiOperation != null || !state.canDownloadLatest -> AiToggleAction.NONE
    state.aiDeviceHardware?.isMeteredNetwork == true -> AiToggleAction.CONFIRM_METERED
    else -> AiToggleAction.DOWNLOAD
}

/** Only over the official model in use: an update puts the official one in use, and that was not asked for. */
fun offersOfficialUpdate(state: SettingsUiState): Boolean {
    val installed = state.aiModels.official?.catalogId
    return state.aiModels.active == ModelSlot.OFFICIAL &&
        state.aiOperation == null &&
        state.supportsLocalAi &&
        state.canDownloadLatest &&
        installed != null &&
        installed != state.aiLatestModel.id
}

/** What deleting a model means for local AI, said before doing it. */
sealed interface AiDeleteNotice {
    data object TurnsAiOff : AiDeleteNotice
    data class KeepsOther(val name: String) : AiDeleteNotice
    data object NotInUse : AiDeleteNotice
}

fun aiDeleteNotice(state: SettingsUiState, row: AiModelRow): AiDeleteNotice {
    val models = state.aiModels
    val inUse = models.active == row.slot &&
        (row.slot == ModelSlot.OFFICIAL || row.installId == models.approved?.installId)
    val official = models.official
    return when {
        !inUse -> AiDeleteNotice.NotInUse
        row.slot == ModelSlot.IMPORTED && official != null -> AiDeleteNotice.KeepsOther(official.displayName)
        else -> AiDeleteNotice.TurnsAiOff
    }
}

/** What the new file takes the place of, asked before picking. */
sealed interface AiImportReplaces {
    val name: String

    /** It goes only once the new one has passed its trial. */
    data class Approved(override val name: String) : AiImportReplaces

    /** It goes as soon as the new one is copied, whether or not that one works. */
    data class Candidate(override val name: String) : AiImportReplaces
}

/** [replaces] is null when there is nothing to ask. */
data class AiImportUi(
    val visible: Boolean,
    val enabled: Boolean,
    val blockedByBike: Boolean,
    val replaces: AiImportReplaces?,
)

fun aiImportUi(state: SettingsUiState): AiImportUi = AiImportUi(
    visible = state.supportsLocalAi,
    enabled = state.supportsLocalAi && state.aiOperation == null && !state.aiChangesBlocked,
    blockedByBike = state.aiChangesBlocked,
    // With both there, the candidate: it is the one lost even if the new file does not work.
    replaces = state.aiModels.candidate?.let { AiImportReplaces.Candidate(it.descriptor.displayName) }
        ?: state.aiModels.approved?.let { AiImportReplaces.Approved(it.descriptor.displayName) },
)

/** Whether this phone can run a model at all. Until the hardware is read, nothing says otherwise. */
internal val SettingsUiState.supportsLocalAi: Boolean
    get() = aiModelState !is AiModelState.UnsupportedDevice && aiDeviceHardware?.isArm64 != false

internal val SettingsUiState.canDownloadLatest: Boolean
    get() = aiDeviceHardware?.let { AiModelCatalog.isCompatible(aiLatestModel, it) } ?: true
