package com.opensab.app.debug.setup

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Directions
import androidx.compose.material.icons.filled.HealthAndSafety
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Route
import androidx.compose.ui.graphics.vector.ImageVector

/** The words of the prototype, in Spanish only: they become resources if the assistant goes ahead. */
internal val SetupStep.icon: ImageVector
    get() = when (this) {
        SetupStep.CONNECTION -> Icons.Default.Bluetooth
        SetupStep.PHONE -> Icons.Default.PhoneAndroid
        SetupStep.MUSIC -> Icons.Default.MusicNote
        SetupStep.NAVIGATION -> Icons.Default.Directions
        SetupStep.CALLS -> Icons.Default.Call
        SetupStep.RIDES -> Icons.Default.Route
        SetupStep.CRASH -> Icons.Default.HealthAndSafety
    }

internal val SetupStep.shortName: String
    get() = when (this) {
        SetupStep.CONNECTION -> "Conexión"
        SetupStep.PHONE -> "El móvil"
        SetupStep.MUSIC -> "Música"
        SetupStep.NAVIGATION -> "Navegación"
        SetupStep.CALLS -> "Llamadas y mensajes"
        SetupStep.RIDES -> "Rutas y tiempo"
        SetupStep.CRASH -> "Caídas"
    }

internal val SetupStep.question: String
    get() = when (this) {
        SetupStep.CONNECTION -> "Del móvil al cuadro"
        SetupStep.PHONE -> "¿Dónde llevas el móvil?"
        SetupStep.MUSIC -> "¿Qué suena en la moto?"
        SetupStep.NAVIGATION -> "¿Con qué app te guías?"
        SetupStep.CALLS -> "¿Qué te interrumpe en marcha?"
        SetupStep.RIDES -> "Tus rutas y el tiempo"
        SetupStep.CRASH -> "¿Avisamos a alguien si te caes?"
    }

internal val SetupStep.explanation: String?
    get() = when (this) {
        SetupStep.CONNECTION -> "OpenSAB llega a la moto por Bluetooth"
        SetupStep.PHONE -> "Cambia la pantalla del móvil y cuánto te habla"
        SetupStep.MUSIC -> null
        SetupStep.NAVIGATION -> "La que se abre al pedir una ruta por voz"
        SetupStep.CALLS -> null
        SetupStep.RIDES -> "Con la ubicación, cada salida queda en tu diario y la previsión llega al cuadro"
        SetupStep.CRASH -> "Tras un golpe fuerte empieza una cuenta atrás. Si no la paras, sale un SMS a tu contacto."
    }

internal val SetupAsk.title: String
    get() = when (this) {
        SetupAsk.BLUETOOTH -> "Bluetooth"
        SetupAsk.STATUS -> "Aviso de conexión"
        SetupAsk.BATTERY -> "Seguir conectado"
        SetupAsk.MUSIC_ACCESS, SetupAsk.CALLS_ACCESS -> "Leer notificaciones"
        SetupAsk.MUSIC_START -> "Abrir el reproductor"
        SetupAsk.CALLING -> "Llamar por el nombre"
        SetupAsk.DICTATION -> "Dictar"
        SetupAsk.RIDES -> "Ubicación precisa"
        SetupAsk.SOS -> "Mandar el SMS"
        SetupAsk.SOS_PLACE -> "Decir dónde estás"
    }

internal val SetupAsk.reason: String
    get() = when (this) {
        SetupAsk.BLUETOOTH -> "Para encontrar la moto y conectarse"
        SetupAsk.STATUS -> "Te dice en el móvil que la moto sigue conectada"
        SetupAsk.BATTERY -> "Que Android no corte la conexión con la pantalla apagada"
        SetupAsk.MUSIC_ACCESS -> "De ahí salen la canción, las llamadas, los mensajes y las rutas"
        SetupAsk.CALLS_ACCESS -> "De ahí salen las llamadas y los mensajes"
        SetupAsk.MUSIC_START -> "También con el móvil bloqueado"
        SetupAsk.CALLING -> "Busca en tus contactos y marca"
        SetupAsk.DICTATION -> "Mensajes y destinos, sin tocar el móvil"
        SetupAsk.RIDES -> "El recorrido se graba en este móvil"
        SetupAsk.SOS -> "Sin esto no se avisa a nadie"
        SetupAsk.SOS_PLACE -> "Pone tu ubicación en el SMS"
    }

/** What the button does, said by itself: a screen reader may land on it without the row. */
internal val SetupAsk.action: String
    get() = when (this) {
        SetupAsk.BLUETOOTH -> "Permitir Bluetooth"
        SetupAsk.STATUS -> "Permitir avisos"
        SetupAsk.BATTERY -> "Quitar límite"
        SetupAsk.MUSIC_ACCESS, SetupAsk.CALLS_ACCESS -> "Permitir lectura"
        SetupAsk.MUSIC_START -> "Permitir abrirlo"
        SetupAsk.CALLING -> "Permitir contactos"
        SetupAsk.DICTATION -> "Permitir micrófono"
        SetupAsk.RIDES, SetupAsk.SOS_PLACE -> "Permitir ubicación"
        SetupAsk.SOS -> "Permitir SMS"
    }

/** What is lost while it stays refused: the line of the step and of the summary. */
internal val SetupAsk.cost: String
    get() = when (this) {
        SetupAsk.BLUETOOTH -> "Sin Bluetooth no hay conexión con la moto"
        SetupAsk.STATUS -> "Conecta igual, pero sin aviso en el móvil"
        SetupAsk.BATTERY -> "Android puede cortar la conexión en el bolsillo"
        SetupAsk.MUSIC_ACCESS, SetupAsk.CALLS_ACCESS -> "No llegan la canción, las llamadas ni los mensajes"
        SetupAsk.MUSIC_START -> "La música puede no arrancar con el móvil bloqueado"
        SetupAsk.CALLING -> "No podrás llamar por el nombre"
        SetupAsk.DICTATION -> "No podrás dictar mensajes ni destinos"
        SetupAsk.RIDES -> "Sin diario ni previsión"
        SetupAsk.SOS -> "Si te caes, no se avisa a nadie"
        SetupAsk.SOS_PLACE -> "El SMS saldría sin decir dónde estás"
    }

/** What Android calls it, for the stand-in of its dialog. */
internal val SetupAsk.systemName: String
    get() = when (this) {
        SetupAsk.BLUETOOTH -> "Bluetooth"
        SetupAsk.STATUS -> "notificaciones"
        SetupAsk.BATTERY -> "batería sin restricciones"
        SetupAsk.MUSIC_ACCESS, SetupAsk.CALLS_ACCESS -> "acceso a notificaciones"
        SetupAsk.MUSIC_START -> "mostrar sobre otras apps"
        SetupAsk.CALLING -> "contactos y teléfono"
        SetupAsk.DICTATION -> "micrófono"
        SetupAsk.RIDES, SetupAsk.SOS_PLACE -> "ubicación precisa"
        SetupAsk.SOS -> "enviar SMS"
    }
