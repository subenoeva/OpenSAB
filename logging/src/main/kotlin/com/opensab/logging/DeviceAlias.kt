package com.opensab.logging

import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * What a log line calls a Bluetooth device. Its address identifies the rider's motorcycle for good
 * and the journal is a file riders share, so the address itself is never logged: a log needs to tell
 * two devices apart, not to know which ones they are.
 *
 * An alias lasts as long as the process and is never stored, so two journals cannot be matched by it.
 */
object DeviceAlias {

    private val aliases = ConcurrentHashMap<String, String>()

    /** `device#1` for the first address asked about, `device#2` for the next; the case is ignored. */
    fun of(address: String?): String {
        if (address == null) return "unknown device"
        val key = address.uppercase(Locale.ROOT)
        return aliases[key] ?: synchronized(aliases) {
            aliases.getOrPut(key) { "device#${aliases.size + 1}" }
        }
    }
}
