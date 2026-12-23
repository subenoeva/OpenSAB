package com.opensab.app.di

import android.content.Context
import android.os.SystemClock
import com.opensab.app.source.garage.AndroidLocalNetworkAccess
import com.opensab.app.source.garage.KeystoreGarageSecretStore
import com.opensab.app.source.garage.LocalNetworkAccess
import com.opensab.app.source.garage.OkHttpGarageWebhookClient
import com.opensab.app.ui.garage.GarageTouch
import com.opensab.cluster.garage.GarageExecutionGate
import com.opensab.cluster.garage.GarageGeofenceParticipant
import com.opensab.cluster.garage.GarageInterruptSource
import com.opensab.cluster.garage.GaragePromptController
import com.opensab.cluster.garage.GarageRoute
import com.opensab.cluster.safety.CrashAlertController
import com.opensab.cluster.text.ClusterTextResolver
import com.opensab.domain.audio.CuePlayer
import com.opensab.domain.call.CallManager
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
    @GarageActions
    fun provideGarageActions(
        settingsRepository: SettingsRepository,
        applicationScope: CoroutineScope,
    ): StateFlow<List<GarageAction>> = settingsRepository.settingsFlow
        .map { it.garage.actions }
        .stateIn(applicationScope, SharingStarted.Eagerly, emptyList())

    @Provides
    @Singleton
    fun provideGarageExecutionGate(
        webhookClient: GarageWebhookClient,
        secretStore: GarageSecretStore,
        cuePlayer: CuePlayer,
        settingsRepository: SettingsRepository,
    ): GarageExecutionGate =
        garageExecutionGate(webhookClient, secretStore, cuePlayer, settingsRepository, SystemClock::elapsedRealtime)

    /**
     * Asks the repository and not [GarageActions], whose copy can still hold an action already edited
     * or deleted. `garage.enabled` governs only the proximity prompts.
     */
    internal fun garageExecutionGate(
        webhookClient: GarageWebhookClient,
        secretStore: GarageSecretStore,
        cuePlayer: CuePlayer,
        settingsRepository: SettingsRepository,
        clockMillis: () -> Long,
    ): GarageExecutionGate = GarageExecutionGate(
        webhookClient = webhookClient,
        secretStore = secretStore,
        cuePlayer = cuePlayer,
        isStillValid = { route, action ->
            val garage = settingsRepository.getSettings().garage
            action in garage.actions && (route != GarageRoute.PROMPT || garage.enabled)
        },
        clockMillis = clockMillis,
    )

    /** Not shared: each screen has its own choice and its own result to tell. */
    @Provides
    fun provideGarageTouch(
        gate: GarageExecutionGate,
        @GarageActions actions: StateFlow<@JvmSuppressWildcards List<GarageAction>>,
        crashAlertController: CrashAlertController,
        callManager: CallManager,
    ): GarageTouch = GarageTouch(gate, actions, crashAlertController.state, callManager.activeCall)

    @Provides
    @Singleton
    fun provideGaragePromptController(gate: GarageExecutionGate): GaragePromptController = GaragePromptController(gate)

    @Provides
    @Singleton
    fun provideGarageInterruptSource(
        controller: GaragePromptController,
        copy: ClusterTextResolver,
    ): GarageInterruptSource = GarageInterruptSource(controller, copy)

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
