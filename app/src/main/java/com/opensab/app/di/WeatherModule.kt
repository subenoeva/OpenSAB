package com.opensab.app.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import com.opensab.app.persistence.DataStoreWeatherCache
import com.opensab.app.source.text.PhoneCountry
import com.opensab.app.source.weather.AndroidLocationSource
import com.opensab.app.source.weather.JdkHttpGetClient
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.SettingsRepository
import com.opensab.domain.settings.TemperatureUnit
import com.opensab.domain.settings.Tunable
import com.opensab.domain.settings.resolveTemperatureUnit
import com.opensab.domain.weather.DefaultWeatherSource
import com.opensab.domain.weather.HttpGetClient
import com.opensab.domain.weather.LocationSource
import com.opensab.domain.weather.WeatherCache
import com.opensab.domain.weather.WeatherSource
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.Flow
import javax.inject.Singleton
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

/** A null preference means the rider never chose, and the [country] of the phone decides. */
internal fun temperatureUnit(settings: Flow<AppSettings>, country: Flow<String>): Flow<TemperatureUnit> =
    combine(settings, country) { chosen, where -> resolveTemperatureUnit(chosen.temperatureUnit, where) }.distinctUntilChanged()

@Module
@InstallIn(SingletonComponent::class)
object WeatherModule {

    @Provides
    @Singleton
    fun provideLocationSource(
        @ApplicationContext context: Context
    ): LocationSource = AndroidLocationSource(context)

    @Provides
    @Singleton
    fun provideHttpGetClient(): HttpGetClient = JdkHttpGetClient()

    @Provides
    @Singleton
    fun provideWeatherCache(
        dataStore: DataStore<Preferences>
    ): WeatherCache = DataStoreWeatherCache(dataStore, nowMillis = System::currentTimeMillis)

    /**
     * The one weather source of the session.
     *
     * The unit is resolved rather than read: a null preference means the rider never chose, and the
     * country of the phone decides — Fahrenheit in the United States and Celsius everywhere else. No
     * language chosen for the app, the cluster or the voice changes it.
     */
    @Provides
    @Singleton
    fun provideWeatherSource(
        locationSource: LocationSource,
        httpClient: HttpGetClient,
        cache: WeatherCache,
        settingsRepository: SettingsRepository,
        phoneCountry: PhoneCountry
    ): WeatherSource = DefaultWeatherSource(
        locationSource = locationSource,
        httpClient = httpClient,
        cache = cache,
        temperatureUnit = temperatureUnit(settingsRepository.settingsFlow, phoneCountry.state),
        nowMillis = System::currentTimeMillis,
        refreshInterval = settingsRepository.reader(Tunable.WEATHER_REFRESH)
    )
}
