package com.opensab.app.debug.setup

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Directions
import androidx.compose.material.icons.filled.HealthAndSafety
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.ui.graphics.vector.ImageVector

/** The words of the prototype, in Spanish only: they become resources if the assistant goes ahead. */
internal val SetupStep.icon: ImageVector
    get() = when (this) {
        SetupStep.CONNECTION -> Icons.Default.Bluetooth
        SetupStep.PHONE -> Icons.Default.PhoneAndroid
        SetupStep.MUSIC -> Icons.Default.MusicNote
        SetupStep.NAVIGATION -> Icons.Default.Directions
        SetupStep.CALLS -> Icons.Default.Call
        SetupStep.CRASH -> Icons.Default.HealthAndSafety
    }

internal val SetupStep.shortName: String
    get() = when (this) {
        SetupStep.CONNECTION -> "Conexión"
        SetupStep.PHONE -> "Cómo llevas el móvil"
        SetupStep.MUSIC -> "Música"
        SetupStep.NAVIGATION -> "Navegación"
        SetupStep.CALLS -> "Llamadas, mensajes y voz"
        SetupStep.CRASH -> "Detección de caídas"
    }

internal val SetupStep.question: String
    get() = when (this) {
        SetupStep.CONNECTION -> "Primero, la moto"
        SetupStep.PHONE -> "¿Cómo llevas el móvil?"
        SetupStep.MUSIC -> "¿Qué música suena en la moto?"
        SetupStep.NAVIGATION -> "¿Con qué app te guías?"
        SetupStep.CALLS -> "¿Qué te llega al cuadro?"
        SetupStep.CRASH -> "¿Avisamos a alguien si te caes?"
    }

internal val SetupStep.explanation: String
    get() = when (this) {
        SetupStep.CONNECTION -> "OpenSAB habla con el cuadro por Bluetooth. Sin él no hay conexión, y el resto no tiene dónde verse."
        SetupStep.PHONE -> "Según lo lleves, OpenSAB propone si la pantalla se queda encendida y cuánto habla."
        SetupStep.MUSIC -> "Se maneja desde el manillar y se ve en el cuadro."
        SetupStep.NAVIGATION -> "Es la app que se abre cuando pides una ruta por voz desde el manillar."
        SetupStep.CALLS -> "Elige qué te interrumpe en marcha y cuánto te habla OpenSAB."
        SetupStep.CRASH -> "Tras un impacto fuerte empieza una cuenta atrás que puedes cancelar. Si no la cancelas, " +
            "OpenSAB manda un SMS a tu contacto. Solo funciona si tú la enciendes."
    }

internal val SetupAsk.title: String
    get() = when (this) {
        SetupAsk.BLUETOOTH -> "Permitir y encender el Bluetooth"
        SetupAsk.STATUS -> "Mostrar el aviso de conexión"
        SetupAsk.BATTERY -> "Seguir conectado en segundo plano"
        SetupAsk.MUSIC_ACCESS -> "Ver qué está sonando"
        SetupAsk.MUSIC_START -> "Arrancar el reproductor con el móvil bloqueado"
        SetupAsk.CALLS_ACCESS -> "Llevar llamadas y mensajes al cuadro"
        SetupAsk.CALLING -> "Llamar por el nombre"
        SetupAsk.DICTATION -> "Dictar desde el manillar"
        SetupAsk.SOS -> "Enviar el SMS de aviso"
        SetupAsk.SOS_PLACE -> "Decir dónde estás en el SMS"
    }

internal val SetupAsk.reason: String
    get() = when (this) {
        SetupAsk.BLUETOOTH -> "Para encontrar la moto y conectarse a ella."
        SetupAsk.STATUS -> "Para ver en la barra de estado que la moto sigue conectada y volver a la app."
        SetupAsk.BATTERY -> "Para que Android no corte la conexión ni la autoconexión con la pantalla apagada."
        SetupAsk.MUSIC_ACCESS -> "Android lo llama «acceso a notificaciones». Sirve también para las llamadas, los mensajes y las indicaciones de ruta."
        SetupAsk.MUSIC_START -> "Android lo llama «mostrar sobre otras apps»."
        SetupAsk.CALLS_ACCESS -> "Android lo llama «acceso a notificaciones»."
        SetupAsk.CALLING -> "Contactos y teléfono: para buscar a quien nombras y marcar."
        SetupAsk.DICTATION -> "Micrófono: para responder mensajes y pedir rutas por voz."
        SetupAsk.SOS -> "Sin este permiso no se avisaría a nadie."
        SetupAsk.SOS_PLACE -> "Ubicación precisa: para que el SMS lleve el sitio de la caída."
    }

/** What is lost while it stays refused: the line of the step and of the summary. */
internal val SetupAsk.cost: String
    get() = when (this) {
        SetupAsk.BLUETOOTH -> "No se puede conectar con la moto."
        SetupAsk.STATUS -> "La conexión funciona, pero sin aviso en la barra de estado."
        SetupAsk.BATTERY -> "Android puede cortar la conexión con la pantalla apagada."
        SetupAsk.MUSIC_ACCESS, SetupAsk.CALLS_ACCESS -> "No llegan al cuadro la música, las llamadas, los mensajes ni las rutas."
        SetupAsk.MUSIC_START -> "La música puede no arrancar con el móvil bloqueado."
        SetupAsk.CALLING -> "No puedes llamar a un contacto desde el manillar."
        SetupAsk.DICTATION -> "No puedes dictar mensajes ni destinos."
        SetupAsk.SOS -> "La detección de caídas no avisaría a nadie."
        SetupAsk.SOS_PLACE -> "El SMS de caída saldría sin decir dónde estás."
    }

internal val SetupAsk.shortName: String
    get() = when (this) {
        SetupAsk.BLUETOOTH -> "Bluetooth"
        SetupAsk.STATUS -> "Notificaciones"
        SetupAsk.BATTERY -> "Batería sin restricciones"
        SetupAsk.MUSIC_ACCESS, SetupAsk.CALLS_ACCESS -> "Acceso a notificaciones"
        SetupAsk.MUSIC_START -> "Mostrar sobre otras apps"
        SetupAsk.CALLING -> "Contactos y llamadas"
        SetupAsk.DICTATION -> "Micrófono"
        SetupAsk.SOS -> "Enviar SMS"
        SetupAsk.SOS_PLACE -> "Ubicación precisa"
    }
