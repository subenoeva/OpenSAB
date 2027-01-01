package com.opensab.app.di

import android.content.Context
import com.opensab.app.source.ai.AndroidDeviceAiHardwareReader
import com.opensab.app.source.ai.DeviceAiHardwareReader
import com.opensab.app.source.ai.GitHubModelCatalogRepository
import com.opensab.app.source.ai.LiteRtLocalAiEngine
import com.opensab.app.source.ai.LocalModelDownloader
import com.opensab.app.source.ai.LocalModelStore
import com.opensab.app.source.ai.MemoryPressureObserver
import com.opensab.app.source.ride.RideSavedNotifier
import com.opensab.cluster.ai.MessageAiCoordinator
import com.opensab.domain.ai.AutoRideSummaryCoordinator
import com.opensab.domain.ai.LocalAiEngine
import com.opensab.domain.ai.ModelCatalogRepository
import com.opensab.domain.message.MessageSource
import com.opensab.domain.ride.store.RideLibrary
import com.opensab.domain.settings.SettingsRepository
import com.opensab.domain.settings.resolveRideTextLanguage
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.io.File
import java.time.ZoneId
import java.util.Locale
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AiModule {

    @Provides
    @Singleton
    fun provideLocalModelStore(@ApplicationContext context: Context): LocalModelStore =
        LocalModelStore(
            directory = File(context.filesDir, "ai"),
            cacheDirectory = File(context.cacheDir, LocalModelStore.LITERTLM_CACHE_DIR_NAME),
        )

    @Provides
    @Singleton
    fun provideDeviceAiHardwareReader(@ApplicationContext context: Context): DeviceAiHardwareReader =
        AndroidDeviceAiHardwareReader(context.applicationContext)

    @Provides
    @Singleton
    fun provideLocalModelDownloader(modelStore: LocalModelStore): LocalModelDownloader =
        LocalModelDownloader(modelStore, LocalModelDownloader.defaultClient())

    @Provides
    @Singleton
    fun provideModelCatalogRepository(): ModelCatalogRepository =
        GitHubModelCatalogRepository(LocalModelDownloader.defaultClient())

    @Provides
    @Singleton
    fun provideLocalAiEngine(
        @ApplicationContext context: Context,
        modelStore: LocalModelStore,
    ): LocalAiEngine = LiteRtLocalAiEngine(context, modelStore)

    @Provides
    @Singleton
    fun provideMemoryPressureObserver(engine: LocalAiEngine): MemoryPressureObserver =
        MemoryPressureObserver(engine)

    @Provides
    @Singleton
    fun provideMessageAiCoordinator(
        engine: LocalAiEngine,
        settingsRepository: SettingsRepository,
        messageSource: MessageSource,
        @QuickReplies fixedQuickReplies: StateFlow<@JvmSuppressWildcards List<String>>,
    ): MessageAiCoordinator = MessageAiCoordinator(
        engine = engine,
        settings = settingsRepository.settingsFlow.map { it.ai }.distinctUntilChanged(),
        currentMessage = messageSource.currentMessage,
        canReply = messageSource.canReply,
        fixedQuickReplies = fixedQuickReplies,
    )

    @Provides
    @Singleton
    fun provideAutoRideSummaryCoordinator(
        library: RideLibrary,
        engine: LocalAiEngine,
        settingsRepository: SettingsRepository,
        rideSavedNotifier: RideSavedNotifier,
        applicationScope: CoroutineScope,
    ): AutoRideSummaryCoordinator = AutoRideSummaryCoordinator(
        library = library,
        engine = engine,
        settingsRepository = settingsRepository,
        scope = applicationScope,
        languageTagProvider = { resolveRideTextLanguage(it) { Locale.getDefault().language } },
        zoneProvider = { ZoneId.systemDefault() },
        onAutoSummarySaved = { updated -> rideSavedNotifier.notify(updated) },
    )
}
