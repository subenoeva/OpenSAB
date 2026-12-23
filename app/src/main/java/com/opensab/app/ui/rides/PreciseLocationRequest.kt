package com.opensab.app.ui.rides

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect

/**
 * **Sole owner of what the app remembers about asking for precise location**: whether it has asked
 * (the only way to tell a final denial from never having asked) and whether the one-time notice
 * after an update was shown.
 */
class PreciseLocationMemory(private val context: Context) {
    private val preferences = context.getSharedPreferences("ride_location_prompt", Context.MODE_PRIVATE)

    val asked: Boolean get() = preferences.getBoolean(ASKED, false)

    /** Asked with approximate already held, which Android puts as a question of its own. */
    val upgradeAsked: Boolean get() = preferences.getBoolean(UPGRADE_ASKED, false)

    /** To call right before asking. */
    fun recordAsk() {
        val holdsApproximate = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        preferences.edit { putBoolean(if (holdsApproximate) UPGRADE_ASKED else ASKED, true) }
    }

    var noticeShown: Boolean
        get() = preferences.getBoolean(NOTICE_SHOWN, false)
        set(value) = preferences.edit { putBoolean(NOTICE_SHOWN, value) }

    private companion object {
        const val ASKED = "asked"
        const val UPGRADE_ASKED = "upgrade_asked"
        const val NOTICE_SHOWN = "notice_shown"
    }
}

/** What the ride log still needs, and the one tap that gets it: the dialog, or the app's settings. */
class PreciseLocationPromptState(
    val need: PreciseLocationNeed,
    val memory: PreciseLocationMemory,
    val act: () -> Unit,
)

/** Read again each time the screen comes back and after every answer. */
@Composable
fun rememberPreciseLocationPrompt(rideLogOn: Boolean): PreciseLocationPromptState {
    val context = LocalContext.current
    val memory = remember { PreciseLocationMemory(context.applicationContext) }
    fun granted(permission: String) = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    fun read(): Triple<Boolean, Boolean, Boolean> {
        val fine = granted(Manifest.permission.ACCESS_FINE_LOCATION)
        val rationale = context.findActivity()?.let {
            ActivityCompat.shouldShowRequestPermissionRationale(it, Manifest.permission.ACCESS_FINE_LOCATION)
        } ?: true
        val coarse = granted(Manifest.permission.ACCESS_COARSE_LOCATION)
        return Triple(fine, coarse, PreciseLocationPrompt.blocked(memory.asked, memory.upgradeAsked, fine, coarse, rationale))
    }
    var status by remember { mutableStateOf(read()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { status = read() }
    val dialog = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { status = read() }
    val settings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { status = read() }

    val (fine, coarse, blocked) = status
    val need = PreciseLocationPrompt.need(rideLogOn, fine, coarse, blocked)
    return PreciseLocationPromptState(need, memory) {
        when (need) {
            PreciseLocationNeed.ASK, PreciseLocationNeed.UPGRADE -> {
                memory.recordAsk()
                dialog.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            }
            PreciseLocationNeed.OPEN_SETTINGS ->
                settings.launch(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
            PreciseLocationNeed.NONE -> Unit
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
