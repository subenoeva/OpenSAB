package com.opensab.sab.protocol.input

import kotlin.time.Clock
import kotlin.time.TimeSource

internal actual fun eventEpochMillis(): Long = Clock.System.now().toEpochMilliseconds()

private val origin = TimeSource.Monotonic.markNow()

internal actual fun eventNanos(): Long = origin.elapsedNow().inWholeNanoseconds
