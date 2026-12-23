package com.opensab.sab.protocol.input

internal actual fun eventEpochMillis(): Long = System.currentTimeMillis()

internal actual fun eventNanos(): Long = System.nanoTime()
