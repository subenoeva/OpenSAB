package com.opensab.app.source.music

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import com.opensab.domain.music.BoundSession
import com.opensab.domain.music.LiveMediaSession
import com.opensab.domain.music.MediaSessionSnapshot
import com.opensab.domain.music.MediaSessionSource
import com.opensab.domain.music.PauseHandle
import com.opensab.domain.music.PlaybackStatus
import com.opensab.domain.music.TrackMetadata
import com.opensab.domain.music.isSameSession
import com.opensab.domain.music.playbackStatusOf
import com.opensab.domain.music.selectLiveSession
import com.opensab.logging.Log
import kotlinx.coroutines.flow.StateFlow

/**
 * [MediaSessionSource] over the real Android media session stack.
 *
 * Reading other apps' sessions is gated behind an enabled [OpenSabNotificationListenerService]:
 * without it every call to `getActiveSessions` throws `SecurityException`. That failure is
 * expected — the user may simply not have granted media access yet — so it degrades to "no active
 * session" and never propagates to the motorcycle session.
 */
class MediaSessionManagerSource(
    context: Context,
    private val listenerComponent: ComponentName = ComponentName(
        context.applicationContext,
        OpenSabNotificationListenerService::class.java
    )
) : MediaSessionSource {

    private val appContext = context.applicationContext

    private val sessionManager: MediaSessionManager? =
        appContext.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager

    /** Framework callbacks are delivered on this looper, never on the BLE coroutine dispatchers. */
    private val handler = Handler(Looper.getMainLooper())

    @Volatile
    private var preferredPackage: String? = null

    private val sessionsChangedListener =
        MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
            logControllers("OnActiveSessionsChanged", controllers)
            binding.bind { selectController(controllers) }
        }

    private val controllerCallback = object : MediaController.Callback() {

        override fun onMetadataChanged(metadata: MediaMetadata?) = binding.publish()

        override fun onPlaybackStateChanged(state: PlaybackState?) = binding.publish()

        override fun onSessionDestroyed() {
            refreshControllers()
        }
    }

    private val binding: SessionBinding<MediaController> = SessionBinding(
        isSame = { bound, next -> isSameSession(bound?.toLiveSession(), next?.toLiveSession()) },
        onChange = { old, new ->
            old?.unregisterCallback(controllerCallback)
            new?.registerCallback(controllerCallback, handler)
            Log.i("Active media session: ${new?.packageName ?: "none"}")
        },
        read = ::snapshotOf,
        onFailure = { Log.w(it, "No media session can be read: media access may not be granted") }
    )
    override val activeSession: StateFlow<MediaSessionSnapshot?> = binding.activeSession
    override val boundSession: StateFlow<BoundSession?> = binding.boundSession

    // Under this object, which is always taken before [binding] and never inside it.
    private var clientCount = 0
    private var isListenerRegistered = false

    override fun setPreferredPackage(packageName: String?) {
        Log.d("MediaSessionManagerSource: setPreferredPackage=$packageName")
        preferredPackage = packageName
        refreshControllers()
    }

    /** Whole under the lock, as [stop] is: the client that leaves must not unbind what the next one has bound. */
    override fun start(): Unit = synchronized(this) {
        clientCount++
        val manager = sessionManager
        if (manager == null) {
            Log.w("MediaSessionManager unavailable on this device; music projection disabled")
            return
        }

        if (!isListenerRegistered) {
            runCatching {
                manager.addOnActiveSessionsChangedListener(sessionsChangedListener, listenerComponent, handler)
                isListenerRegistered = true
            }.onFailure { Log.w(it, "No media access granted: notification listener is not enabled") }
        }
        refreshControllers()
    }

    private fun refreshControllers() {
        val manager = sessionManager ?: return
        binding.bind {
            val controllers = manager.getActiveSessions(listenerComponent)
            logControllers("refreshControllers", controllers)
            selectController(controllers)
        }
    }

    private fun logControllers(tag: String, controllers: List<MediaController>?) {
        val summary = controllers?.map {
            "${it.packageName}(state=${it.playbackState?.state})"
        } ?: emptyList()
        Log.i("MediaSessionManagerSource [$tag]: count=${controllers?.size ?: 0}, preferred=$preferredPackage, sessions=$summary")
    }

    private fun selectController(controllers: List<MediaController>?): MediaController? {
        val live = controllers.orEmpty()
        val index = selectLiveSession(live.map { it.toLiveSession() }, preferredPackage) ?: return null
        val chosen = live[index]
        Log.d("selectController: chose ${chosen.packageName} (preferred=$preferredPackage)")
        return chosen
    }

    override fun stop(): Unit = synchronized(this) {
        clientCount = (clientCount - 1).coerceAtLeast(0)
        if (clientCount > 0) {
            refreshControllers()
            return
        }
        isListenerRegistered = false
        val _ = runCatching { sessionManager?.removeOnActiveSessionsChangedListener(sessionsChangedListener) }
        binding.bind { null }
    }

    override fun play() {
        binding.current?.transportControls?.play()
    }

    override fun pause() {
        binding.current?.transportControls?.pause()
    }

    override fun pauseHandle(): PauseHandle? {
        val bound = binding.current ?: return null
        return object : PauseHandle {
            /** A player that has gone since says nothing, which is not playing. */
            override fun isPlaying(): Boolean = runCatching {
                playbackStatusOf(bound.playbackState?.state ?: PLAYBACK_STATE_NONE) == PlaybackStatus.PLAYING
            }.getOrDefault(false)

            override fun pause() {
                bound.transportControls.pause()
            }

            override fun resume() {
                bound.transportControls.play()
            }
        }
    }

    override fun skipToNext() {
        binding.current?.transportControls?.skipToNext()
    }

    override fun skipToPrevious() {
        binding.current?.transportControls?.skipToPrevious()
    }

    private fun MediaController.toLiveSession() = LiveMediaSession(
        packageName = packageName,
        state = playbackState?.state,
        token = sessionToken
    )

    private fun snapshotOf(active: MediaController): MediaSessionSnapshot {
        val metadata = active.metadata
        return MediaSessionSnapshot(
            packageName = active.packageName,
            metadata = TrackMetadata(
                title = metadata?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty(),
                artist = metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST)
                    ?: metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST).orEmpty(),
                album = metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM),
                durationMs = metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
            ),
            status = playbackStatusOf(active.playbackState?.state ?: PLAYBACK_STATE_NONE)
        )
    }

    private companion object {
        /** Mirrors `PlaybackState.STATE_NONE`; see the note in MediaMappers.kt. */
        const val PLAYBACK_STATE_NONE = 0
    }
}
