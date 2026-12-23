package com.opensab.sab.protocol.projection

import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/**
 * Thread-safe monotonic RequestId generator for correlating projection frames with Receipts.
 * Wraps around safely within 1..255.
 */
@OptIn(ExperimentalAtomicApi::class)
class RequestIdGenerator(initialValue: Int = 1) {

    private val counter = AtomicInt(initialValue)

    fun nextId(): Int {
        while (true) {
            val current = counter.load()
            val next = if (current >= 255) 1 else current + 1
            if (counter.compareAndSet(current, next)) return current
        }
    }

    fun reset() {
        counter.store(1)
    }
}
