package com.opensab.app.source.audio

import android.app.NotificationManager
import android.content.Context
import android.media.AudioManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import com.opensab.domain.audio.Cue
import com.opensab.domain.audio.CueLoudness
import org.junit.Test
import org.junit.runner.RunWith

/** On Android 8 the app could not open, for having more tracks than it is given. */
@SdkSuppress(maxSdkVersion = 27)
@RunWith(AndroidJUnit4::class)
class AndroidCuePlayerTest {

    /** Next to the tracks of the running app, which are there already. */
    @Test
    fun everyCueCanBePlayedInARow() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        AndroidCuePlayer(
            context.getSystemService(AudioManager::class.java),
            context.getSystemService(NotificationManager::class.java)
        ) { CueLoudness.LOUD }.use { player ->
            repeat(3) {
                for (cue in Cue.entries) {
                    player.play(cue)
                    player.alert.play(cue)
                }
            }
        }
    }
}
