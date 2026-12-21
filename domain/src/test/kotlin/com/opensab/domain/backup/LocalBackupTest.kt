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
import com.opensab.domain.ride.store.RideRetention
import com.opensab.domain.safety.CrashAlertSettings
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.FakeSettingsRepository
import com.opensab.domain.settings.RideSettings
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
        safety = CrashAlertSettings(enabled = true, emergencyContactName = "Secret-Name", emergencyContactPhone = "+34secret"),
        garage = GarageSettings(enabled = true, actions = listOf(action)),
    )

    private inner class Phone(
        scope: TestScope,
        name: String,
        settings: AppSettings = AppSettings(),
        val secrets: GarageSecretStore = InMemoryGarageSecretStore(),
    ) {
        val root: File = folder.root.resolve(name)
        val settings = FakeSettingsRepository(settings)
        private var next = 0
        val store = FileRideStore(root, scope.backgroundScope) { "$name-${next++}" }
        val backup = LocalBackup(this.settings, secrets, store, store, { T0 + 86_400_000L }, StandardTestDispatcher(scope.testScheduler))

        fun record(segment: String, startSeconds: Long = 0) {
            store.submit(RideCommand.Open(segment, 7, "F8:55", "CB650R", T0 + startSeconds * 1_000, mergeWindowMillis = 0))
            val fixes = (0 until 20).map { fixAt(startSeconds + it, east(LatLon(42.5, -8.8), it * 10.0), speed = 10.0, altitude = 5.0) }
            store.submit(RideCommand.Append(segment, fixes, listOf(RideEvent.Marker(fixes[3].timeMillis, 42.5, -8.8, MarkerKind.CALL_INCOMING))))
            store.submit(RideCommand.Close(segment, CloseKind.SESSION_CLOSED, "test", fixes.last().timeMillis))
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

        assertEquals(old.store.rides.value, new.store.rides.value)
        fun content(ride: LoadedRide?) = ride!!.document to ride.segments.map { Triple(it.document!!.closeReason, it.fixes, it.events) }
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
}
