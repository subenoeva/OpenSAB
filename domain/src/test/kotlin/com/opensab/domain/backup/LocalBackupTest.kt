package com.opensab.domain.backup

import com.opensab.domain.garage.GarageAction
import com.opensab.domain.garage.GarageSecretStore
import com.opensab.domain.garage.GarageSettings
import com.opensab.domain.garage.InMemoryGarageSecretStore
import com.opensab.domain.geo.LatLon
import com.opensab.domain.ride.MarkerKind
import com.opensab.domain.ride.RideEvent
import com.opensab.domain.ride.T0
import com.opensab.domain.ride.east
import com.opensab.domain.ride.fixAt
import com.opensab.domain.ride.importer.GpxException
import com.opensab.domain.ride.importer.GpxProblem
import com.opensab.domain.ride.store.CloseKind
import com.opensab.domain.ride.store.FileRideStore
import com.opensab.domain.ride.store.LoadedRide
import com.opensab.domain.ride.store.RideCommand
import com.opensab.domain.ride.store.RideImporter
import com.opensab.domain.ride.store.RideRetention
import com.opensab.domain.ride.store.StagedImport
import com.opensab.domain.safety.CrashAlertSettings
import com.opensab.domain.safety.CrashSensitivity
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.FakeSettingsRepository
import com.opensab.domain.settings.RideSettings
import com.opensab.domain.settings.SettingsRepository
import com.opensab.domain.settings.ThemeMode
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class LocalBackupTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val action = GarageAction("door", "Garage door", "https://hook.example/secret-path", body = "secret-body")
    private val configured = AppSettings(
        themeMode = ThemeMode.DARK,
        permissionsIntroSeen = true,
        safety = CrashAlertSettings(enabled = true, emergencyContactName = "Secret-Name", emergencyContactPhone = "+34 600 secret"),
        garage = GarageSettings(enabled = true, actions = listOf(action)),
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
        val store = FileRideStore(root, scope.backgroundScope) { "$name-${next++}" }
        val backup = LocalBackup(this.settings, SteppedSecrets(secrets, step), store, SteppedImporter(store, step), journal, { T0 + 86_400_000L }, StandardTestDispatcher(scope.testScheduler))

        fun record(segment: String, startSeconds: Long = 0) {
            store.submit(RideCommand.Open(segment, 7, "F8:55", "CB650R", T0 + startSeconds * 1_000, mergeWindowMillis = 0))
            val fixes = (0 until 20).map { fixAt(startSeconds + it, east(LatLon(42.5, -8.8), it * 10.0), speed = 10.0, altitude = 5.0) }
            store.submit(RideCommand.Append(segment, fixes, listOf(RideEvent.Marker(fixes[3].timeMillis, 42.5, -8.8, MarkerKind.CALL_INCOMING))))
            store.submit(RideCommand.Close(segment, CloseKind.SESSION_CLOSED, "test", fixes.last().timeMillis))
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

        assertEquals(old.store.rides.value.map { it.copy(vehicleAddress = null, vehicleName = null) }, new.store.rides.value)
        fun content(ride: LoadedRide?) = ride!!.document.copy(vehicleAddress = null, vehicleName = null) to ride.segments.map { Triple(it.document!!.closeReason, it.fixes, it.events) }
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

    /** The restore failed and waits for the next start to be undone; meanwhile the rider turns it on. */
    @Test
    fun undoingARestoreNeverTurnsOffWhatTheRiderTurnedOnSince() = runTest {
        val backup = backupsOfOtherCrashSettings().getValue("on, sensitive=true")
        for (turnedOn in listOf(true, false)) {
            var fails = false
            val secrets = InMemoryGarageSecretStore()
            val phone = Phone(this, "since $turnedOn", secrets = secrets, step = { if (fails) throw IOException("step") })
            val pending = phone.backup.read(backup)
            val real = phone.settings
            val cut = LocalBackup(object : SettingsRepository by real {
                override suspend fun updateSettings(transform: (AppSettings) -> AppSettings) {
                    real.updateSettings(transform)
                    fails = true
                    throw IOException("step")
                }
            }, SteppedSecrets(secrets) { if (fails) throw IOException("step") }, phone.store, phone.store, phone.journal, { T0 + 86_400_000L }, StandardTestDispatcher(testScheduler))
            assertTrue(runCatching { cut.apply(pending) }.exceptionOrNull() is RestoreNotUndoneException)
            fails = false
            if (turnedOn) phone.settingsStore.updateSettings { it.copy(safety = protecting) }

            assertTrue(Phone(this, "since $turnedOn", secrets = secrets, settingsStore = phone.settingsStore).backup.recover())
            assertEquals(AppSettings(safety = if (turnedOn) protecting else CrashAlertSettings()), phone.settings.getSettings())
        }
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
        assertFalse(now.permissionsIntroSeen)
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
        assertEquals(BackupProblem.NEWER_VERSION, new.problem(with("manifest.json" to """{"format":"opensab-backup","version":2}""".toByteArray())))
        assertEquals(BackupProblem.NOT_A_BACKUP, new.problem(file("text").apply { writeText("hello") }))
        assertEquals(BackupProblem.NOT_A_BACKUP, new.problem(file("cut").apply { writeBytes(file().readBytes().copyOf(500)) }))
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
        for ((phone, sensitive) in listOf(body to true, replies to false)) {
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
                    assertEquals(at, state.last(), last.root.listFiles().orEmpty().size)
                    assertNull(at, secrets.getToken("restore-undo:${action.id}", action.url))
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
