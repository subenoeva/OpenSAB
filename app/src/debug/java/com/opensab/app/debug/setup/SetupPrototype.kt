package com.opensab.app.debug.setup

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import com.opensab.app.ui.common.AlertDialog
import com.opensab.app.ui.permissions.PermissionId
import com.opensab.app.ui.preview.PreviewMockData
import com.opensab.domain.safety.CrashAlertSettings
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.InboundMessageMode
import com.opensab.domain.settings.RidingProfile
import com.opensab.domain.settings.VoiceVerbosity

/**
 * The initial assistant as a prototype to look at and walk through: it lives in memory, saves
 * nothing and asks Android for nothing. The permission dialog is a stand-in that says so.
 */
class SetupPrototype : ViewModel() {
    internal var state by mutableStateOf<SetupState?>(null)
    internal var asking by mutableStateOf<SetupAsk?>(null)

    /** [page] opens it there, for a capture; null starts at the welcome. */
    fun start(isUpdate: Boolean, page: Int) {
        if (state != null) return
        state = (if (isUpdate) SetupState.start(CUSTOMIZED, HELD, SDK) else SetupState.start(AppSettings(), emptySet(), SDK)).copy(page = page)
    }

    private companion object {
        const val SDK = 36
        val HELD = PermissionId.entries.toSet() - PermissionId.DRAW_OVERLAYS - PermissionId.CONTACTS
        val CUSTOMIZED = AppSettings(
            permissionsIntroSeen = true,
            ridingProfile = RidingProfile.MOUNT,
            favoriteMediaPackage = "com.spotify.music",
            autoResumeMusicOnConnect = true,
            inboundMessageMode = InboundMessageMode.READ_DIRECTLY,
            voiceVerbosity = VoiceVerbosity.STANDARD,
            safety = CrashAlertSettings(enabled = true, emergencyContactName = "Marta", emergencyContactPhone = "600 000 000"),
        )
    }
}

@Composable
internal fun SetupPrototypeHost(prototype: SetupPrototype, isUpdate: Boolean, onClose: () -> Unit) {
    val state = prototype.state ?: return
    val context = LocalContext.current
    fun move(change: SetupState.() -> SetupState) {
        prototype.state = prototype.state?.change()
    }
    fun say(what: String) = Toast.makeText(context, "Prototipo: $what", Toast.LENGTH_SHORT).show()
    BackHandler(enabled = state.page > 0) { move { back() } }
    SetupScreen(
        state = state,
        isUpdate = isUpdate,
        players = PreviewMockData.sampleMediaApps,
        actions = SetupActions(
            onEdit = { change -> move { edit(change) } },
            onProfile = { profile -> move { choose(profile) } },
            onVoice = { voice -> move { choose(voice) } },
            onNext = { move { next() } },
            onBack = { move { back() } },
            onOpen = { step -> move { open(step) } },
            onAsk = { prototype.asking = it },
            onPause = {
                say("al volver seguiría en este paso")
                onClose()
            },
            onDone = {
                say("no volvería a salir solo; se abre desde Ajustes")
                onClose()
            },
            onAllPermissions = { say("abriría la pantalla de permisos") },
        ),
    )
    prototype.asking?.let { ask ->
        fun answer(isGranted: Boolean) {
            prototype.asking = null
            move { answer(ask, isGranted) }
        }
        AlertDialog(
            onDismissRequest = { answer(false) },
            title = { Text("Prototipo") },
            text = { Text("Aquí Android pediría: ${ask.systemName}.") },
            confirmButton = { Button(onClick = { answer(true) }) { Text("Conceder") } },
            dismissButton = { TextButton(onClick = { answer(false) }) { Text("Negar") } },
        )
    }
}
