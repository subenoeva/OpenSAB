package com.opensab.app.di

import android.content.Context
import com.opensab.app.ui.backup.BackupFiles
import com.opensab.app.ui.backup.ContentBackupFiles
import com.opensab.app.ui.settings.SosContactEditor
import com.opensab.domain.backup.LocalBackup
import com.opensab.domain.garage.GarageSecretStore
import com.opensab.domain.ride.store.RideImporter
import com.opensab.domain.ride.store.RideLibrary
import com.opensab.domain.settings.SettingsRepository
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import javax.inject.Singleton

/** Exists only while a restore is under way, so the settings may still be undone. */
internal fun restoreJournal(context: Context): File = File(context.filesDir, "restore.json")

@Module
@InstallIn(SingletonComponent::class)
object BackupModule {

    @Provides
    fun provideBackupFiles(@ApplicationContext context: Context): BackupFiles =
        ContentBackupFiles(context.contentResolver, File(context.cacheDir, "backup"))

    /** One for the process: it holds the turn between a restore and the recovery of an earlier one. */
    @Provides
    @Singleton
    fun provideLocalBackup(
        @ApplicationContext context: Context,
        settings: SettingsRepository,
        secrets: GarageSecretStore,
        library: RideLibrary,
        importer: RideImporter,
        sosContactEditor: SosContactEditor,
    ): LocalBackup = LocalBackup(
        settings = settings,
        secrets = secrets,
        library = library,
        importer = importer,
        journal = restoreJournal(context),
        clock = System::currentTimeMillis,
        onContactRestored = sosContactEditor::discard,
    )
}
