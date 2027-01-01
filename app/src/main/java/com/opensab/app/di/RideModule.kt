package com.opensab.app.di

import android.content.Context
import com.opensab.app.service.ForegroundServiceGrant
import com.opensab.app.source.ride.AndroidDeviceState
import com.opensab.app.source.ride.AndroidPressureSource
import com.opensab.app.source.ride.AndroidRidePositionSource
import com.opensab.domain.call.CallManager
import com.opensab.domain.message.MessageSource
import com.opensab.domain.music.MusicManager
import com.opensab.domain.nav.NavigationManager
import com.opensab.domain.ride.DeviceConditions
import com.opensab.domain.ride.PressureSource
import com.opensab.domain.ride.RideCommandSink
import com.opensab.domain.ride.RideMarkers
import com.opensab.domain.ride.RidePositionSource
import com.opensab.domain.ride.RideController
import com.opensab.domain.ride.RideRecorder
import com.opensab.domain.ride.RideSignals
import com.opensab.domain.ride.store.FileRideStore
import com.opensab.domain.ride.store.RideImporter
import com.opensab.domain.ride.store.RideLibrary
import com.opensab.domain.ride.store.shortRidePolicy
import com.opensab.app.ui.rides.CachedRideExports
import com.opensab.app.ui.rides.RideDiskUsage
import com.opensab.app.ui.rides.RideExportFiles
import com.opensab.app.source.ride.RideSavedNotifier
import com.opensab.app.source.ride.ShortRideReview
import com.opensab.app.ui.rides.ShareRide
import java.time.Clock
import com.opensab.domain.ride.store.RideCommand
import com.opensab.app.ui.rides.map.AndroidStreetMapSupport
import com.opensab.app.ui.rides.map.StreetMapSupport
import com.opensab.app.ui.rides.map.StyleFileCache
import com.opensab.app.ui.rides.map.maplibre.MapLibreRideMapEngine
import com.opensab.domain.settings.RideSettings
import com.opensab.domain.settings.SettingsRepository
import com.opensab.domain.weather.WeatherSource
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import javax.inject.Qualifier
import javax.inject.Singleton

