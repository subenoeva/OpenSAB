package com.opensab.app.di

import com.opensab.app.ble.GattTransportFactory
import com.opensab.sab.session.ble.GattTransport
import com.opensab.sab.session.ble.MockGattTransport
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class LinkOpenerWiringTest {

    private class Factory : GattTransportFactory {
        val calls = mutableListOf<String>()
        var onLinked: (() -> Unit)? = null
        val transport = MockGattTransport()

        override suspend fun connect(macAddress: String): Result<GattTransport> {
            calls += "connect $macAddress"
            return Result.success(transport)
        }

        override suspend fun reconnect(macAddress: String, window: Duration, onLinked: () -> Unit): Result<GattTransport> {
            calls += "reconnect $macAddress $window"
            this.onLinked = onLinked
            return Result.success(transport)
        }
    }

    @Test
    fun reopeningAsksTheFactoryToWait() = runTest {
        val factory = Factory()
        val opener = SessionModule.provideLinkOpener(factory)
        val onLinked = {}

        assertSame(factory.transport, opener.open(MAC).getOrThrow())
        assertSame(factory.transport, opener.reopen(MAC, 30.seconds, onLinked).getOrThrow())

        assertEquals(listOf("connect $MAC", "reconnect $MAC 30s"), factory.calls)
        assertSame(onLinked, factory.onLinked)
    }

    private companion object {
        const val MAC = "02:00:00:00:00:AB"
    }
}
