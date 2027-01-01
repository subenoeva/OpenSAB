package com.opensab.app.ui.settings

import com.opensab.app.source.ai.ActiveModelDescriptor
import com.opensab.app.source.ai.ImportedModel
import com.opensab.app.source.ai.LocalModels
import com.opensab.app.source.ai.ModelOperation
import com.opensab.app.source.ai.ModelSlot
import com.opensab.domain.ai.AiModelCatalog
import com.opensab.domain.ai.AiModelState
import com.opensab.domain.ai.DeviceAiHardware
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SettingsAiModelsTest {

    private val phone = DeviceAiHardware(8_000_000_000L, 20_000_000_000L, isArm64 = true)

    private fun descriptor(name: String, catalogId: String? = null) =
        ActiveModelDescriptor(File(name), name, sizeBytes = 100L, generation = 1L, catalogId = catalogId)

    private val official = descriptor("official", catalogId = "opensab-assist-0.5b-v1")
    private val approved = ImportedModel("a", descriptor("approved"))
    private val candidate = ImportedModel("b", descriptor("candidate"))

    private fun stateOf(
        official: ActiveModelDescriptor? = null,
        approved: ImportedModel? = null,
        candidate: ImportedModel? = null,
        active: ModelSlot? = null,
    ) = SettingsUiState(
        aiModelState = if (active == null) AiModelState.NotInstalled else AiModelState.Installed("any", 100L),
        aiDeviceHardware = phone,
        aiModels = LocalModels(official, approved, candidate, active),
    )

    private val all = stateOf(official, approved, candidate, ModelSlot.IMPORTED)

    @Test
    fun eachModelHasItsRow() {
        assertEquals(emptyList<AiModelRow>(), aiModelRows(stateOf()))

        val rows = aiModelRows(all)

        assertEquals(listOf("official", "approved", "candidate"), rows.map { it.name })
        assertEquals(listOf(null, "a", "b"), rows.map { it.installId })
        assertEquals(
            listOf(AiModelRowStatus.IDLE, AiModelRowStatus.IN_USE, AiModelRowStatus.PENDING),
            rows.map { it.status },
        )
        assertEquals(listOf(true, false, true), rows.map { it.canUse })
        assertTrue(rows.all { it.canDelete && !it.canDownload })
    }

    @Test
    fun anOfficialModelThatIsMissingCanBeDownloaded() {
        val state = stateOf(approved = approved, active = ModelSlot.IMPORTED)

        val row = aiModelRows(state).first()

        assertEquals(
            AiModelRow(
                slot = ModelSlot.OFFICIAL,
                installId = null,
                name = state.aiLatestModel.displayName,
                sizeBytes = state.aiLatestModel.sizeBytes,
                status = AiModelRowStatus.NOT_INSTALLED,
                canUse = false,
                canDelete = false,
                canDownload = true,
            ),
            row,
        )
    }

    @Test
    fun aConnectedBikeBlocksOnlyTheImportedModels() {
        val rows = aiModelRows(
            stateOf(official, approved, candidate, active = null).copy(aiChangesBlocked = true)
        )

        assertEquals(listOf(true, false, false), rows.map { it.canUse })
        assertTrue(rows.all { it.canDelete })
    }

    @Test
    fun aRunningOperationBlocksEveryRow() {
        for (state in listOf(all, stateOf(approved = approved))) {
            val rows = aiModelRows(state.copy(aiOperation = ModelOperation.IMPORTING))
            assertTrue("$rows", rows.none { it.canUse || it.canDelete || it.canDownload })
        }
    }

    @Test
    fun anUnsupportedPhoneCanOnlyDelete() {
        for (unsupported in listOf<(SettingsUiState) -> SettingsUiState>(
            { it.copy(aiModelState = AiModelState.UnsupportedDevice) },
            { it.copy(aiDeviceHardware = phone.copy(isArm64 = false)) },
        )) {
            assertTrue(aiModelRows(unsupported(all)).all { it.canDelete && !it.canUse && !it.canDownload })
            assertFalse(aiModelRows(unsupported(stateOf(approved = approved))).any { it.canUse || it.canDownload })
        }
    }

    @Test
    fun anInstalledModelIsSwitchedOnWithoutFreeStorage() {
        val full = phone.copy(availableStorageBytes = 0L)

        assertEquals(AiToggleAction.ENABLE, aiToggleAction(all.copy(aiDeviceHardware = full)))
        assertEquals(AiToggleAction.NONE, aiToggleAction(stateOf().copy(aiDeviceHardware = full)))
    }

    @Test
    fun switchingOnWithoutAModelInUseDownloadsTheOfficialOne() {
        val pending = stateOf(candidate = candidate)

        assertEquals(AiToggleAction.DOWNLOAD, aiToggleAction(pending))
        assertEquals(
            AiToggleAction.CONFIRM_METERED,
            aiToggleAction(pending.copy(aiDeviceHardware = phone.copy(isMeteredNetwork = true))),
        )
    }

    @Test
    fun onlyTheOfficialModelInUseIsOfferedAnUpdate() {
        val latest = AiModelCatalog.ASSIST_MODEL.copy(id = "opensab-assist-0.5b-v3")
        val outdated = stateOf(official, active = ModelSlot.OFFICIAL).copy(aiLatestModel = latest)
        assertTrue(offersOfficialUpdate(outdated))
        assertFalse(offersOfficialUpdate(outdated.copy(aiLatestModel = AiModelCatalog.ASSIST_MODEL)))

        val lookalike = ImportedModel("a", descriptor("opensab-assist-pt.litertlm", catalogId = "opensab-assist-saf"))
        for (installed in listOf(null, official)) {
            val state = stateOf(installed, lookalike, active = ModelSlot.IMPORTED).copy(aiLatestModel = latest)
            assertFalse(offersOfficialUpdate(state))
        }
    }

    @Test
    fun deletingSaysWhatComesNext() {
        fun notice(state: SettingsUiState, row: Int) = aiDeleteNotice(state, aiModelRows(state)[row])
        val officialInUse = stateOf(official, approved, candidate, ModelSlot.OFFICIAL)

        assertEquals(AiDeleteNotice.KeepsOther("official"), notice(all, 1))
        assertEquals(
            AiDeleteNotice.TurnsAiOff,
            notice(stateOf(approved = approved, candidate = candidate, active = ModelSlot.IMPORTED), 1),
        )
        assertEquals(AiDeleteNotice.NotInUse, notice(officialInUse, 1))
        assertEquals(AiDeleteNotice.NotInUse, notice(all, 2))
        assertEquals(AiDeleteNotice.TurnsAiOff, notice(officialInUse, 0))
        assertEquals(AiDeleteNotice.NotInUse, notice(all, 0))
    }

    @Test
    fun importingAsksFirstWhenItWouldReplaceAModel() {
        assertNull(aiImportUi(stateOf(official, active = ModelSlot.OFFICIAL)).replaces)
        assertEquals(AiImportReplaces.Approved("approved"), aiImportUi(stateOf(approved = approved)).replaces)
        assertEquals(AiImportReplaces.Candidate("candidate"), aiImportUi(stateOf(candidate = candidate)).replaces)
        assertEquals(AiImportReplaces.Candidate("candidate"), aiImportUi(all).replaces)
    }

    @Test
    fun importingIsBlockedWithTheReason() {
        fun check(state: SettingsUiState, visible: Boolean, enabled: Boolean, blockedByBike: Boolean) {
            val ui = aiImportUi(state)
            assertEquals(listOf(visible, enabled, blockedByBike), listOf(ui.visible, ui.enabled, ui.blockedByBike))
        }
        check(stateOf(), visible = true, enabled = true, blockedByBike = false)
        check(stateOf().copy(aiChangesBlocked = true), visible = true, enabled = false, blockedByBike = true)
        for (operation in ModelOperation.entries) {
            check(stateOf().copy(aiOperation = operation), visible = true, enabled = false, blockedByBike = false)
        }
        assertFalse(aiImportUi(stateOf().copy(aiModelState = AiModelState.UnsupportedDevice)).visible)
        assertFalse(aiImportUi(stateOf().copy(aiDeviceHardware = phone.copy(isArm64 = false))).visible)
    }
}