/** The ride log's settings, as the cluster page reads them. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class RideLog

@Module
@InstallIn(SingletonComponent::class)
object RideModule {

    /**
     * The one ride store. Its scope is its own, for the life of the process, with one thread of
     * work: a segment closes there after the session that recorded it is gone.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Provides
    @Singleton
    fun provideRideStore(@ApplicationContext context: Context, settingsRepository: SettingsRepository): FileRideStore = FileRideStore(
        root = File(context.filesDir, "rides"),
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1)),
        // Never `LocalBackup.recover()`: a restore holds its lock while it waits for this very store.
        shortRides = shortRidePolicy(settingsRepository) { restoreJournal(context).exists() },
        newId = { UUID.randomUUID().toString() },
    )

    @Provides
    @Singleton
    fun provideRideCommandSink(store: FileRideStore): RideCommandSink = store

    @Provides
    @Singleton
    fun provideRideLibrary(store: FileRideStore): RideLibrary = store

    @Provides
    @Singleton
    fun provideRideImporter(store: FileRideStore): RideImporter = store

    @Provides
    @Singleton
    fun provideCachedRideExports(@ApplicationContext context: Context): CachedRideExports =
        CachedRideExports(ShareRide.cacheDir(context))

    @Provides
    fun provideRideExportFiles(exports: CachedRideExports): RideExportFiles = exports

    @Provides
    fun provideStreetMapSupport(support: AndroidStreetMapSupport): StreetMapSupport = support

    @Provides
    fun provideRideDiskUsage(@ApplicationContext context: Context): RideDiskUsage = RideDiskUsage {
        withContext(Dispatchers.IO) { File(context.filesDir, "rides").walkBottomUp().filter { it.isFile }.sumOf { it.length() } }
    }

    @Provides
    @Singleton
    fun provideRideSavedNotifier(
        @ApplicationContext context: Context,
        library: RideLibrary,
        settingsRepository: SettingsRepository,
    ): RideSavedNotifier = RideSavedNotifier(context, library, settingsRepository, CoroutineScope(SupervisorJob() + Dispatchers.Default))

    @Provides
    @Singleton
    fun provideShortRideReview(
        settingsRepository: SettingsRepository,
        rides: RideCommandSink,
        applicationScope: CoroutineScope,
    ): ShortRideReview = ShortRideReview(settingsRepository, rides, applicationScope)

    /** The phone's clock and zone: the log groups and names rides in local time. */
    @Provides
    fun provideClock(): Clock = Clock.systemDefaultZone()

    @Provides
    @Singleton
    fun provideRidePositionSource(@ApplicationContext context: Context): RidePositionSource =
        AndroidRidePositionSource(context)

    @Provides
    @Singleton
    fun providePressureSource(@ApplicationContext context: Context): PressureSource = AndroidPressureSource(context)

    @Provides
    @Singleton
    fun provideDeviceState(@ApplicationContext context: Context): AndroidDeviceState = AndroidDeviceState(context)

    @Provides
    @Singleton
    fun provideDeviceConditions(state: AndroidDeviceState, grant: ForegroundServiceGrant): DeviceConditions =
        DeviceConditions(state.battery, state.screenOn, grant.locationGranted, state.gnssAvailable)

    @Provides
    @Singleton
    fun provideRideSignals(
        weatherSource: WeatherSource,
        callManager: CallManager,
        navManager: NavigationManager,
        musicManager: MusicManager,
        messageSource: MessageSource,
    ): RideSignals = RideSignals(
        weather = weatherSource.currentWeather,
        markers = RideMarkers.of(
            calls = callManager.activeCall,
            navigation = navManager.currentInstruction,
            music = musicManager.currentState,
            messages = messageSource.currentMessage,
        ),
    )

    /** Owned by the session controller through the ride participant: the only caller of start and stop. */
    @Provides
    @Singleton
    fun provideRideRecorder(
        sink: RideCommandSink,
        positions: RidePositionSource,
        pressure: PressureSource,
        conditions: DeviceConditions,
        signals: RideSignals,
        settingsRepository: SettingsRepository,
    ): RideRecorder = RideRecorder(
        sink = sink,
        positions = positions,
        pressure = pressure,
        conditions = conditions,
        signals = signals,
        settings = settingsRepository.settingsFlow.map { it.rides },
        clock = System::currentTimeMillis,
        newId = { UUID.randomUUID().toString() },
    )

    /** The same recorder as the rider's controls see it: they neither open nor close the session. */
    @Provides
    @Singleton
    fun provideRideController(recorder: RideRecorder): RideController = recorder

    @Provides
    @Singleton
    @RideLog
    fun provideRideLog(
        settingsRepository: SettingsRepository,
        applicationScope: CoroutineScope
    ): StateFlow<RideSettings> = settingsRepository.settingsFlow
        .map { it.rides }
        .distinctUntilChanged()
        .stateIn(applicationScope, SharingStarted.Eagerly, RideSettings())

    /**
     * Retention runs as each session starts: a ride never expires while it is being recorded. It
     * waits for [settled]: deleting by the retention of a restore about to be undone has no way back.
     */
    fun retentionOf(sink: RideCommandSink, settingsRepository: SettingsRepository, settled: suspend () -> Boolean): suspend () -> Unit = {
        if (settled()) {
            sink.submit(RideCommand.ApplyRetention(settingsRepository.getSettings().rides.retention, System.currentTimeMillis()))
        }
    }

    @Provides
    @Singleton
    fun provideMapLibreEngine(@ApplicationContext context: Context): MapLibreRideMapEngine =
        MapLibreRideMapEngine(context, StyleFileCache(File(context.cacheDir, "map-styles")))
}
