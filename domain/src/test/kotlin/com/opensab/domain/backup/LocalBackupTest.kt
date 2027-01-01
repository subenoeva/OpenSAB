package com.opensab.domain.backup

import com.opensab.domain.audio.CueLoudness
import com.opensab.domain.garage.GarageAction
import com.opensab.domain.garage.GarageGeofence
import com.opensab.domain.garage.GarageHttpMethod
import com.opensab.domain.garage.GarageSecretStore
import com.opensab.domain.garage.GarageSettings
import com.opensab.domain.garage.InMemoryGarageSecretStore
import com.opensab.domain.garage.TokenChange
import com.opensab.domain.geo.LatLon
import com.opensab.domain.maintenance.OdometerLedger
import com.opensab.domain.ride.MarkerKind
import com.opensab.domain.ride.RideEvent
import com.opensab.domain.ride.T0
import com.opensab.domain.ride.east
import com.opensab.domain.ride.fixAt
import com.opensab.domain.ride.importer.GpxException
import com.opensab.domain.ride.importer.GpxProblem
import com.opensab.domain.ride.pausedRide
import com.opensab.domain.ride.store.CloseKind
import com.opensab.domain.ride.store.FileRideStore
import com.opensab.domain.ride.store.LoadedRide
import com.opensab.domain.ride.store.RideCommand
import com.opensab.domain.ride.store.RideDocument
import com.opensab.domain.ride.store.RideImporter
import com.opensab.domain.ride.store.RideRetention
import com.opensab.domain.ride.store.StagedImport
import com.opensab.domain.ride.store.TrackCodec
import com.opensab.domain.ride.store.shortRidePolicy
import com.opensab.domain.safety.CrashAlertSettings
import com.opensab.domain.safety.CrashSensitivity
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.rootMenuRows
import com.opensab.domain.settings.RootMenuRow
import com.opensab.domain.settings.RootMenuEntry
import com.opensab.domain.settings.FakeSettingsRepository
import com.opensab.domain.settings.RideMinimumDistance
import com.opensab.domain.settings.RideSettings
import com.opensab.domain.settings.RidingProfile
import com.opensab.domain.settings.RidingProfilePolicy
import com.opensab.domain.settings.SettingsRepository
import com.opensab.domain.settings.ThemeMode
import java.io.File
import java.io.IOException
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.descriptors.elementNames
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class LocalBackupTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val action = GarageAction("door", "Garage door", "https://hook.example/secret-path", body = "secret-body")
    private val configured = AppSettings(
        themeMode = ThemeMode.DARK,
        setupSeen = true,
        setupPage = "CALLS",
        safety = CrashAlertSettings(enabled = true, emergencyContactName = "Secret-Name", emergencyContactPhone = "+34 600 secret"),
        garage = GarageSettings(enabled = true, actions = listOf(action)),
        quickReplies = listOf("Secret-Reply"),
        quickMessages = listOf("Secret-Message"),
        coldStartMediaId = "secret:media",
        coldStartMediaLabel = "Secret-List",
        coldStartMediaPackage = "player",
        favoriteMediaPackage = "player",
    )

    private inner class Phone(
        scope: TestScope,
        name: String,
        settings: AppSettings = AppSettings(),
        val secrets: GarageSecretStore = InMemoryGarageSecretStore(),
        val settingsStore: SettingsRepository = FakeSettingsRepository(settings),
        step: () -> Unit = {},
    ) {
        val root: File = folder.root.resolve(name)
        val settings = SteppedSettings(settingsStore, step)
        val journal: File = folder.root.resolve("$name.restore")
        private var next = 0
        private val life = SupervisorJob(scope.backgroundScope.coroutineContext.job)
        val store = FileRideStore(
            root,
            CoroutineScope(scope.backgroundScope.coroutineContext + life),
            now = { T0 + scope.testScheduler.currentTime },
            shortRides = shortRidePolicy(settingsStore) { journal.exists() },
        ) { "$name-${next++}" }
        val backup = LocalBackup(this.settings, SteppedSecrets(secrets, step), store, SteppedImporter(store, step), journal, { T0 + 86_400_000L }, StandardTestDispatcher(scope.testScheduler)) {
            contactsRestored += runBlocking { settingsStore.getSettings().safety }
        }

        /** What the settings still had each time a contact was about to be replaced. */
        val contactsRestored = mutableListOf<CrashAlertSettings>()

        /** The process goes, and its timers with it. What it left is for another [Phone] of the same name. */
        fun die() = life.cancel()

        fun record(segment: String, startSeconds: Long = 0, onTrial: Boolean = false, canBeShort: Boolean = false) {
            store.submit(RideCommand.Open(segment, 7, "F8:55", "CB650R", T0 + startSeconds * 1_000, mergeWindowMillis = 0, onTrial = onTrial))
            val fixes = (0 until 20).map { fixAt(startSeconds + it, east(LatLon(42.5, -8.8), it * 10.0), speed = 10.0, altitude = 5.0) }
            store.submit(RideCommand.Append(segment, fixes, listOf(RideEvent.Marker(fixes[3].timeMillis, 42.5, -8.8, MarkerKind.CALL_INCOMING))))
            store.submit(RideCommand.Close(segment, CloseKind.SESSION_CLOSED, "test", fixes.last().timeMillis, canBeShort))
        }

        /** A ride of 190 m that the filter leaves on trial: where it is, once nobody can doubt it is hidden. */
        suspend fun recordOnTrial(segment: String, startSeconds: Long = 0): File {
            record(segment, startSeconds, onTrial = true, canBeShort = true)
            store.flush()
            val ride = root.resolve(".trials").listFiles().orEmpty().single { it.resolve(segment).isDirectory }
            assertTrue(ride.resolve("trial.json").exists())
            assertFalse(store.rides.value.any { it.id == ride.name })
            return ride
        }
    }

    /** Not an [Exception]: nothing in the app catches it, as nothing runs after a process is killed. */
    private class Killed : Error()

    private class SteppedSettings(private val real: SettingsRepository, private val step: () -> Unit) : SettingsRepository by real {
        override suspend fun updateSettings(transform: (AppSettings) -> AppSettings) {
            step()
            real.updateSettings(transform)
            step()
        }
    }

    private class SteppedSecrets(private val real: GarageSecretStore, private val step: () -> Unit) : GarageSecretStore by real {
        override fun setToken(actionId: String, url: String, token: String?) {
            step()
            real.setToken(actionId, url, token)
            step()
        }

        override fun replaceTokens(changes: List<TokenChange>): Boolean {
            step()
            return real.replaceTokens(changes).also { step() }
        }

        override fun removeToken(actionId: String, url: String) {
            step()
            real.removeToken(actionId, url)
            step()
        }
    }

    private class SteppedImporter(private val real: FileRideStore, private val step: () -> Unit) : RideImporter by real {
        override suspend fun commit(staged: StagedImport) {
            step()
            real.commit(staged)
            step()
        }

        override fun discard(staged: StagedImport) {
            step()
            real.discard(staged)
            step()
        }
    }

    private fun file(name: String = "backup.zip") = folder.root.resolve(name)

    private fun entries(file: File): Map<String, ByteArray> =
        ZipFile(file).use { zip -> zip.entries().toList().associate { it.name to zip.getInputStream(it).readBytes() } }

    private fun write(file: File, entries: Map<String, ByteArray>) = ZipOutputStream(file.outputStream()).use { zip ->
        for ((name, bytes) in entries) {
            zip.putNextEntry(ZipEntry(name))
            zip.write(bytes)
        }
    }

    private suspend fun Phone.problem(file: File): BackupProblem {
        try {
            backup.read(file)
        } catch (e: BackupException) {
            store.flush()
            assertEquals("a refused file leaves nothing", 0, root.listFiles().orEmpty().size)
            return e.problem
        }
        throw AssertionError("accepted")
    }

    @Test
    fun ridesAndSettingsComeBackOnAnotherPhone() = runTest {
        val old = Phone(this, "old", configured)
        old.record("s1")
        old.record("s2", startSeconds = 5_000)
        old.store.flush()
        val id = old.store.rides.value.last().id
        old.store.submit(RideCommand.Rename(id, "Costa"))
        old.store.submit(RideCommand.SetNotes(id, "notes ñ"))
        assertEquals(BackupWritten(2, 0), old.backup.write(file(), includeSensitive = false))

        val new = Phone(this, "new")
        val pending = new.backup.read(file())
        assertEquals("nothing changes before the rider confirms", AppSettings(), new.settings.getSettings())
        assertEquals(0, new.store.rides.value.size)
        assertEquals(2, pending.staged.rides.size)
        new.backup.apply(pending)

        fun RideDocument.anonymous() = copy(vehicleAddress = null, vehicleName = null, mileage = mileage.map { it.copy(vehicleAddress = null) })
        assertEquals(old.store.rides.value.map { it.anonymous() }, new.store.rides.value)
        fun content(ride: LoadedRide?) = ride!!.document.anonymous() to ride.segments.map { Triple(it.document!!.closeReason, it.fixes, it.events) }
        assertEquals(content(old.store.load(id)), content(new.store.load(id)))
        assertArrayEquals(old.root.resolve("$id/s1/track.bin").readBytes(), new.root.resolve("$id/s1/track.bin").readBytes())
        assertEquals(ThemeMode.DARK, new.settings.getSettings().themeMode)
    }

    @Test
    fun nothingSensitiveGoesInUnlessAsked() = runTest {
        val old = Phone(this, "old", configured)
        old.secrets.setToken(action.id, action.url, "secret-token")
        old.backup.write(file(), includeSensitive = false)

        val written = entries(file())
        assertEquals(setOf("manifest.json", "settings.json"), written.keys)
        assertFalse(written.values.any { "secret" in it.decodeToString().lowercase() })
    }

    @Test
    fun theMotorcycleGoesInOnlyWithTheSensitiveData() = runTest {
        val old = Phone(this, "old", configured).apply { record("s1") }
        for (sensitive in listOf(false, true)) {
            old.backup.write(file(), sensitive)
            val said = entries(file()).values.any { bytes -> bytes.decodeToString().let { "F8:55" in it || "CB650R" in it } }
            assertEquals(sensitive, said)
            val new = Phone(this, "new$sensitive")
            new.backup.apply(new.backup.read(file()))
            val ride = new.store.rides.value.single()
            assertEquals(if (sensitive) "F8:55" to "CB650R" else null to null, ride.vehicleAddress to ride.vehicleName)
        }
        // The screen says so of any file without the sensitive part, whoever wrote it.
        write(file("made.zip"), entries(file()) - "sensitive.json")
        assertNull(Phone(this, "made").backup.read(file("made.zip")).staged.rides.single().vehicleAddress)
    }

    @Test
    fun aRideThatCannotBeReadOrWaitsIsCountedAsLeftOut() = runTest {
        val old = Phone(this, "old").apply { record("s1"); record("s2", 5_000) }
        old.store.flush()
        old.root.resolve(old.store.rides.value.first().id).resolve("ride.json").writeText("{")
        assertEquals(BackupWritten(1, 1), old.backup.write(file(), includeSensitive = false))

        val root = folder.root.resolve("waits")
        root.resolve(".import-x/rides/r").mkdirs()
        root.resolve(".import-x/committed").writeText("")
        root.resolve("r").mkdirs()
        root.resolve("r/left").writeText("something else")
        assertEquals(BackupWritten(0, 1), Phone(this, "waits").backup.write(file(), includeSensitive = false))
    }

    private val filtered = AppSettings(rides = RideSettings(minimumDistance = RideMinimumDistance.SHORT))

    /** Past the end of the trial of anything recorded so far. */
    private fun TestScope.letTrialsEnd() {
        advanceTimeBy(20 * 60_000)
        runCurrent()
    }

    @Test
    fun aRideOnTrialIsNotInTheBackup() = runTest {
        val old = Phone(this, "old", filtered).apply { record("s1") }
        old.recordOnTrial("s2", startSeconds = 5_000)

        assertEquals(BackupWritten(1, 0), old.backup.write(file(), includeSensitive = false))
        assertEquals(listOf("s1"), entriesOfSegments(file()))
    }

    private fun entriesOfSegments(file: File) = entries(file).keys.filter { it.endsWith("track.bin") }.map { it.split('/').dropLast(1).last() }

    @Test
    fun restoringOffKeepsARideWhoseWindowPassed() = runTest {
        Phone(this, "other").backup.write(file(), includeSensitive = false)
        val phone = Phone(this, "phone", filtered)
        val ride = phone.recordOnTrial("s1")

        phone.backup.apply(phone.backup.read(file()))
        assertEquals(RideMinimumDistance.OFF, phone.settings.getSettings().rides.minimumDistance)
        phone.die()
        letTrialsEnd()
        assertTrue("still hidden", ride.resolve("trial.json").exists())

        val restarted = Phone(this, "phone", settingsStore = phone.settingsStore)
        restarted.store.flush()

        assertEquals(listOf(ride.name), restarted.store.rides.value.map { it.id })
    }

    @Test
    fun aDeadlineInTheMiddleOfARestoreNeitherBlocksNorDiscards() = runTest {
        Phone(this, "other", filtered).apply { record("theirs") }.backup.write(file(), includeSensitive = false)
        val wrote = CompletableDeferred<Unit>()
        val goOn = CompletableDeferred<Unit>()
        val real = FakeSettingsRepository(filtered)
        val held = object : SettingsRepository by real {
            override suspend fun updateSettings(transform: (AppSettings) -> AppSettings) {
                real.updateSettings(transform)
                wrote.complete(Unit)
                goOn.await()
            }
        }
        val phone = Phone(this, "phone", settingsStore = held)
        val ride = phone.recordOnTrial("mine")
        val pending = phone.backup.read(file())
        val restore = backgroundScope.async { phone.backup.apply(pending) }
        wrote.await()

        letTrialsEnd()
        phone.store.flush()
        assertTrue(ride.resolve("trial.json").exists())
        goOn.complete(Unit)
        withTimeout(10_000) { restore.await() }

        phone.store.flush()
        assertEquals(listOf(listOf("theirs")), phone.store.rides.value.map { it.segmentIds })
    }

    @Test
    fun aContactNobodyCanDialNeverReplacesAGoodOne() = runTest {
        val bad = configured.copy(safety = configured.safety.copy(emergencyContactPhone = "1"))
        Phone(this, "old", bad).backup.write(file(), includeSensitive = true)
        val mine = CrashAlertSettings(emergencyContactName = "Ana", emergencyContactPhone = "112")
        val new = Phone(this, "new", AppSettings(safety = mine))
        new.backup.apply(new.backup.read(file()))
        assertEquals("112", new.settings.getSettings().safety.emergencyContactPhone)

        val nobody = Phone(this, "nobody")
        nobody.backup.apply(nobody.backup.read(file()))
        assertFalse(nobody.settings.getSettings().safety.enabled)
    }

    @Test
    fun aContactOnItsWayInIsToldFromInsideTheWriteThatBringsIt() = runTest {
        Phone(this, "old", configured).backup.write(file("whole.zip"), includeSensitive = true)
        Phone(this, "old2", configured).backup.write(file("plain.zip"), includeSensitive = false)
        val mine = CrashAlertSettings(emergencyContactName = "Ana", emergencyContactPhone = "112")

        for ((name, safety, file, told) in listOf(
            Case("replaced", mine, "whole.zip", listOf(mine)),
            Case("without a contact", mine, "plain.zip", emptyList()),
            Case("kept", mine.copy(enabled = true), "whole.zip", emptyList()),
        )) {
            val phone = Phone(this, name, AppSettings(safety = safety))
            phone.backup.apply(phone.backup.read(file(file)))
            assertEquals(name, told, phone.contactsRestored)
        }
    }

    private data class Case(val name: String, val safety: CrashAlertSettings, val file: String, val told: List<CrashAlertSettings>)

    private val protecting = CrashAlertSettings(enabled = true, emergencyContactName = "Ana", emergencyContactPhone = "112", countdownSeconds = 45, sensitivity = CrashSensitivity.HIGH)

    /** On, off and on with nobody to call, each with and without its contact in the file. */
    private suspend fun TestScope.backupsOfOtherCrashSettings(): Map<String, File> = buildMap {
        val others = mapOf("on" to configured.safety, "off" to configured.safety.copy(enabled = false), "nobody" to CrashAlertSettings(enabled = true))
        for ((what, safety) in others) {
            for (sensitive in listOf(false, true)) {
                val name = "$what, sensitive=$sensitive"
                Phone(this@backupsOfOtherCrashSettings, "from $what $sensitive", configured.copy(safety = safety)).backup.write(file("$what$sensitive.zip"), sensitive)
                put(name, file("$what$sensitive.zip"))
            }
        }
    }

    @Test
    fun aRestoreNeverTouchesACrashDetectionThatProtects() = runTest {
        for ((name, file) in backupsOfOtherCrashSettings()) {
            val phone = Phone(this, "on $name", AppSettings(safety = protecting))
            val pending = phone.backup.read(file)
            assertTrue(name, pending.keepsSafety)
            assertTrue("$name: said", phone.backup.apply(pending))
            assertEquals(name, protecting, phone.settings.getSettings().safety)
            assertEquals("$name: the rest is restored", ThemeMode.DARK, phone.settings.getSettings().themeMode)
        }
    }

    @Test
    fun aCrashDetectionThatProtectsNobodyTakesTheOneInTheBackup() = runTest {
        val backups = backupsOfOtherCrashSettings()
        val unprotected = mapOf("off" to protecting.copy(enabled = false), "nobody" to protecting.copy(emergencyContactPhone = "1"))
        for ((why, safety) in unprotected) {
            val phone = Phone(this, "un $why", AppSettings(safety = safety))
            val pending = phone.backup.read(backups.getValue("on, sensitive=true"))
            assertFalse(why, pending.keepsSafety)
            assertFalse("$why: said", phone.backup.apply(pending))
            assertEquals(why, configured.safety, phone.settings.getSettings().safety)
        }
    }

    @Test
    fun aRestoreCutAnywhereNeverTouchesACrashDetectionThatProtects() = runTest {
        val backups = backupsOfOtherCrashSettings()
        for (name in listOf("off, sensitive=false", "off, sensitive=true", "on, sensitive=true")) {
            var cut = 0
            var finished = false
            while (!finished) {
                var left = Int.MAX_VALUE
                val secrets = InMemoryGarageSecretStore()
                val phone = Phone(this, "cut $name $cut", AppSettings(safety = protecting), secrets, step = { if (left-- == 0) throw Killed() })
                val pending = phone.backup.read(backups.getValue(name))
                left = cut
                finished = lives { phone.backup.apply(pending) }
                left = Int.MAX_VALUE
                assertEquals("$name at $cut, before the next start", protecting, phone.settings.getSettings().safety)
                assertTrue(Phone(this, "cut $name $cut", secrets = secrets, settingsStore = phone.settingsStore).backup.recover())
                assertEquals("$name at $cut", protecting, phone.settings.getSettings().safety)
                cut++
            }
        }
    }

    /** What the rider does to the crash detection behind the back of a restore. */
    private val edits = mapOf<String, (CrashAlertSettings) -> CrashAlertSettings>(
        "turns it on" to { if (it.dialablePhone() == null) protecting else it.copy(enabled = true) },
        "turns it off" to { it.copy(enabled = false) },
        "changes the contact" to { it.copy(emergencyContactPhone = "113") },
    )

    private enum class Moment { BEFORE_THE_WRITE, BEFORE_A_WRITE_THAT_GOES_ON, BEFORE_THE_COMMIT, UNDO_PENDING, DURING_THE_UNDO, AFTER_THE_UNDO_IS_WRITTEN }

    /** Runs [apply] of [backup] on a phone with [before], dies or fails, lets the rider [edit] at [moment], and starts again. */
    private suspend fun TestScope.cutWith(name: String, backup: File, before: AppSettings, moment: Moment, edit: (AppSettings) -> AppSettings): AppSettings {
        val settings = FakeSettingsRepository(before)
        val secrets = InMemoryGarageSecretStore()
        val rides = Phone(this, name).store
        val journal = folder.root.resolve("$name.cut")
        var beforeWrite: () -> Unit = {}
        var afterWrite: () -> Unit = {}
        var onCommit: () -> Unit = {}
        fun process() = LocalBackup(
            object : SettingsRepository by settings {
                override suspend fun updateSettings(transform: (AppSettings) -> AppSettings) {
                    beforeWrite()
                    settings.updateSettings(transform)
                    afterWrite()
                }
            },
            secrets, rides,
            object : RideImporter by rides {
                override suspend fun commit(staged: StagedImport) = onCommit()
            },
            journal, { T0 + 86_400_000L }, StandardTestDispatcher(testScheduler),
        )
        val rider = { settings.set(edit) }
        val once = { act: () -> Unit -> var left = true; { if (left) { left = false; act() } } }

        val first = process()
        val pending = first.read(backup)
        onCommit = { throw Killed() }
        when (moment) {
            Moment.BEFORE_THE_WRITE -> beforeWrite = { rider(); throw Killed() }
            Moment.BEFORE_A_WRITE_THAT_GOES_ON -> beforeWrite = once(rider)
            Moment.BEFORE_THE_COMMIT -> onCommit = { rider(); throw Killed() }
            Moment.UNDO_PENDING -> onCommit = { beforeWrite = { throw IOException("full") }; throw IOException("full") }
            else -> Unit
        }
        val end = runCatching { first.apply(pending) }.exceptionOrNull()
        assertTrue("$name: $end", if (moment == Moment.UNDO_PENDING) end is RestoreNotUndoneException else end is Killed)
        beforeWrite = {}
        when (moment) {
            Moment.UNDO_PENDING -> rider()
            Moment.DURING_THE_UNDO -> beforeWrite = once(rider)
            Moment.AFTER_THE_UNDO_IS_WRITTEN -> {
                afterWrite = { rider(); throw Killed() }
                assertFalse(name, lives { process().recover() })
                afterWrite = {}
            }
            else -> Unit
        }
        assertTrue(name, process().recover())
        assertFalse(name, journal.exists())
        return settings.getSettings()
    }

    @Test
    fun undoingNeverTurnsOffWhatTheRiderTurnedOnBeforeTheRestoreWroteAnything() = runTest {
        val off = configured.copy(safety = configured.safety.copy(enabled = false))
        val backup = backupsOfOtherCrashSettings().getValue("on, sensitive=true")
        // Exactly what the restore was about to write, but written by the rider.
        val now = cutWith("own", backup, off, Moment.BEFORE_THE_WRITE) { it.copy(safety = configured.safety) }
        assertEquals(configured.safety, now.safety)
    }

    @Test
    fun undoingNeverTurnsOnWhatTheRiderTurnedOffSince() = runTest {
        val backup = backupsOfOtherCrashSettings().getValue("on, sensitive=true")
        val now = cutWith("off", backup, AppSettings(safety = protecting), Moment.UNDO_PENDING) { it.copy(safety = it.safety.copy(enabled = false)) }
        assertEquals(protecting.copy(enabled = false), now.safety)
        assertEquals("the rest is undone", ThemeMode.SYSTEM, now.themeMode)
    }

    @Test
    fun whateverTheRiderDoesToTheCrashDetectionOutlivesTheUndo() = runTest {
        val backups = backupsOfOtherCrashSettings()
        val starts = mapOf("on" to protecting, "off" to protecting.copy(enabled = false), "never set" to CrashAlertSettings())
        var edited = 0
        for (backup in listOf("on, sensitive=true", "off, sensitive=true", "on, sensitive=false", "off, sensitive=false")) {
            for ((start, safety) in starts) for ((what, edit) in edits) for (moment in Moment.entries) {
                val before = AppSettings(safety = safety)
                var expected = safety
                val name = "$backup over $start, $what, $moment".replace(' ', '-')
                val now = cutWith(name, backups.getValue(backup), before, moment) {
                    val new = edit(it.safety)
                    // Leaving it as it is is no decision of the rider: what the restore wrote is undone.
                    if (new != it.safety) { expected = new; edited++ }
                    it.copy(safety = new)
                }
                assertEquals(name, before.copy(safety = expected), now)
            }
        }
        assertTrue("$edited", edited > 100)
    }

    @Test
    fun undoingLeavesEverySettingTheRiderChangedAndOnlyThose() = runTest {
        val restored = configured.copy(
            quickReplies = listOf("restored"),
            favoriteMediaPackage = "player", coldStartMediaId = "old", coldStartMediaLabel = "Old", coldStartMediaPackage = "player",
            rides = RideSettings(retention = RideRetention.ONE_YEAR, exportTrimMeters = 100),
        )
        Phone(this, "from", restored).backup.write(file(), includeSensitive = true)
        val now = cutWith("rest", file(), AppSettings(), Moment.UNDO_PENDING) {
            it.copy(ctsClockSync = false, coldStartMediaId = "new", coldStartMediaLabel = "New", rides = it.rides.copy(exportTrimMeters = 300))
        }
        val expected = AppSettings(
            ctsClockSync = false,
            // The four only make sense together.
            favoriteMediaPackage = "player", coldStartMediaId = "new", coldStartMediaLabel = "New", coldStartMediaPackage = "player",
            rides = RideSettings(exportTrimMeters = 300),
        )
        assertEquals(expected, now)
    }

    /** The token is as much the rider's as the settings. */
    @Test
    fun undoingLeavesTheTokenTheRiderChanged() = runTest {
        val old = Phone(this, "old", configured)
        old.secrets.setToken(action.id, action.url, "restored")
        old.backup.write(file(), includeSensitive = true)
        for ((edit, expected) in listOf(null to "mine", "changed" to "changed")) {
            val secrets = InMemoryGarageSecretStore()
            secrets.setToken(action.id, action.url, "mine")
            val phone = Phone(this, "token $edit", configured, secrets)
            val cut = LocalBackup(phone.settings, secrets, phone.store, object : RideImporter by phone.store {
                override suspend fun commit(staged: StagedImport) = throw Killed()
            }, phone.journal, { T0 + 86_400_000L }, StandardTestDispatcher(testScheduler))
            assertFalse(lives { cut.apply(cut.read(file())) })
            assertEquals("restored", secrets.getToken(action.id, action.url))
            if (edit != null) secrets.setToken(action.id, action.url, edit)
            assertTrue(Phone(this, "token $edit", secrets = secrets, settingsStore = phone.settingsStore).backup.recover())
            assertEquals(expected, secrets.getToken(action.id, action.url))
        }
    }

    /** Runs [edit] once, right after the undo reads the token of [slot], which it needs to compare. */
    private class EditedWhileCompared(private val real: GarageSecretStore, private val slot: String, private val edit: () -> Unit) : GarageSecretStore by real {
        private var left = true

        override fun getToken(actionId: String, url: String): String? = real.getToken(actionId, url).also {
            if (actionId == slot && left) { left = false; edit() }
        }
    }

    @Test
    fun aTokenSavedWhileTheUndoComparesIsNeverOverwritten() = runTest {
        val old = Phone(this, "old", configured)
        old.secrets.setToken(action.id, action.url, "restored")
        old.backup.write(file(), includeSensitive = true)
        for ((had, before) in mapOf("had it" to configured, "brought by the restore" to AppSettings())) {
            for (moment in listOf("before", "restore-applied:door", "restore-undo:door")) {
                val name = "$had, $moment"
                val secrets = InMemoryGarageSecretStore()
                if (before == configured) secrets.setToken(action.id, action.url, "mine")
                val phone = Phone(this, name.replace(':', '-'), before, secrets)
                val cut = LocalBackup(phone.settings, secrets, phone.store, object : RideImporter by phone.store {
                    override suspend fun commit(staged: StagedImport) = throw Killed()
                }, phone.journal, { T0 + 86_400_000L }, StandardTestDispatcher(testScheduler))
                assertFalse(name, lives { cut.apply(cut.read(file())) })

                val edit = { secrets.setToken(action.id, action.url, "edited") }
                if (moment == "before") edit()
                val next = Phone(this, name.replace(':', '-'), secrets = EditedWhileCompared(secrets, moment, edit), settingsStore = phone.settingsStore)
                assertTrue(name, next.backup.recover())
                assertEquals(name, "edited", secrets.getToken(action.id, action.url))
                assertEquals("$name: a token without its action is lost", listOf(action), phone.settingsStore.getSettings().garage.actions)
                assertEquals("$name: the rest is undone", before.themeMode, phone.settingsStore.getSettings().themeMode)
            }
        }
    }

    /** Changes one setting at a time, so nothing hides behind another. */
    @Test
    fun aKeyTheBackupDoesNotHaveChangesNothingHere() = runTest {
        Phone(this, "old", AppSettings()).backup.write(file(), includeSensitive = true)
        val good = entries(file())
        val mine = configured.copy(
            quickMessagesEnabled = true,
            autoConnect = false,
            ridingProfile = RidingProfile.POCKET,
            safety = protecting.copy(enabled = false),
            rides = RideSettings(retention = RideRetention.ONE_YEAR, exportTrimMeters = 300),
        )
        val settings = Json.parseToJsonElement(good.getValue("settings.json").decodeToString()).jsonObject
        fun JsonObject.without(path: List<String>): JsonObject = JsonObject(
            if (path.size == 1) this - path else this + (path[0] to getValue(path[0]).jsonObject.without(path.drop(1))),
        )
        val absent = settings.keys.map(::listOf) + listOf("rides", "ai", "safety").flatMap { group -> settings.getValue(group).jsonObject.keys.map { listOf(group, it) } }
        fun tree(settings: AppSettings) = allKeys.encodeToJsonElement(AppSettings.serializer(), settings)
        fun at(tree: JsonElement, path: List<String>) = path.fold(tree) { at, key -> at.jsonObject.getValue(key) }
        for (path in absent) {
            write(file("less.zip"), good + ("settings.json" to settings.without(path).toString().toByteArray()))
            val phone = Phone(this, "less " + path.joinToString("."), mine)
            phone.backup.apply(phone.backup.read(file("less.zip")))
            assertEquals("$path", at(tree(mine), path), at(tree(phone.settings.getSettings()), path))
        }
        write(file("none.zip"), good - "sensitive.json" + ("settings.json" to "{}".toByteArray()))
        val phone = Phone(this, "none", mine)
        phone.backup.apply(phone.backup.read(file("none.zip")))
        assertEquals(mine, phone.settings.getSettings().copy(restoredBy = null))
    }

    @Test
    fun aBackupFromBeforeQuickMessagesLeavesThemAsTheyAre() = runTest {
        Phone(this, "old", AppSettings(themeMode = ThemeMode.DARK)).backup.write(file(), includeSensitive = false)
        val good = entries(file())
        val settings = Json.parseToJsonElement(good.getValue("settings.json").decodeToString()).jsonObject
        write(file("v1.zip"), good + ("settings.json" to JsonObject(settings - listOf("quickMessages", "quickMessagesEnabled")).toString().toByteArray()))
        val phone = Phone(this, "new", AppSettings(quickMessagesEnabled = true, quickMessages = listOf("Home soon")))
        phone.backup.apply(phone.backup.read(file("v1.zip")))
        val now = phone.settings.getSettings()
        assertEquals(ThemeMode.DARK, now.themeMode)
        assertEquals(true to listOf("Home soon"), now.quickMessagesEnabled to now.quickMessages)
    }

    @Test
    fun theRidingPreferencesComeBack() = runTest {
        val theirs = AppSettings(ridingProfile = RidingProfile.MOUNT, readMenusAloud = false, soundCueLoudness = CueLoudness.LOUD)
        Phone(this, "old", theirs).backup.write(file(), includeSensitive = false)
        val phone = Phone(this, "new", AppSettings())
        phone.backup.apply(phone.backup.read(file()))
        assertEquals(theirs, phone.settings.getSettings().copy(restoredBy = null))
    }

    @Test
    fun aBackupFromBeforeProfilesLeavesTheOneHere() = runTest {
        Phone(this, "old", AppSettings(keepScreenOnWhileRiding = false)).backup.write(file(), includeSensitive = false)
        val good = entries(file())
        val settings = Json.parseToJsonElement(good.getValue("settings.json").decodeToString()).jsonObject
        write(file("v1.zip"), good + ("settings.json" to JsonObject(settings - "ridingProfile").toString().toByteArray()))
        for (mine in listOf(null, RidingProfile.MOUNT)) {
            val phone = Phone(this, "new$mine", AppSettings(ridingProfile = mine))
            phone.backup.apply(phone.backup.read(file("v1.zip")))
            val now = phone.settings.getSettings()
            assertEquals(mine, now.ridingProfile)
            assertFalse(now.keepScreenOnWhileRiding)
        }
    }

    /** The versions with a screen that opened by itself said so in their backups. */
    @Test
    fun aBackupThatSaysWhatOpensByItselfComesInWithoutIt() = runTest {
        val theirs = AppSettings(themeMode = ThemeMode.DARK, ridingProfile = RidingProfile.MOUNT)
        Phone(this, "old", theirs).backup.write(file(), includeSensitive = true)
        val good = entries(file())
        val settings = Json.parseToJsonElement(good.getValue("settings.json").decodeToString()).jsonObject
        for ((name, value) in mapOf("on" to "true", "damaged" to "5")) {
            val old = settings + listOf("autoOpenRiding", "autoOpenOffered").associateWith { Json.parseToJsonElement(value) }
            write(file("$name.zip"), good + ("settings.json" to JsonObject(old).toString().toByteArray()))
            val phone = Phone(this, name, AppSettings())
            phone.backup.apply(phone.backup.read(file("$name.zip")))
            assertEquals(name, theirs, phone.settings.getSettings().copy(restoredBy = null))
        }
    }

    /** The versions that let nothing change what was set by hand kept a list of it, also in their backups. */
    @Test
    fun aBackupThatSaysWhatWasSetByHandComesInAndShieldsNothing() = runTest {
        Phone(this, "old", AppSettings(keepScreenOnWhileRiding = false)).backup.write(file(), includeSensitive = true)
        val good = entries(file())
        val settings = Json.parseToJsonElement(good.getValue("settings.json").decodeToString()).jsonObject
        for ((name, manual) in mapOf("list" to """["keepScreenOnWhileRiding"]""", "damaged" to "5")) {
            write(file("$name.zip"), good + ("settings.json" to JsonObject(settings + ("manualRidingSettings" to Json.parseToJsonElement(manual))).toString().toByteArray()))
            val phone = Phone(this, name, AppSettings())
            phone.backup.apply(phone.backup.read(file("$name.zip")))
            val now = phone.settings.getSettings()
            assertFalse(name, now.keepScreenOnWhileRiding)
            assertTrue(name, RidingProfilePolicy.apply(now, RidingProfile.MOUNT, shown = now).keepScreenOnWhileRiding)
        }
    }

    /** What this version cannot read is as good as absent. */
    @Test
    fun aValueThisVersionDoesNotKnowChangesNothingHere() = runTest {
        Phone(this, "old", AppSettings()).backup.write(file(), includeSensitive = false)
        val good = entries(file())
        val changed = good.getValue("settings.json").decodeToString().replace("\"themeMode\":\"SYSTEM\"", "\"themeMode\":\"SEPIA\"")
        assertTrue("SEPIA" in changed)
        write(file("later.zip"), good + ("settings.json" to changed.toByteArray()))
        val phone = Phone(this, "new", AppSettings(themeMode = ThemeMode.DARK))
        phone.backup.apply(phone.backup.read(file("later.zip")))
        assertEquals(ThemeMode.DARK, phone.settings.getSettings().themeMode)
    }

    /** Partial sensitive data: a garage without its switch, and an action without its token. */
    @Test
    fun whatTheSensitivePartDoesNotHaveChangesNothingHere() = runTest {
        Phone(this, "old", configured).backup.write(file(), includeSensitive = true)
        val good = entries(file())
        val sensitive = Json.parseToJsonElement(good.getValue("sensitive.json").decodeToString()).jsonObject
        val garage = sensitive.getValue("garage").jsonObject
        write(file("less.zip"), good + ("sensitive.json" to JsonObject(sensitive - "tokens" + ("garage" to JsonObject(garage - "enabled"))).toString().toByteArray()))
        for (on in listOf(true, false)) {
            val phone = Phone(this, "new$on", AppSettings(garage = GarageSettings(enabled = on)))
            phone.secrets.setToken(action.id, action.url, "mine")
            phone.backup.apply(phone.backup.read(file("less.zip")))
            assertEquals(GarageSettings(on, listOf(action)), phone.settings.getSettings().garage)
            assertEquals("mine", phone.secrets.getToken(action.id, action.url))
        }
    }

    /** The name here is of the number here. */
    @Test
    fun aContactWithoutItsNameNeverTakesTheNameOfAnother() = runTest {
        Phone(this, "old", configured).backup.write(file(), includeSensitive = true)
        val good = entries(file())
        val sensitive = Json.parseToJsonElement(good.getValue("sensitive.json").decodeToString()).jsonObject
        write(file("less.zip"), good + ("sensitive.json" to JsonObject(sensitive - "contactName").toString().toByteArray()))
        for ((phoneNumber, name) in mapOf(configured.safety.emergencyContactPhone to "Ana", "112" to "")) {
            val phone = Phone(this, "new$name", AppSettings(safety = CrashAlertSettings(emergencyContactName = "Ana", emergencyContactPhone = phoneNumber)))
            phone.backup.apply(phone.backup.read(file("less.zip")))
            assertEquals(name to configured.safety.emergencyContactPhone, phone.settings.getSettings().safety.let { it.emergencyContactName to it.emergencyContactPhone })
        }
    }

    private val allKeys = Json { encodeDefaults = true }
    private val full = GarageAction("door", "Mine", "https://mine.example/x", GarageHttpMethod.GET, "my-body", GarageGeofence(1.0, 2.0, 300))
    private val other = GarageAction("door", "Theirs", "https://theirs.example/y", GarageHttpMethod.POST, "their-body", GarageGeofence(3.0, 4.0, 500))

    /** Restores a backup whose only garage action is [action], as it is in the file, on a phone with [mine]. */
    private suspend fun TestScope.restoreAction(name: String, action: JsonObject, mine: List<GarageAction>, token: String? = "theirs", garage: GarageSettings = GarageSettings(enabled = true)): Pair<Phone, PendingImport.Backup> {
        val old = Phone(this, "old", configured)
        old.backup.write(file(), includeSensitive = true)
        val good = entries(file())
        val sensitive = Json.parseToJsonElement(good.getValue("sensitive.json").decodeToString()).jsonObject
        val theirs = JsonObject(sensitive.getValue("garage").jsonObject + ("actions" to JsonArray(listOf(action))))
        val tokens = JsonObject(mapOf("door" to JsonPrimitive(token)))
        write(file("made.zip"), good + ("sensitive.json" to JsonObject(sensitive + ("garage" to theirs) + ("tokens" to tokens)).toString().toByteArray()))
        val phone = Phone(this, name, AppSettings(garage = garage.copy(actions = mine)))
        mine.forEach { phone.secrets.setToken(it.id, it.url, "mine") }
        val pending = phone.backup.read(file("made.zip"))
        phone.backup.apply(pending)
        return phone to pending
    }

    private fun json(action: GarageAction) = allKeys.encodeToJsonElement(GarageAction.serializer(), action).jsonObject

    private fun JsonObject.at(path: List<String>): JsonElement = path.fold(this as JsonElement) { at, key -> at.jsonObject.getValue(key) }

    private fun JsonObject.with(path: List<String>, value: JsonElement?): JsonObject {
        val inner = if (path.size == 1) value else getValue(path[0]).jsonObject.with(path.drop(1), value)
        return JsonObject(if (inner == null) this - path[0] else this + (path[0] to inner))
    }

    @Test
    fun aGarageActionWithoutItsBodyAndWithAnUnknownMethodKeepsTheOnesHere() = runTest {
        val partial = JsonObject(json(full.copy(name = "Renamed")) - "body" + ("method" to JsonPrimitive("FUTURE")))
        val (phone, pending) = restoreAction("new", partial, listOf(full))
        assertEquals(listOf(full.copy(name = "Renamed")), phone.settings.getSettings().garage.actions)
        assertEquals(0, pending.omitted)
    }

    /** Walks the fields the class has, so a new one is walked too. */
    @Test
    fun everyFieldOfAGarageActionThatIsAbsentOrUnknownStaysAsItIsHere() = runTest {
        fun paths(tree: JsonObject): List<List<String>> = tree.flatMap { (name, value) ->
            listOf(listOf(name)) + if (value is JsonObject) paths(value).map { listOf(name) + it } else emptyList()
        }
        val fields = paths(json(other)) - listOf(listOf("id"))
        for (path in fields) assertNotEquals("$path: both examples need a value of their own", json(full).at(path), json(other).at(path))
        assertEquals("every field needs an example", GarageAction.serializer().descriptor.elementNames.toSet(), json(other).filterValues { it != JsonNull }.keys)

        val mayBeAbsent = setOf(listOf("body"), listOf("geofence"))
        for (path in fields) for (value in listOf(null, JsonArray(emptyList()))) {
            val name = path.joinToString("-") + if (value == null) "-absent" else "-unknown"
            val changed = json(other).with(path, value)
            val (phone, pending) = restoreAction("here-$name", changed, listOf(full))
            val now = phone.settings.getSettings().garage.actions.single()
            assertEquals(name, json(other).with(path, json(full).at(path)), json(now))
            assertEquals(name, 0, pending.omitted)
            assertEquals("$name: a token never follows to an address the backup does not say", if (path == listOf("url")) "mine" else "theirs", phone.secrets.getToken("door", now.url))

            val (empty, omitting) = restoreAction("new-$name", changed, emptyList())
            val created = empty.settings.getSettings().garage.actions
            if (value == null && path in mayBeAbsent) {
                assertEquals(name, changed.with(path, JsonNull), json(created.single()))
                assertEquals(name, 0, omitting.omitted)
            } else {
                assertEquals(name, emptyList<GarageAction>(), created)
                assertEquals(name, 1, omitting.omitted)
                assertNull(name, empty.secrets.getToken("door", other.url))
            }
        }
    }

    @Test
    fun anExplicitNullErasesAndOneThatCannotBeNullChangesNothing() = runTest {
        val nulls = json(other).with(listOf("body"), JsonNull).with(listOf("geofence"), JsonNull).with(listOf("method"), JsonNull)
        val (phone, _) = restoreAction("new", nulls, listOf(full), token = null)
        assertEquals(listOf(other.copy(body = null, geofence = null, method = GarageHttpMethod.GET)), phone.settings.getSettings().garage.actions)

        val (same, _) = restoreAction("same", json(full), listOf(full), token = null)
        assertNull(same.secrets.getToken("door", full.url))
    }

    /** Its own switches do come, as they would with a list. */
    @Test
    fun theGarageSwitchesComeAlsoWithoutActions() = runTest {
        val door = listOf(full)
        for ((where, lists) in mapOf("backup" to (emptyList<GarageAction>() to door), "phone" to (door to emptyList()), "both" to (emptyList<GarageAction>() to emptyList()))) {
            val (theirs, mine) = lists
            for (on in listOf(true, false)) {
                val from = GarageSettings(enabled = on, actions = theirs, inRootMenu = on)
                Phone(this, "from $where $on", AppSettings(garage = from)).backup.write(file(), includeSensitive = true)
                val good = entries(file())
                val sensitive = Json.parseToJsonElement(good.getValue("sensitive.json").decodeToString()).jsonObject
                val garage = sensitive.getValue("garage").jsonObject
                suspend fun restored(without: String?): GarageSettings {
                    write(file("less.zip"), good + ("sensitive.json" to JsonObject(sensitive + ("garage" to JsonObject(garage - setOfNotNull(without)))).toString().toByteArray()))
                    val phone = Phone(this, "to $where $on $without", AppSettings(garage = GarageSettings(enabled = !on, actions = mine, inRootMenu = !on)))
                    phone.backup.apply(phone.backup.read(file("less.zip")))
                    return phone.settings.getSettings().garage
                }
                val name = "empty in $where, $on"
                val actions = theirs.ifEmpty { mine }
                assertEquals(name, GarageSettings(on, actions, on), restored(without = null))
                assertEquals("$name, no list", GarageSettings(on, mine, on), restored(without = "actions"))
                assertEquals("$name, no page switch", GarageSettings(on, actions, !on), restored(without = "inRootMenu"))
                assertEquals("$name, no switch", GarageSettings(!on, actions, on), restored(without = "enabled"))
            }
        }
    }

    @Test
    fun actionsThatCannotBeUsedNeverEmptyTheGarageHere() = runTest {
        val mine = full.copy(id = "mine")
        for ((name, action) in mapOf("no address" to JsonObject(json(other) - "url"), "no id" to JsonObject(json(other) - "id"))) {
            val (phone, pending) = restoreAction(name, action, listOf(mine), garage = GarageSettings(inRootMenu = true))
            assertEquals(name, GarageSettings(enabled = true, actions = listOf(mine), inRootMenu = false), phone.settings.getSettings().garage)
            assertEquals(name, 1, pending.omitted)
        }
    }

    @Test
    fun theRidersOwnPhrasesGoInOnlyWithTheSensitiveData() = runTest {
        val old = Phone(this, "old", configured)
        val mine = AppSettings(quickReplies = listOf("mine"), quickMessages = listOf("my own"))
        for (sensitive in listOf(false, true)) {
            old.backup.write(file(), sensitive)
            val said = entries(file()).values.any { "secret-reply" in it.decodeToString().lowercase() || "secret-message" in it.decodeToString().lowercase() }
            assertEquals(sensitive, said)
            val phone = Phone(this, "new$sensitive", mine)
            phone.backup.apply(phone.backup.read(file()))
            val now = phone.settings.getSettings()
            val from = if (sensitive) configured else mine
            assertEquals(from.quickReplies to from.quickMessages, now.quickReplies to now.quickMessages)
            assertEquals(from.coldStartMediaId, now.coldStartMediaId)
        }
        // A file that holds them outside the sensitive part gets nothing in: the screen says they stay.
        old.backup.write(file(), includeSensitive = false)
        val made = entries(file()).let { good ->
            good + ("settings.json" to good.getValue("settings.json").decodeToString().replaceFirst("{", "{\"quickReplies\":[\"theirs\"],").toByteArray())
        }
        write(file("made.zip"), made)
        val phone = Phone(this, "made", mine)
        phone.backup.apply(phone.backup.read(file("made.zip")))
        assertEquals(listOf("mine"), phone.settings.getSettings().quickReplies)
    }

    /** Maintenance is not in the backup, so its distances are not either: not even which motorcycle made each segment. */
    @Test
    fun aRestoredRideAddsNoDistanceToAnyMotorcycle() = runTest {
        val old = Phone(this, "old").apply { record("s1") }
        old.backup.write(file(), includeSensitive = true)
        val new = Phone(this, "new")
        new.backup.apply(new.backup.read(file()))
        val ride = new.store.rides.value.single()
        assertEquals("the ride still says which one it was", "F8:55", ride.vehicleAddress)
        assertEquals(listOf(null), ride.mileage.map { it.vehicleAddress })
        assertEquals(0, new.store.pendingMileage.value.size)
        assertEquals(0.0, OdometerLedger().reconcile("F8:55", new.store.rides.value).totalMeters, 0.0)
    }

    @Test
    fun withoutTheSensitivePartThisPhoneKeepsItsOwn() = runTest {
        Phone(this, "old", configured).backup.write(file(), includeSensitive = false)
        val mine = AppSettings(
            safety = CrashAlertSettings(emergencyContactName = "Ana", emergencyContactPhone = "112"),
            garage = GarageSettings(actions = listOf(action.copy(id = "mine"))),
        )
        val new = Phone(this, "new", mine)
        new.backup.apply(new.backup.read(file()))

        val now = new.settings.getSettings()
        assertEquals("112", now.safety.emergencyContactPhone)
        assertTrue(now.safety.enabled)
        assertEquals(mine.garage, now.garage)
        assertFalse("each phone has its assistant", now.setupSeen)
        assertNull(now.setupPage)
    }

    @Test
    fun crashDetectionStaysOffWithNobodyToCall() = runTest {
        Phone(this, "old", configured).backup.write(file(), includeSensitive = false)
        val new = Phone(this, "new")
        new.backup.apply(new.backup.read(file()))
        assertFalse(new.settings.getSettings().safety.enabled)
    }

    @Test
    fun theSensitivePartComesBackWhenItWasIncluded() = runTest {
        val old = Phone(this, "old", configured)
        old.secrets.setToken(action.id, action.url, "secret-token")
        old.backup.write(file(), includeSensitive = true)

        val replaced = action.copy(id = "gone", url = "https://gone.example/")
        val new = Phone(this, "new", AppSettings(garage = GarageSettings(actions = listOf(replaced))))
        new.secrets.setToken(replaced.id, replaced.url, "old")
        val pending = new.backup.read(file())
        assertFalse("secret" in pending.sensitive.toString())
        new.backup.apply(pending)

        assertEquals(configured.safety, new.settings.getSettings().safety)
        assertEquals(configured.garage, new.settings.getSettings().garage)
        assertEquals("secret-token", new.secrets.getToken(action.id, action.url))
        assertNull(new.secrets.getToken(replaced.id, replaced.url))
    }

    @Test
    fun aRestoreThatFailsPutsEverythingBack() = runTest {
        val old = Phone(this, "old", configured)
        old.secrets.setToken(action.id, action.url, "secret-token")
        old.record("s1")
        old.backup.write(file(), includeSensitive = true)

        val new = Phone(this, "new")
        new.secrets.setToken(action.id, action.url, "mine")
        val pending = new.backup.read(file())
        new.root.listFiles()!!.single().deleteRecursively()
        try {
            new.backup.apply(pending)
            fail("restored without its rides")
        } catch (_: IOException) {
        }
        new.store.flush()

        assertEquals(AppSettings(), new.settings.getSettings())
        assertEquals("mine", new.secrets.getToken(action.id, action.url))
        assertEquals(0, new.root.listFiles()!!.size)
    }

    @Test
    fun aNameThatEscapesItsFolderIsRefused() = runTest {
        val old = Phone(this, "old").apply { record("s1") }
        old.backup.write(file(), includeSensitive = false)
        val good = entries(file())
        val new = Phone(this, "new")

        for (name in listOf("../evil", "rides/../../evil/ride.json", "/evil", "rides\\..\\evil", "rides/a/../track.bin", "rides/a/b/c/track.bin", "journal.log")) {
            write(file("bad.zip"), good + (name to ByteArray(3)))
            assertTrue(name, new.problem(file("bad.zip")) in setOf(BackupProblem.DAMAGED, BackupProblem.NOT_A_BACKUP))
        }
        assertFalse(folder.root.resolve("evil").exists())
    }

    @Test
    fun whatUnpacksPastTheLimitsIsRefused() = runTest {
        val new = Phone(this, "new")
        val old = Phone(this, "old").apply { record("s1") }
        old.backup.write(file(), includeSensitive = false)
        val good = entries(file())

        write(file("bomb.zip"), good + ("settings.json" to ByteArray(3 * 1024 * 1024) { ' '.code.toByte() }))
        assertEquals(BackupProblem.TOO_LARGE, new.problem(file("bomb.zip")))

        val track = good.keys.single { it.endsWith("track.bin") }
        write(file("track.zip"), good + (track to good.getValue(track) + ByteArray(20 * 1024 * 1024)))
        assertEquals(BackupProblem.TOO_LARGE, new.problem(file("track.zip")))

        fun refused(limits: BackupLimits) = try {
            BackupReader(file(), T0 + 86_400_000L, limits).use { it.rides().toList() }
            null
        } catch (e: BackupException) {
            e.problem
        }
        assertNull(refused(BackupLimits()))
        assertEquals(BackupProblem.TOO_LARGE, refused(BackupLimits(archiveBytes = 100)))
        assertEquals(BackupProblem.TOO_LARGE, refused(BackupLimits(unpackedBytes = 1_000)))
        assertEquals(BackupProblem.TOO_LARGE, refused(BackupLimits(entries = 3)))
    }

    @Test
    fun aDamagedFileIsRefusedWhole() = runTest {
        val old = Phone(this, "old").apply { record("s1"); record("s2", 5_000) }
        old.backup.write(file(), includeSensitive = false)
        val good = entries(file())
        val new = Phone(this, "new")
        val ride = good.keys.last { it.endsWith("/ride.json") }
        val track = good.keys.last { it.endsWith("/track.bin") }
        fun with(vararg changes: Pair<String, ByteArray>) = file("bad.zip").also { write(it, good + changes) }
        fun without(name: String) = file("bad.zip").also { write(it, good - name) }

        assertEquals(BackupProblem.DAMAGED, new.problem(without(track)))
        assertEquals(BackupProblem.DAMAGED, new.problem(without(ride)))
        assertEquals(BackupProblem.DAMAGED, new.problem(without("settings.json")))
        assertEquals(BackupProblem.NOT_A_BACKUP, new.problem(without("manifest.json")))
        assertEquals(BackupProblem.DAMAGED, new.problem(with("settings.json" to "{".toByteArray())))
        assertEquals(BackupProblem.DAMAGED, new.problem(with(ride to "{\"id\":\"../x\"}".toByteArray())))
        assertEquals(BackupProblem.DAMAGED, new.problem(with(track to good.getValue(track).copyOf(100))))
        assertEquals(BackupProblem.NEWER_VERSION, new.problem(with("manifest.json" to """{"format":"opensab-backup","version":3}""".toByteArray())))
        assertEquals(BackupProblem.NOT_A_BACKUP, new.problem(file("text").apply { writeText("hello") }))
        assertEquals(BackupProblem.NOT_A_BACKUP, new.problem(file("cut").apply { writeBytes(file().readBytes().copyOf(500)) }))
    }

    @Test
    fun aBackupKeepsWhatTheRiderPausedMarkedAndEnded() = runTest {
        val old = Phone(this, "old")
        val fixes = (0 until 20).map { fixAt(it.toLong(), east(LatLon(42.5, -8.8), it * 10.0), speed = 10.0) }
        val events = listOf(
            RideEvent.Marker(fixes[4].timeMillis, 42.5, -8.8, MarkerKind.RIDER_BOOKMARK),
            RideEvent.Marker(fixes[9].timeMillis, 42.5, -8.8, MarkerKind.RIDER_PAUSED, fixIndex = 10),
            RideEvent.Marker(fixes[9].timeMillis + 500, 42.5, -8.8, MarkerKind.RIDER_RESUMED),
        )
        old.store.submit(RideCommand.Open("s1", 7, "F8:55", "CB650R", T0, mergeWindowMillis = 0))
        old.store.submit(RideCommand.Append("s1", fixes, events))
        old.store.submit(RideCommand.Close("s1", CloseKind.RIDER_ENDED, null, fixes.last().timeMillis))
        old.backup.write(file(), includeSensitive = false)
        assertTrue("\"version\":2" in entries(file()).getValue("manifest.json").decodeToString())

        val new = Phone(this, "new")
        new.backup.apply(new.backup.read(file()))

        val segment = new.store.load(new.store.rides.value.single().id)!!.segments.single()
        assertEquals(events, segment.events)
        assertEquals(CloseKind.RIDER_ENDED, segment.document!!.closeKind)
    }

    /** The backup carries no summary: the restore measures the track. */
    @Test
    fun aVersionTwoBackupWithAPauseRebuildsItsSummary() = runTest {
        val old = Phone(this, "old")
        val pieces = pausedRide().map { it.fixes }
        old.store.submit(RideCommand.Open("s1", 7, null, null, T0, mergeWindowMillis = 0))
        old.store.submit(RideCommand.Append("s1", pieces.flatten(), listOf(RideEvent.Marker(T0, null, null, MarkerKind.RIDER_PAUSED, fixIndex = pieces.first().size))))
        old.store.submit(RideCommand.Close("s1", CloseKind.SESSION_CLOSED, null, pieces.last().last().timeMillis))
        old.backup.write(file(), includeSensitive = false)
        assertFalse("summary" in entries(file()).entries.single { it.key.endsWith("/ride.json") }.value.decodeToString())

        val new = Phone(this, "new")
        new.backup.apply(new.backup.read(file()))

        val summary = new.store.rides.value.single().summary!!
        assertEquals(2_000.0, summary.distanceMeters, 5.0)
        assertEquals(1, summary.previewBreaks.size)
    }

    /** Every text by hand, as the version before wrote it. */
    private fun versionOneBackup(target: File) {
        val fixes = listOf(0L, 5_000L).map { from -> (0 until 20).map { fixAt(from + it, east(LatLon(42.5, -8.8), it * 10.0), speed = 10.0) } }
        val content = mutableMapOf(
            "manifest.json" to """{"format":"opensab-backup","version":1,"createdMillis":$T0,"rides":2,"fixes":40,"events":2}""".toByteArray(),
            "settings.json" to """{"themeMode":"DARK","rootMenuOrder":["MUSIC","CALL"],"rootMenuHidden":["VOLUME"]}""".toByteArray(),
        )
        fixes.forEachIndexed { i, track ->
            val last = track.last()
            content["rides/r$i/ride.json"] = """{"id":"r$i","title":"Costa $i","segmentIds":["s$i"]}""".toByteArray()
            content["rides/r$i/s$i/segment.json"] =
                """{"id":"s$i","startMillis":${track.first().timeMillis},"endMillis":${last.timeMillis},"closeKind":"SESSION_CLOSED","closeReason":"DISCONNECT","fixCount":20}""".toByteArray()
            content["rides/r$i/s$i/track.bin"] = track.fold(TrackCodec.header(track.first().timeMillis)) { bytes, fix -> bytes + TrackCodec.encode(fix) }
            content["rides/r$i/s$i/events.ndjson"] =
                """{"type":"marker","timeMillis":${track[3].timeMillis},"latitude":42.5,"longitude":-8.8,"kind":"CALL_INCOMING"}""".plus("\n").toByteArray()
        }
        write(target, content)
    }

    @Test
    fun aWholeVersionOneBackupRestoresOverAHiddenRide() = runTest {
        versionOneBackup(file("v1.zip"))
        val phone = Phone(this, "new", AppSettings(rootMenuOrder = listOf("RIDE", "MUSIC"), rootMenuHidden = setOf("RIDE")))

        phone.backup.apply(phone.backup.read(file("v1.zip")))

        val settings = phone.settings.getSettings()
        assertEquals(listOf("MUSIC", "CALL"), settings.rootMenuOrder)
        assertEquals(setOf("VOLUME"), settings.rootMenuHidden)
        assertEquals(setOf("Costa 0", "Costa 1"), phone.store.rides.value.map { it.title }.toSet())
        for (ride in phone.store.rides.value) {
            assertEquals(190.0, ride.summary!!.distanceMeters, 0.5)
            val segment = phone.store.load(ride.id)!!.segments.single()
            assertEquals(20, segment.fixes.size)
            assertEquals(MarkerKind.CALL_INCOMING, (segment.events.single() as RideEvent.Marker).kind)
        }
    }

    /** The older version had no ride entry to hide, so the menu it brings back shows it like a new one. */
    @Test
    fun aVersionOneBackupBringsTheHiddenRideBack() = runTest {
        versionOneBackup(file("v1.zip"))
        val phone = Phone(this, "new", AppSettings(rootMenuOrder = listOf("RIDE", "MUSIC"), rootMenuHidden = setOf("RIDE")))

        phone.backup.apply(phone.backup.read(file("v1.zip")))

        assertEquals(RootMenuRow(RootMenuEntry.RIDE, visible = true), phone.settings.getSettings().rootMenuRows().last())
    }

    /** The content still parses: only the checksum tells that it is not what was written. */
    @Test
    fun aWrongChecksumInAnyEntryIsRefusedBeforeConfirming() = runTest {
        val old = Phone(this, "old", configured).apply { record("s1") }
        old.backup.write(file(), includeSensitive = true)
        val good = entries(file())
        val new = Phone(this, "new")
        for (method in listOf(ZipEntry.STORED, ZipEntry.DEFLATED)) {
            for (name in good.keys) {
                writeWithWrongChecksum(file("bad.zip"), good, name, method)
                assertEquals("$name, method $method", BackupProblem.DAMAGED, new.problem(file("bad.zip")))
            }
        }
    }

    /** Every entry whole and [broken] with another checksum, in both places where a zip keeps it. */
    private fun writeWithWrongChecksum(file: File, entries: Map<String, ByteArray>, broken: String, method: Int) {
        ZipOutputStream(file.outputStream()).use { zip ->
            for ((name, content) in entries) {
                val entry = ZipEntry(name)
                entry.method = method
                if (method == ZipEntry.STORED) {
                    entry.size = content.size.toLong()
                    entry.crc = CRC32().apply { update(content) }.value
                }
                zip.putNextEntry(entry)
                zip.write(content)
                zip.closeEntry()
            }
        }
        val right = CRC32().apply { update(entries.getValue(broken)) }.value.toInt()
        val bytes = file.readBytes()
        var changed = 0
        for (at in 0..bytes.size - 4) {
            if ((0..3).all { bytes[at + it] == (right ushr (8 * it)).toByte() }) {
                bytes[at] = (bytes[at] + 1).toByte()
                changed++
            }
        }
        assertEquals(2, changed)
        file.writeBytes(bytes)
    }

    @Test
    fun aRetentionThatWouldDeleteRidesIsAnnounced() = runTest {
        val old = Phone(this, "old", AppSettings(rides = RideSettings(retention = RideRetention.ONE_YEAR)))
        old.record("old", startSeconds = -400L * 86_400)
        old.record("recent")
        old.backup.write(file(), includeSensitive = false)
        assertEquals(1, Phone(this, "new").backup.read(file()).expiring)
    }

    @Test
    fun gpxFilesBecomeRidesOnceAndTheBadOnesAreCounted() = runTest {
        val phone = Phone(this, "phone")
        fun gpx(day: Int) = (
            "<gpx><trk><name>d$day</name><trkseg>" +
                (0..5).joinToString("") { "<trkpt lat=\"42.$it\" lon=\"-8.8\"><time>2026-06-0${day}T10:0$it:00Z</time></trkpt>" } +
                "</trkseg></trk></gpx>"
            ).byteInputStream()

        val pending = phone.backup.readGpx(listOf({ gpx(1) }, { "nope".byteInputStream() }, { gpx(2) }))
        assertEquals(listOf(GpxProblem.NOT_GPX), pending.refused)
        phone.backup.apply(pending)
        assertEquals(listOf("d2", "d1"), phone.store.rides.value.map { it.title })

        val again = phone.backup.readGpx(listOf({ gpx(1) }))
        assertEquals(1, again.staged.alreadyPresent)
        phone.backup.apply(again)
        assertEquals(2, phone.store.rides.value.size)

        try {
            phone.backup.readGpx(listOf({ "nope".byteInputStream() }))
            fail("nothing to import")
        } catch (e: GpxException) {
            assertEquals(GpxProblem.NOT_GPX, e.problem)
        }
    }

    @Test
    fun missingOrCorruptEventsAreRefusedBeforeConfirming() = runTest {
        val old = Phone(this, "old").apply { record("s1") }
        old.backup.write(file(), includeSensitive = false)
        val good = entries(file())
        val new = Phone(this, "new")
        val events = good.keys.single { it.endsWith("events.ndjson") }
        val bytes = good.getValue(events)

        for ((what, content) in mapOf("cut" to bytes.copyOf(bytes.size / 2), "corrupt" to "{}\n".toByteArray(), "empty" to ByteArray(0))) {
            write(file("bad.zip"), good + (events to content))
            assertEquals(what, BackupProblem.DAMAGED, new.problem(file("bad.zip")))
        }
        write(file("bad.zip"), good - events)
        assertEquals("gone", BackupProblem.DAMAGED, new.problem(file("bad.zip")))
    }

    @Test
    fun whatCouldNotBeReadBackFailsWhenItIsWritten() = runTest {
        val huge = "x".repeat(1024 * 1024)
        val body = Phone(this, "body", configured.copy(garage = GarageSettings(actions = listOf(action.copy(body = huge)))))
        val replies = Phone(this, "replies", AppSettings(quickReplies = listOf(huge)))
        for ((phone, sensitive) in listOf(body to true, replies to true)) {
            try {
                phone.backup.write(file(), sensitive)
                fail("written, though it could never be restored")
            } catch (e: BackupException) {
                assertEquals(BackupProblem.TOO_LARGE, e.problem)
            }
        }
        body.backup.write(file(), includeSensitive = false)
        Phone(this, "new").backup.read(file())
    }

    /** Kills the process at every step of a restore, and again at every step of the recovery that follows. */
    @Test
    fun aRestoreCutAnywhereEndsWholeOrUndone() = runTest {
        for (withRides in listOf(true, false)) {
            val old = Phone(this, "old$withRides", configured)
            old.secrets.setToken(action.id, action.url, "new")
            if (withRides) old.record("s1")
            old.backup.write(file(), includeSensitive = true)

            val outcomes = mutableSetOf<String>()
            var first = 0
            var finished = false
            while (!finished) {
                var second = 0
                var recovered = false
                while (!recovered) {
                    val name = "p$withRides-$first-$second"
                    val gone = action.copy(id = "gone")
                    val before = AppSettings(garage = GarageSettings(actions = listOf(gone)))
                    val secrets = InMemoryGarageSecretStore()
                    secrets.setToken(action.id, action.url, "mine")
                    secrets.setToken(gone.id, gone.url, "gone")
                    var left = Int.MAX_VALUE
                    val step = { if (left-- == 0) throw Killed() }

                    val phone = Phone(this, name, before, secrets, step = step)
                    val pending = phone.backup.read(file())
                    left = first
                    finished = lives { phone.backup.apply(pending) }

                    left = second
                    recovered = lives { Phone(this, name, secrets = secrets, settingsStore = phone.settingsStore, step = step).backup.recover() }

                    left = Int.MAX_VALUE
                    val last = Phone(this, name, secrets = secrets, settingsStore = phone.settingsStore)
                    val at = "rides=$withRides, killed at $first then $second"
                    assertTrue(at, last.backup.recover())
                    last.store.flush()

                    val state = listOf(
                        last.settings.getSettings().themeMode,
                        secrets.getToken(action.id, action.url),
                        secrets.getToken(gone.id, gone.url),
                        last.store.rides.value.size,
                    )
                    val rides = if (withRides) 1 else 0
                    val undone = listOf(ThemeMode.SYSTEM, "mine", "gone", 0)
                    val whole = listOf(ThemeMode.DARK, "new", null, rides)
                    assertTrue("$at: $state", state == undone || state == whole)
                    if (state == undone) assertEquals(at, before, last.settings.getSettings())
                    if (finished) assertEquals(at, whole, state)
                    assertFalse(at, last.journal.exists())
                    assertEquals(at, state.last(), last.root.listFiles().orEmpty().count { it.isDirectory })
                    for (kind in listOf("undo", "applied")) assertNull(at, secrets.getToken("restore-$kind:${action.id}", action.url))
                    outcomes += if (state == whole) "whole" else "undone"
                    second++
                }
                first++
            }
            assertEquals(setOf("whole", "undone"), outcomes)
        }
    }

    private suspend fun lives(block: suspend () -> Unit): Boolean = try {
        block()
        true
    } catch (_: Killed) {
        false
    }

    @Test
    fun aGarageActionCannotTakeTheNameOfAnInternalToken() = runTest {
        for (id in listOf("restore-undo:door", "", "a/b")) {
            Phone(this, "old", configured).backup.write(file(), includeSensitive = true)
            val good = entries(file())
            val changed = good.getValue("sensitive.json").decodeToString().replace("\"door\"", "\"$id\"")
            write(file("bad.zip"), good + ("sensitive.json" to changed.toByteArray()))
            assertEquals(id, BackupProblem.DAMAGED, Phone(this, "new").problem(file("bad.zip")))
        }
    }

    /** The same walk with failures the app does catch: one step fails, and the next start settles it. */
    @Test
    fun aRestoreThatFailsAnywhereEndsWholeOrUndone() = runTest {
        val old = Phone(this, "old", configured)
        old.secrets.setToken(action.id, action.url, "new")
        old.record("s1")
        old.backup.write(file(), includeSensitive = true)
        val gone = action.copy(id = "gone")

        for (lasting in listOf(false, true)) {
            for (failing in 0..14) {
                val secrets = InMemoryGarageSecretStore()
                secrets.setToken(action.id, action.url, "mine")
                secrets.setToken(gone.id, gone.url, "gone")
                var left = Int.MAX_VALUE
                val name = "f$lasting-$failing"
                val step = { if (left-- == 0 || lasting && left < 0) throw IOException("step") }
                val phone = Phone(this, name, AppSettings(garage = GarageSettings(actions = listOf(gone))), secrets, step = step)
                val pending = phone.backup.read(file())
                left = failing
                val result = runCatching { phone.backup.apply(pending) }
                val said = result.isSuccess
                if (!said) assertEquals("$name: says whether it is undone", phone.journal.exists(), result.exceptionOrNull() is RestoreNotUndoneException)

                val next = Phone(this, name, secrets = secrets, settingsStore = phone.settingsStore)
                assertTrue(name, next.backup.recover())
                next.store.flush()
                val state = listOf(next.settings.getSettings().themeMode, secrets.getToken(action.id, action.url), secrets.getToken(gone.id, gone.url), next.store.rides.value.size)
                assertTrue("$name: $state", state == listOf(ThemeMode.SYSTEM, "mine", "gone", 0) || state == listOf(ThemeMode.DARK, "new", null, 1))
                if (said) assertEquals(name, ThemeMode.DARK, state[0])
                assertFalse(name, next.journal.exists())
            }
        }
    }

    @Test
    fun aJournalThatCannotBeReadDoesNotBlockBackupsForGood() = runTest {
        val phone = Phone(this, "phone", configured)
        phone.journal.writeText("{")
        assertTrue(phone.backup.recover())
        phone.backup.write(file(), includeSensitive = false)
        assertFalse(phone.journal.exists())
    }
}
