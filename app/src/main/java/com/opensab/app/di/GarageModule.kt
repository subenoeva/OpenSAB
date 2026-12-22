package com.opensab.app.di

import android.content.Context
import android.os.SystemClock
import com.opensab.app.source.garage.AndroidLocalNetworkAccess
import com.opensab.app.source.garage.KeystoreGarageSecretStore
import com.opensab.app.source.garage.LocalNetworkAccess
import com.opensab.app.source.garage.OkHttpGarageWebhookClient
import com.opensab.cluster.garage.GarageActionRunner
import com.opensab.cluster.garage.GarageGeofenceParticipant
import com.opensab.cluster.garage.GarageInterruptSource
import com.opensab.cluster.garage.GaragePromptController
import com.opensab.domain.audio.CuePlayer
import com.opensab.domain.garage.GarageAction
import com.opensab.domain.garage.GarageSecretStore
import com.opensab.domain.garage.GarageWebhookClient
import com.opensab.domain.ride.DeviceConditions
import com.opensab.domain.ride.RidePositionSource
import com.opensab.domain.settings.SettingsRepository
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import javax.inject.Qualifier
import javax.inject.Singleton

/** Every configured webhook action, whether or not the carousel shows them. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class GarageActions

@Module
@InstallIn(SingletonComponent::class)
object GarageModule {

    @Provides
    @Singleton
    fun provideLocalNetworkAccess(@ApplicationContext context: Context): LocalNetworkAccess =
        AndroidLocalNetworkAccess(context)

    @Provides
    @Singleton
    fun provideGarageWebhookClient(localNetwork: LocalNetworkAccess): GarageWebhookClient =
        OkHttpGarageWebhookClient(localNetwork = localNetwork)

    @Provides
    @Singleton
    fun provideGarageSecretStore(@ApplicationContext context: Context): GarageSecretStore =
        KeystoreGarageSecretStore(context)

    @Provides
    @Singleton
    fun provideGaragePromptController(
        webhookClient: GarageWebhookClient,
        secretStore: GarageSecretStore,
        cuePlayer: CuePlayer,
        settingsRepository: SettingsRepository,
    ): GaragePromptController = GaragePromptController(
        webhookClient = webhookClient,
        secretStore = secretStore,
        cuePlayer = cuePlayer,
        isActionStillValid = { prompted ->
            val garage = settingsRepository.getSettings().garage
            garage.enabled && garage.actions.any { it == prompted }
        },
        clockMillis = SystemClock::elapsedRealtime,
    )

    @Provides
    @Singleton
    @GarageActions
    fun provideGarageActions(
        settingsRepository: SettingsRepository,
        applicationScope: CoroutineScope,
    ): StateFlow<List<GarageAction>> = settingsRepository.settingsFlow
        .map { it.garage.actions }
        .stateIn(applicationScope, SharingStarted.Eagerly, emptyList())

    /**
     * Asks the repository and not [GarageActions], whose copy can still hold an action already edited
     * or deleted. `garage.enabled` is not looked at: it governs only the proximity prompts.
     */
    @Provides
    @Singleton
    fun provideGarageActionRunner(
        webhookClient: GarageWebhookClient,
        secretStore: GarageSecretStore,
        cuePlayer: CuePlayer,
        settingsRepository: SettingsRepository,
    ): GarageActionRunner = GarageActionRunner(
        webhookClient = webhookClient,
        secretStore = secretStore,
        cuePlayer = cuePlayer,
        isActionStillValid = { action -> action in settingsRepository.getSettings().garage.actions },
    )

    @Provides
    @Singleton
    fun provideGarageInterruptSource(
        controller: GaragePromptController,
    ): GarageInterruptSource = GarageInterruptSource(controller)

    @Provides
    @Singleton
    fun provideGarageGeofenceParticipant(
        controller: GaragePromptController,
        settingsRepository: SettingsRepository,
        deviceConditions: DeviceConditions,
        positionSource: RidePositionSource,
    ): GarageGeofenceParticipant = GarageGeofenceParticipant(
        controller = controller,
        settings = settingsRepository.settingsFlow.map { it.garage }.distinctUntilChanged(),
        locationGranted = deviceConditions.locationGranted,
        positionSource = positionSource,
    )
}
