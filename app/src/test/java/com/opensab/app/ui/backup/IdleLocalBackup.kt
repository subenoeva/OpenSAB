package com.opensab.app.ui.backup

import com.opensab.app.ui.rides.FakeRideLibrary
import com.opensab.domain.backup.LocalBackup
import com.opensab.domain.garage.InMemoryGarageSecretStore
import com.opensab.domain.ride.store.RideImporter
import com.opensab.domain.ride.store.RideToImport
import com.opensab.domain.ride.store.StagedImport
import com.opensab.domain.settings.FakeSettingsRepository
import kotlinx.coroutines.Dispatchers
import java.io.File

/** For the session tests: no restore was ever cut, and settling says so on the caller's own thread. */
fun idleLocalBackup(): LocalBackup = LocalBackup(
    settings = FakeSettingsRepository(),
    secrets = InMemoryGarageSecretStore(),
    library = FakeRideLibrary(),
    importer = object : RideImporter {
        override suspend fun stage(rides: Sequence<RideToImport>): StagedImport = error("not used")
        override suspend fun commit(staged: StagedImport) = error("not used")
        override fun discard(staged: StagedImport) = Unit
        override suspend fun isCommitted(folder: String) = false
        override fun forgetReceipts() = Unit
    },
    journal = File("no-such-folder/restore.json"),
    clock = { 0L },
    io = Dispatchers.Unconfined,
)
