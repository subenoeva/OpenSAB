package com.opensab.app.di

import android.app.LocaleManager
import android.content.Context
import android.content.res.Resources
import android.os.Build
import com.opensab.app.source.nav.ResourceRouteTextResolver
import com.opensab.app.source.text.AndroidAppLanguage
import com.opensab.app.source.text.AppLanguage
import com.opensab.app.source.text.ClusterContext
import com.opensab.app.source.text.PhoneCountry
import com.opensab.app.source.text.ResourceClusterTextResolver
import com.opensab.app.source.text.ResourceRideFigures
import com.opensab.cluster.text.ClusterPresentation
import com.opensab.cluster.text.ClusterTextResolver
import com.opensab.cluster.text.ReadyClusterText
import com.opensab.cluster.text.RideFigures
import com.opensab.cluster.text.WeatherCaptionResolver
import com.opensab.domain.nav.route.RouteInstructionWriter
import com.opensab.domain.settings.SettingsRepository
import com.opensab.domain.settings.resolveClusterLanguage
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Qualifier
import javax.inject.Singleton

/** The rider's choice of language for the cluster, one it has words for: null follows the app. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ClusterLanguageSetting

/** What the cluster is written in right now, region included: a new value is a page to draw again. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ClusterRedrawLanguage

/**
 * The words the cluster paints.
 *
 * One instance behind the port, and a singleton for the same reason `SpeechModule`'s resolver is:
 * it holds the application context and nothing else, and two of them would be two objects doing
 * one job.
 */
@Module
@InstallIn(SingletonComponent::class)
object TextModule {

    @Provides
    @Singleton
    @ClusterLanguageSetting
    fun provideClusterLanguage(
        settingsRepository: SettingsRepository,
        applicationScope: CoroutineScope,
    ): StateFlow<String?> = settingsRepository.settingsFlow
        .map(::resolveClusterLanguage)
        .stateIn(applicationScope, SharingStarted.Eagerly, null)

    @Provides
    @Singleton
    fun provideAppLanguage(@ApplicationContext context: Context): AppLanguage = AndroidAppLanguage(context)

    /** Before Android 13 no app has a language of its own, so the system resources are those of the phone. */
    @Provides
    @Singleton
    fun providePhoneCountry(@ApplicationContext context: Context): PhoneCountry = PhoneCountry {
        val phone = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.getSystemService(LocaleManager::class.java).systemLocales
        } else {
            Resources.getSystem().configuration.locales
        }
        List(phone.size()) { phone[it] }
    }

    /** The app counts only while the cluster follows it: otherwise nothing is written to the link. */
    @Provides
    @Singleton
    @ClusterRedrawLanguage
    fun provideClusterRedrawLanguage(
        @ClusterLanguageSetting clusterLanguage: StateFlow<@JvmSuppressWildcards String?>,
        appLanguage: AppLanguage,
        applicationScope: CoroutineScope,
    ): StateFlow<String> = combine(clusterLanguage, appLanguage.state) { chosen, app -> chosen ?: app.effective }
        .stateIn(applicationScope, SharingStarted.Eagerly, clusterLanguage.value ?: appLanguage.state.value.effective)

    @Provides
    @Singleton
    fun provideClusterContext(
        @ApplicationContext context: Context,
        @ClusterLanguageSetting language: StateFlow<@JvmSuppressWildcards String?>,
    ): ClusterContext = ClusterContext(context, language)

    @Provides
    @Singleton
    fun provideResourceClusterTextResolver(
        context: ClusterContext
    ): ResourceClusterTextResolver = ResourceClusterTextResolver(context)

    @Provides
    fun provideClusterTextResolver(
        resolver: ResourceClusterTextResolver
    ): ClusterTextResolver = resolver

    @Provides
    @Singleton
    fun provideReadyClusterText(
        resolver: ClusterTextResolver,
        @ClusterLanguageSetting language: StateFlow<@JvmSuppressWildcards String?>,
        applicationScope: CoroutineScope,
    ): ReadyClusterText = ReadyClusterText(resolver, applicationScope).also { words ->
        applicationScope.launch { language.collect { words.refresh() } }
    }

    @Provides
    fun provideWeatherCaptionResolver(
        resolver: ResourceClusterTextResolver
    ): WeatherCaptionResolver = resolver

    @Provides
    @Singleton
    fun provideRideFigures(context: ClusterContext): RideFigures =
        ResourceRideFigures { context.current().resources.configuration.locales[0] }

    @Provides
    @Singleton
    fun provideClusterPresentation(
        resolver: ResourceClusterTextResolver,
        clusterContext: ClusterContext
    ): ClusterPresentation = ClusterPresentation(
        text = resolver,
        captions = resolver,
        route = RouteInstructionWriter(ResourceRouteTextResolver(clusterContext::current))
    )
}

