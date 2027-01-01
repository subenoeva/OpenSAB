package com.opensab.app.di

import android.content.Context
import androidx.core.net.toUri
import com.opensab.app.source.nav.AndroidAppTextSource
import com.opensab.app.source.nav.AndroidDeviceUnlockSource
import com.opensab.app.source.nav.AndroidNavigationLauncher
import com.opensab.app.source.nav.MapsArrowCatalog
import com.opensab.app.source.nav.NavigationAppTexts
import com.opensab.app.source.nav.ResourceRouteTextResolver
import com.opensab.app.source.text.ClusterContext
import com.opensab.app.ui.settings.RouteDocumentOpener
import com.opensab.domain.nav.DeviceUnlockSource
import com.opensab.domain.nav.NavigationLauncher
import com.opensab.domain.nav.NavigationNotificationBus
import com.opensab.domain.nav.OwnRouteGuidance
import com.opensab.domain.nav.route.FileRouteStore
import com.opensab.domain.nav.route.RouteInstructionWriter
import com.opensab.domain.nav.route.RouteNavigator
import com.opensab.domain.ride.DeviceConditions
import com.opensab.domain.ride.RidePositionSource
import com.opensab.domain.settings.SettingsRepository
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import java.io.IOException
import javax.inject.Qualifier
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** The rider's "Intercept GPS Notifications", as a flow the listener service reads on every notification. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class InterceptGpsNotifications

@Module
@InstallIn(SingletonComponent::class)
object NavModule {

    @Provides
    @Singleton
    fun provideNavigationLauncher(@ApplicationContext context: Context): NavigationLauncher =
        AndroidNavigationLauncher(context)

    @Provides
    @Singleton
    fun provideDeviceUnlockSource(@ApplicationContext context: Context): DeviceUnlockSource =
        AndroidDeviceUnlockSource(context)

    @Provides
    @Singleton
    fun provideMapsArrowCatalog(@ApplicationContext context: Context): MapsArrowCatalog =
        MapsArrowCatalog(context)

    @Provides
    @Singleton
    fun provideNavigationAppTexts(@ApplicationContext context: Context): NavigationAppTexts =
        NavigationAppTexts(
            source = AndroidAppTextSource(context),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            readOn = Dispatchers.IO
        )

    /** The GPX follower: it shares the ride log's receiver and its conditions, and asks for its own fixes. */
    @Provides
    @Singleton
    fun provideRouteNavigator(
        @ApplicationContext context: Context,
        positions: RidePositionSource,
        conditions: DeviceConditions,
        clusterContext: ClusterContext
    ): RouteNavigator = RouteNavigator(
        store = FileRouteStore(File(context.filesDir, "navigation/route.gpx")),
        positions = positions,
        locationGranted = conditions.locationGranted,
        gnssAvailable = conditions.gnssAvailable,
        writer = RouteInstructionWriter(ResourceRouteTextResolver(clusterContext::current))
    )

    @Provides
    fun provideOwnRouteGuidance(navigator: RouteNavigator): OwnRouteGuidance = navigator

    @Provides
    fun provideRouteDocumentOpener(@ApplicationContext context: Context): RouteDocumentOpener =
        RouteDocumentOpener { uri ->
            context.contentResolver.openInputStream(uri.toUri()) ?: throw IOException("The document has no content")
        }

    @Provides
    @Singleton
    @InterceptGpsNotifications
    fun provideInterceptGpsNotifications(
        settingsRepository: SettingsRepository,
        applicationScope: CoroutineScope,
        navigationBus: NavigationNotificationBus
    ): StateFlow<Boolean> = settingsRepository.settingsFlow
        .map { it.interceptGpsNotifications }
        .stateIn(applicationScope, SharingStarted.Eagerly, true)
        // The bus outlives sessions and listeners, so it has to hear the change itself.
        .also { enabled -> applicationScope.launch { enabled.collect(navigationBus::setAccepting) } }
}
