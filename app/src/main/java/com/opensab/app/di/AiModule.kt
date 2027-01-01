package com.opensab.app.di

import android.content.Context
import com.opensab.app.source.ai.AndroidDeviceAiHardwareReader
import com.opensab.app.source.ai.ContentModelDocumentOpener
import com.opensab.app.source.ai.DeviceAiHardwareReader
import com.opensab.app.source.ai.GitHubModelCatalogRepository
import com.opensab.app.source.ai.LiteRtLocalAiEngine
import com.opensab.app.source.ai.LocalModelCoordinator
import com.opensab.app.source.ai.LocalModelDownloader
import com.opensab.app.source.ai.LocalModelImporter
import com.opensab.app.source.ai.LocalModelLibrary
import com.opensab.app.source.ai.LocalModelStore
import com.opensab.app.source.ai.MemoryPressureObserver
import com.opensab.app.source.ai.ModelTrialRunner
import com.opensab.app.source.ride.RideSavedNotifier
import com.opensab.cluster.ai.MessageAiCoordinator
import com.opensab.domain.ai.AutoRideSummaryCoordinator
import com.opensab.domain.ai.LocalAiEngine
import com.opensab.domain.ai.ModelCatalogRepository
import com.opensab.domain.message.MessageSource
import com.opensab.domain.ride.store.RideLibrary
import com.opensab.domain.settings.SettingsRepository
import com.opensab.sab.session.SabSessions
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
    fun provideLocalModelLibrary(
        @ApplicationContext context: Context,
        official: LocalModelStore,
    ): LocalModelLibrary = LocalModelLibrary(File(context.filesDir, "ai"), official)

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
    fun provideLiteRtLocalAiEngine(
        @ApplicationContext context: Context,
        library: LocalModelLibrary,
    ): LiteRtLocalAiEngine = LiteRtLocalAiEngine(context, library)

    @Provides
    fun provideLocalAiEngine(engine: LiteRtLocalAiEngine): LocalAiEngine = engine

    @Provides
    fun provideModelTrialRunner(engine: LiteRtLocalAiEngine): ModelTrialRunner = engine

    @Provides
    @Singleton
    fun provideLocalModelImporter(
        @ApplicationContext context: Context,
        library: LocalModelLibrary,
        official: LocalModelStore,
        hardware: DeviceAiHardwareReader,
    ): LocalModelImporter = LocalModelImporter(
        library = library,
        opener = ContentModelDocumentOpener(context.contentResolver),
        usableSpaceBytes = official::usableSpaceBytes,
        totalRamBytes = { hardware.read().totalRamBytes },
    )

    @Provides
    @Singleton
    fun provideLocalModelCoordinator(
        library: LocalModelLibrary,
        importer: LocalModelImporter,
        downloader: LocalModelDownloader,
        engine: LocalAiEngine,
        trialRunner: ModelTrialRunner,
        sabSessions: SabSessions,
        settingsRepository: SettingsRepository,
    ): LocalModelCoordinator = LocalModelCoordinator(
        library = library,
        importer = importer,
        downloader = downloader,
        engine = engine,
        trialRunner = trialRunner,
        sabSessions = sabSessions,
        settingsRepository = settingsRepository,
    )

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
        languageTagProvider = { Locale.getDefault().language.ifBlank { "en" } },
        zoneProvider = { ZoneId.systemDefault() },
        onAutoSummarySaved = { updated -> rideSavedNotifier.notify(updated) },
    )
}
