package com.opensab.app.ui.backup

import com.opensab.app.R
import com.opensab.app.ui.MainDispatcherRule
import com.opensab.domain.backup.LocalBackup
import com.opensab.domain.garage.GarageAction
import com.opensab.domain.garage.GarageSettings
import com.opensab.domain.garage.InMemoryGarageSecretStore
import com.opensab.domain.ride.Fix
import com.opensab.domain.ride.store.CloseKind
import com.opensab.domain.ride.store.FileRideStore
import com.opensab.domain.ride.store.RideCommand
import com.opensab.domain.safety.CrashAlertSettings
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.FakeSettingsRepository
import com.opensab.domain.settings.ThemeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@OptIn(ExperimentalCoroutinesApi::class)
class BackupViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @get:Rule
    val folder = TemporaryFolder()

    private val scope = CoroutineScope(Job() + Dispatchers.IO.limitedParallelism(1))
    private val documents = mutableMapOf<String, ByteArray>()
    @Volatile private var full = false
    @Volatile private var refused = false

    private val files = object : BackupFiles {
        val dir = lazy { folder.newFolder("temp") }
        override fun open(document: String): InputStream = documents[document]?.inputStream() ?: throw IOException("gone")
        override fun create(document: String): OutputStream = if (refused) throw IOException("refused") else object : ByteArrayOutputStream() {
            override fun close() {
                documents[document] = toByteArray()
                if (full) throw IOException("no space")
            }
        }
        override fun delete(document: String) {
            documents -= document
        }
        override fun temp(): File = File.createTempFile("temp", ".zip", dir.value)
        override fun clearTemp() {
            dir.value.listFiles()!!.forEach { it.delete() }
        }
    }

    private inner class Phone(name: String, initial: AppSettings = AppSettings()) {
        val settings = FakeSettingsRepository(initial)
        val root = folder.root.resolve(name)
        val store = FileRideStore(root, scope) { "$name-ride" }
        val viewModel = mainDispatcherRule.register(BackupViewModel(LocalBackup(settings, InMemoryGarageSecretStore(), store, store, folder.root.resolve("$name.restore"), { START + 86_400_000 }), files))

        fun send(intent: BackupUiIntent, until: (BackupUiState) -> Boolean): BackupUiState = runBlocking {
            viewModel.sendIntent(intent)
            withTimeout(20_000) { viewModel.uiState.first { !it.busy && until(it) } }
        }

        /**
         * Until this export ends: right after sending it, the state can still be the one the last export left.
         * It has to end in a state unlike the one before it, or the flow has nothing new to say.
         */
        fun export(document: String): BackupUiState {
            val last = viewModel.uiState.value.result
            return send(BackupUiIntent.Export(document)) { it.result != null && it.result !== last }
        }
    }

    @After
    fun tearDown() = scope.cancel()

    private fun line(state: BackupUiState) = when (val line = state.result!!.lines.first()) {
        is BackupLine.Text -> line.id
        is BackupLine.Count -> line.id
    }

    private fun old(name: String = "old") = Phone(
        name,
        AppSettings(themeMode = ThemeMode.DARK, safety = CrashAlertSettings(emergencyContactName = "Ana", emergencyContactPhone = "555")),
    ).apply {
        store.submit(RideCommand.Open("s", 1, null, null, START, 0))
        store.submit(RideCommand.Append("s", List(5) { Fix(START + it * 1_000L, 42.0 + it * 0.001, -8.0) }, emptyList()))
        store.submit(RideCommand.Close("s", CloseKind.SESSION_CLOSED, null, START + 4_000))
    }

    @Test
    fun aBackupIsSavedShownAndRestoredOnlyWhenConfirmed() {
        val old = old()
        old.send(BackupUiIntent.SetIncludeSensitive(true)) { it.includeSensitive }
        val saved = old.send(BackupUiIntent.Export("doc")) { it.result != null }
        assertEquals(listOf(BackupLine.Count(R.plurals.backup_done_saved, 1), BackupLine.Text(R.string.backup_done_sensitive)), saved.result!!.lines)
        assertFalse("the box is ticked again for the next one", saved.includeSensitive)
        assertEquals("no copy stays in the cache", 0, files.dir.value.list()!!.size)

        val new = Phone("new")
        val asked = new.send(BackupUiIntent.OpenBackup("doc")) { it.confirmation != null }.confirmation!!
        assertTrue(BackupLine.Text(R.string.backup_confirm_contact, "Ana · 555") in asked.lines)
        assertFalse("555" in asked.toString())
        assertEquals(ThemeMode.SYSTEM, runBlocking { new.settings.getSettings() }.themeMode)

        val done = new.send(BackupUiIntent.Confirm) { it.result != null }
        assertEquals(R.string.backup_done_restored, line(done))
        assertEquals(ThemeMode.DARK, runBlocking { new.settings.getSettings() }.themeMode)
        assertEquals(1, new.store.rides.value.size)
    }

    @Test
    fun aRestoreSaysThatItKeptTheCrashDetectionOfThisPhone() {
        val old = old()
        old.send(BackupUiIntent.SetIncludeSensitive(true)) { it.includeSensitive }
        old.send(BackupUiIntent.Export("doc")) { it.result != null }
        val mine = CrashAlertSettings(enabled = true, emergencyContactName = "Eva", emergencyContactPhone = "112")
        val phone = Phone("phone", AppSettings(safety = mine))

        val asked = phone.send(BackupUiIntent.OpenBackup("doc")) { it.confirmation != null }.confirmation!!
        assertFalse("a contact that will not be used", asked.lines.any { it is BackupLine.Text && it.id == R.string.backup_confirm_contact })
        val done = phone.send(BackupUiIntent.Confirm) { it.result != null }.result!!
        assertEquals(listOf(R.string.backup_done_restored, R.string.backup_done_safety_kept).map { BackupLine.Text(it) }, done.lines)
        assertEquals(mine, runBlocking { phone.settings.getSettings() }.safety)
    }

    @Test
    fun nothingOfTheScreenPrintsWhoOrWhere() {
        val line = BackupLine.Text(R.string.backup_confirm_contact, "Ana · 555")
        val confirmation = BackupConfirmation(1, 2, listOf(line))
        val result = BackupResult(failed = false, lines = listOf(line))
        val printed = listOf(
            line, confirmation, result, BackupUiState(confirmation = confirmation, result = result),
            BackupUiIntent.Export("content://Ana/555"), BackupUiIntent.OpenBackup("content://Ana/555"), BackupUiIntent.OpenGpx(listOf("content://Ana/555")),
        ).map { it.toString() }
        assertEquals(emptyList<String>(), printed.filter { "Ana" in it || "555" in it })
    }

    @Test
    fun cancellingLeavesNothingBehind() {
        old().send(BackupUiIntent.Export("doc")) { it.result != null }
        val new = Phone("new")
        new.send(BackupUiIntent.OpenBackup("doc")) { it.confirmation != null }
        assertNull(new.send(BackupUiIntent.Cancel) { it.confirmation == null }.result)
        runBlocking { new.store.flush() }
        assertEquals(0, new.root.list()!!.size)
        assertEquals(0, new.settings.updateCount)
    }

    /** One tick, one backup, however it ends. */
    @Test
    fun theSensitiveBoxIsClearedHoweverTheExportEnds() {
        val huge = "x".repeat(1024 * 1024)
        val ends = mapOf<String, (Phone) -> BackupUiState>(
            "closing fails" to { phone -> full = true; phone.export("doc").also { full = false } },
            "never opens" to { phone -> refused = true; phone.export("doc").also { refused = false } },
            "cannot be made" to { phone ->
                runBlocking { phone.settings.updateSettings { it.copy(quickReplies = listOf(huge)) } }
                phone.export("doc").also {
                    runBlocking { phone.settings.updateSettings { it.copy(quickReplies = emptyList()) } }
                }
            },
            "cancelled" to { phone -> phone.send(BackupUiIntent.ExportCancelled) { !it.includeSensitive } },
        )
        for ((end, run) in ends) {
            val phone = old(end)
            phone.send(BackupUiIntent.SetIncludeSensitive(true)) { it.includeSensitive }
            assertFalse(end, run(phone).includeSensitive)
            val next = phone.export(end)
            assertFalse(end, next.result!!.failed)
            assertEquals(end, BackupLine.Text(R.string.backup_done_not_sensitive), next.result.lines.last())
            assertFalse(end, "sensitive.json" in documents.getValue(end).decodeToString(throwOnInvalidSequence = false))
        }
    }

    @Test
    fun aBackupWithoutSensitiveDataSaysWhatItLeavesOut() {
        val old = old()
        val lines = listOf(R.string.backup_confirm_no_phrases, R.string.backup_confirm_no_motorcycle).map { BackupLine.Text(it) }
        for (sensitive in listOf(false, true)) {
            old.send(BackupUiIntent.SetIncludeSensitive(sensitive)) { it.includeSensitive == sensitive }
            old.send(BackupUiIntent.Export("doc$sensitive")) { "doc$sensitive" in documents && it.result != null }
            val asked = Phone("new$sensitive").send(BackupUiIntent.OpenBackup("doc$sensitive")) { it.confirmation != null }
            assertEquals(if (sensitive) emptyList() else lines, asked.confirmation!!.lines.filter { it in lines })
        }
    }

    @Test
    fun aGarageActionThatCannotBeMadeIsCountedAsSkipped() {
        val actions = listOf(GarageAction("a", "Door", "https://a.example/"), GarageAction("b", "Gate", "https://b.example/"))
        val old = Phone("old", AppSettings(garage = GarageSettings(actions = actions)))
        old.send(BackupUiIntent.SetIncludeSensitive(true)) { it.includeSensitive }
        old.send(BackupUiIntent.Export("doc")) { it.result != null }
        val out = ByteArrayOutputStream()
        ZipInputStream(documents.getValue("doc").inputStream()).use { from ->
            ZipOutputStream(out).use { to ->
                generateSequence { from.nextEntry }.forEach { entry ->
                    to.putNextEntry(ZipEntry(entry.name))
                    to.write(from.readBytes().decodeToString().replace("\"url\":\"https://b.example/\",", "").toByteArray())
                }
            }
        }
        documents["less"] = out.toByteArray()
        val lines = Phone("new").send(BackupUiIntent.OpenBackup("less")) { it.confirmation != null }.confirmation!!.lines
        assertTrue(BackupLine.Text(R.string.backup_confirm_garage, "Door") in lines)
        assertTrue(BackupLine.Count(R.plurals.backup_confirm_omitted, 1) in lines)
    }

    @Test
    fun ridesThatWaitForTheirPlaceAreShown() {
        val root = folder.root.resolve("phone")
        root.resolve(".import-x/rides/r").mkdirs()
        root.resolve(".import-x/committed").writeText("")
        root.resolve("r").mkdirs()
        root.resolve("r/left").writeText("something else")
        val state = runBlocking { withTimeout(20_000) { Phone("phone").viewModel.uiState.first { it.waiting > 0 } } }
        assertEquals(1, state.waiting)
    }

    @Test
    fun aDocumentThatCannotBeWrittenWholeIsDeletedAndSaid() {
        full = true
        val state = old().send(BackupUiIntent.Export("doc")) { it.result != null }
        assertTrue(state.result!!.failed)
        assertEquals(R.string.backup_error_save, line(state))
        assertFalse("doc" in documents)
    }

    @Test
    fun aBackupTooLargeToReadBackIsSaidWhenSaving() {
        val phone = Phone("phone", AppSettings(quickReplies = listOf("x".repeat(1024 * 1024))))
        documents["new"] = ByteArray(0)
        documents["older"] = "an older backup".toByteArray()
        for (document in listOf("new", "older")) {
            phone.send(BackupUiIntent.SetIncludeSensitive(true)) { it.includeSensitive }
            val state = phone.export(document)
            assertEquals(R.string.backup_error_save_too_large, line(state))
        }
        assertEquals("the empty one goes, the older one stays", setOf("older"), documents.keys)
    }

    @Test
    fun aFileThatIsNoBackupOrNoGpxSaysSo() {
        documents["text"] = "hello".toByteArray()
        val phone = Phone("phone")
        assertEquals(R.string.backup_error_not_backup, line(phone.send(BackupUiIntent.OpenBackup("text")) { it.result != null }))
        assertEquals(R.string.backup_error_not_gpx, line(phone.send(BackupUiIntent.OpenGpx(listOf("text"))) { it.result?.lines?.first() == BackupLine.Text(R.string.backup_error_not_gpx) }))
    }

    private companion object {
        const val START = 1_781_429_400_000L
    }
}
