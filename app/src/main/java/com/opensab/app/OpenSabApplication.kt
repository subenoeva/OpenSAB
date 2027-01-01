package com.opensab.app

import com.opensab.app.source.ai.MemoryPressureObserver
import com.opensab.app.source.maintenance.MaintenanceReminder
import com.opensab.app.source.ride.RideSavedNotifier
import com.opensab.app.source.safety.CrashAlertNotifier
import com.opensab.app.source.text.AppLanguage
import com.opensab.app.source.text.PhoneCountry
import com.opensab.app.source.update.AppUpdateNotifier
import com.opensab.cluster.safety.CrashAlertVoice
import com.opensab.cluster.text.ReadyClusterText
import com.opensab.domain.ai.AutoRideSummaryCoordinator
import com.opensab.domain.backup.LocalBackup
import android.app.Activity
import android.app.Application
import android.content.res.Configuration
import android.os.Bundle
import com.opensab.app.di.VerboseLogging
import com.opensab.app.logging.FacadeAwareDebugTree
import com.opensab.app.logging.FileLoggingTree
import com.opensab.app.logging.JournalLimit
import com.opensab.app.logging.JournalRecordingSwitch
import com.opensab.app.logging.TimberLogSink
import com.opensab.app.logging.VerboseLoggingOverride
import com.opensab.app.logging.isDebuggableBuild
import com.opensab.app.service.AppVisibility
import com.opensab.app.service.ConnectedVehicleProbe
import com.opensab.app.service.SessionBootstrapActivity
import com.opensab.app.ui.backup.BackupFiles
import com.opensab.logging.Log
import com.opensab.logging.journal.JournalReader
import com.opensab.logging.journal.NoSessionJournal
import com.opensab.logging.journal.SessionJournal
import dagger.Lazy
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject

/**
 * Owns logging and the only instance of the session journal. In every build it installs the only
 * [Log] sink, creates the on-device session journal (enabled by default and controllable from
 * Settings), and plants [FileLoggingTree]; Hilt re-exposes [journalReader] rather than building a
 * journal of its own. Only debuggable builds plant [FacadeAwareDebugTree] for logcat output.
 *
 * The order in [onCreate] matters: [JournalLimit], [JournalRecordingSwitch] and [verboseLogging]
 * start reading the settings the moment they are resolved, and that read can log, so the sink is
 * installed first; the journal has to exist before the tree that writes to it is planted.
 *
 * It also feeds [AppVisibility] from the activity lifecycle, in every build.
 */
@HiltAndroidApp
class OpenSabApplication : Application() {

    /** Lazy so settings reads wait until the log sink is installed. */
    @Inject
    lateinit var journalLimit: Lazy<JournalLimit>

    /** Lazy for the same reason: resolving it starts the settings read. */
    @Inject
    lateinit var journalRecordingSwitch: Lazy<JournalRecordingSwitch>

    var journalReader: JournalReader = NoSessionJournal
        private set

    @Inject
    lateinit var verboseLoggingOverride: VerboseLoggingOverride

    /** Lazy for the same reason: resolving it starts the settings read, which can log. */
    @Inject
    @VerboseLogging
    lateinit var verboseLogging: Lazy<StateFlow<Boolean>>

    @Inject
    lateinit var appVisibility: AppVisibility

    /** Lazy: resolving it opens the ride store, whose recovery logs, so it waits for the log. */
    @Inject
    lateinit var rideSavedNotifier: Lazy<RideSavedNotifier>

    /** Lazy for the same reason: resolving it reads the settings and the update store. */
    @Inject
    lateinit var appUpdateNotifier: Lazy<AppUpdateNotifier>

    /** Lazy for the same reason: resolving it opens the ride store. */
    @Inject
    lateinit var maintenanceReminder: Lazy<MaintenanceReminder>

    /** Lazy for the same reason: resolving it starts the settings read. */
    @Inject
    lateinit var crashAlertNotifier: Lazy<CrashAlertNotifier>

    @Inject
    lateinit var appLanguage: Lazy<AppLanguage>

    @Inject
    lateinit var phoneCountry: Lazy<PhoneCountry>

    /** Lazy: resolving it reads the words, and one that is missing logs. */
    @Inject
    lateinit var readyClusterText: Lazy<ReadyClusterText>

    @Inject
    lateinit var crashAlertVoice: Lazy<CrashAlertVoice>

    @Inject
    lateinit var memoryPressureObserver: Lazy<MemoryPressureObserver>

    @Inject
    lateinit var autoRideSummaryCoordinator: Lazy<AutoRideSummaryCoordinator>

    /** Lazy like the ride store it opens. */
    @Inject
    lateinit var localBackup: Lazy<LocalBackup>

    @Inject
    lateinit var backupFiles: Lazy<BackupFiles>

    /** Lazy: resolving it builds the session, which is not needed to begin. */
    @Inject
    lateinit var connectedVehicleProbe: Lazy<ConnectedVehicleProbe>

    @Inject
    lateinit var applicationScope: CoroutineScope

    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                appVisibility.onResumed()
                phoneCountry.get().refresh()
                // The bootstrap activity already has a START to give.
                if (activity !is SessionBootstrapActivity) applicationScope.launch { connectedVehicleProbe.get().run() }
            }

            override fun onActivityPaused(activity: Activity) = appVisibility.onPaused()
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
        if (isDebuggableBuild()) {
            Timber.plant(FacadeAwareDebugTree())
        }
        Log.install(TimberLogSink { verboseLogging.get().value || verboseLoggingOverride.isForced })
        verboseLogging.get()
        val limit = journalLimit.get()
        val logDir = getExternalFilesDir(null)?.resolve("logs") ?: filesDir.resolve("logs")
        val journal = SessionJournal.create(logDir, cacheDir.resolve("exports"), startPending = true) {
            limit.journalBytes
        }
        journalReader = journal
        Timber.plant(FileLoggingTree(journal))
        journalRecordingSwitch.get().start(journal::setEnabled)
        Timber.i("OpenSAB starting up, session journal ready at %s", logDir.absolutePath)
        crashAlertNotifier.get().start()
        readyClusterText.get()
        crashAlertVoice.get().start()
        // At once, before any screen can use it: a backup cut by the death of the process stays there, not encrypted.
        backupFiles.get().clearTemp()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch { localBackup.get().recover() }
        rideSavedNotifier.get().start()
        appUpdateNotifier.get().start()
        maintenanceReminder.get().start()
        autoRideSummaryCoordinator.get().start()
        registerComponentCallbacks(memoryPressureObserver.get())
    }

    /** Where a change of language arrives, of the phone or of the app alone, with or without a screen open. */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        appLanguage.get().refresh()
        phoneCountry.get().refresh()
        readyClusterText.get().refresh()
    }
}
