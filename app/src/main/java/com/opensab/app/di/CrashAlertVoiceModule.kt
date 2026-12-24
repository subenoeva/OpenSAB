package com.opensab.app.di

import android.content.Context
import com.opensab.app.source.audio.AndroidCuePlayer
import com.opensab.app.source.speech.AndroidSpeechSynthesizer
import com.opensab.app.source.speech.crashAlertText
import com.opensab.app.ui.safety.isHandlebarHeard
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.cluster.safety.CrashAlertController
import com.opensab.cluster.safety.CrashAlertVoice
import com.opensab.domain.audio.AudioFocus
import com.opensab.domain.speech.SpeechSynthesizer
import com.opensab.sab.session.SabSessions
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import javax.inject.Provider
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object CrashAlertVoiceModule {

    /** It asks for the motorcycle and for the voice of the pages only once there is an alert. */
    @Provides
    @Singleton
    fun provideCrashAlertVoice(
        @ApplicationContext context: Context,
        controller: CrashAlertController,
        cuePlayer: AndroidCuePlayer,
        audioFocus: AudioFocus,
        pages: Provider<SpeechSynthesizer>,
        sessions: Provider<SabSessions>,
        mirror: Provider<ProjectionMirror>,
        applicationScope: CoroutineScope,
    ): CrashAlertVoice = CrashAlertVoice(
        alert = controller.alert,
        handlebarHeard = { isHandlebarHeard(sessions.get().state.value, mirror.get().state.value) },
        words = context::crashAlertText,
        newEngine = { AndroidSpeechSynthesizer(context, cuePlayer::alertVoiceAttributes) },
        audioFocus = audioFocus,
        hushOthers = { pages.get().stop() },
        scope = applicationScope,
        engineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(ENGINE_THREADS)),
    )

    /** On top of those of `Dispatchers.IO`, which runs the countdown: a hung engine keeps its thread. */
    private const val ENGINE_THREADS = 64
}
