package com.opensab.sab.protocol.input

internal expect fun eventEpochMillis(): Long

/** Use the same monotonic clock as the host's render timestamps. */
internal expect fun eventNanos(): Long
