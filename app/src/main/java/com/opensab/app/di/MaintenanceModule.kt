package com.opensab.app.di

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStoreFile
import com.opensab.app.persistence.DataStoreMaintenanceStore
import com.opensab.app.service.AppVisibility
import com.opensab.app.source.maintenance.AndroidBootTime
import com.opensab.app.source.maintenance.AndroidMaintenanceAlarm
import com.opensab.app.source.maintenance.AndroidMaintenancePoster
import com.opensab.app.source.maintenance.MaintenanceReminder
import com.opensab.app.ui.maintenance.LiveRideSource
import com.opensab.domain.autoconnect.AclPresence
import com.opensab.domain.maintenance.MaintenanceStore
import com.opensab.domain.ride.RideRecorder
import com.opensab.domain.ride.store.RideLibrary
import com.opensab.logging.Log
import com.opensab.sab.session.SabSessions
import com.opensab.sab.session.vehicle.VehicleRepository
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import java.time.Clock
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object MaintenanceModule {

    /**
     * In a file of its own: it grows with the ride log, and the store the settings and the bikes
     * share is rewritten whole on every change. Nothing there is moved or read.
     */
    @Provides
    @Singleton
    fun provideMaintenanceStore(@ApplicationContext context: Context, applicationScope: CoroutineScope): MaintenanceStore =
        DataStoreMaintenanceStore(
            PreferenceDataStoreFactory.create(
                corruptionHandler = ReplaceFileCorruptionHandler { exception ->
                    Log.e(exception, "The maintenance store could not be read and is being replaced")
                    emptyPreferences()
                },
                scope = applicationScope,
                produceFile = { context.preferencesDataStoreFile("maintenance") },
            )
        )

    @Provides
    fun provideLiveRideSource(recorder: RideRecorder): LiveRideSource = LiveRideSource { recorder.live.value }

    @Provides
    @Singleton
    fun provideMaintenanceReminder(
        @ApplicationContext context: Context,
        store: MaintenanceStore,
        library: RideLibrary,
        vehicles: VehicleRepository,
        sessions: SabSessions,
        recorder: RideRecorder,
        links: AclPresence,
        appVisibility: AppVisibility,
        clock: Clock,
        applicationScope: CoroutineScope,
    ): MaintenanceReminder = MaintenanceReminder(
        store = store,
        library = library,
        vehicles = vehicles,
        sessions = sessions,
        live = recorder.live,
        links = links,
        appOnScreen = appVisibility::isResumed,
        poster = AndroidMaintenancePoster(context),
        alarm = AndroidMaintenanceAlarm(context),
        clock = clock,
        bootTime = AndroidBootTime(context),
        scope = applicationScope,
    )
}
