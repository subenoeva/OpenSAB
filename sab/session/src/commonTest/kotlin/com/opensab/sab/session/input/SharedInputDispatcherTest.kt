package com.opensab.sab.session.input

import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.input.DashboardMode
import com.opensab.sab.protocol.input.HandlebarEvent
import com.opensab.sab.session.ble.BleConnectionState
import com.opensab.sab.session.ble.GattId
import com.opensab.sab.session.ble.GattIds
import com.opensab.sab.session.ble.GattTransport
import com.opensab.sab.session.projection.DefaultControlPointGateway
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TestTimeSource

@OptIn(ExperimentalCoroutinesApi::class)
class SharedInputDispatcherTest {
    private class Link : GattTransport {
        override val negotiatedMtu = 247
        override val connectionState = MutableStateFlow<BleConnectionState>(BleConnectionState.Connected(negotiatedMtu))
        override suspend fun requestMtu(mtu: Int): Result<Int> = error("Unexpected MTU request")
        override suspend fun disconnect() = Unit
        override suspend fun readCharacteristic(serviceUuid: GattId, characteristicUuid: GattId): Result<ByteArray> =
            error("Unexpected read")

        val modes = Channel<ByteArray>(Channel.UNLIMITED)
        private val receipts = Channel<ByteArray>(Channel.UNLIMITED)

        override fun observeNotifications(
            serviceUuid: GattId, characteristicUuid: GattId, onSubscriptionArmed: (suspend () -> Unit)?
        ) = flow {
            check(serviceUuid == GattIds.SERVICE_DATA_COMM)
            val source = when (characteristicUuid) {
                GattIds.CHAR_FUNCTION_NOTIFICATION -> modes
                GattIds.CHAR_DATA_COMM_CONTROL_POINT -> receipts
                else -> error("Unexpected channel")
            }
            onSubscriptionArmed?.invoke()
            for (event in source) emit(event)
        }

        override suspend fun writeCharacteristic(
            serviceUuid: GattId, characteristicUuid: GattId, payload: ByteArray, withResponse: Boolean
        ): Result<ByteArray> {
            check(serviceUuid == GattIds.SERVICE_DATA_COMM && characteristicUuid == GattIds.CHAR_DATA_COMM_CONTROL_POINT)
            assertFalse(withResponse)
            assertContentEquals(byteArrayOf(10, 3), payload)
            receipts.send(byteArrayOf(10, 3, 1))
            return Result.success(payload)
        }
    }

    @Test
    fun repeatedNotificationsRemainOrderedAcrossGrantLossAndReentry() = runTest {
        val link = Link()
        val gateway = DefaultControlPointGateway()
        val dispatcher = DefaultInputDispatcher(gateway)
        val seen = mutableListOf<DashboardMode>()
        dispatcher.startListening(link, backgroundScope)
        backgroundScope.launch {
            dispatcher.events.collect { event ->
                if (event is HandlebarEvent.ModeChanged) seen.add(event.mode)
            }
        }
        runCurrent()
        for (code in listOf(9, 10, 10, 9)) link.modes.send(byteArrayOf(code.toByte()))
        runCurrent()
        assertEquals(
            listOf(DashboardMode.SAB_MODE, DashboardMode.HU_MODE, DashboardMode.HU_MODE, DashboardMode.SAB_MODE),
            seen
        )
        assertEquals(ScreenHold(ScreenGrant.CONFIRMED, losses = 1), dispatcher.screenHold.value)
        dispatcher.stopListening()
        gateway.stop()
    }

    @Test
    fun aLateHuKeepsTheScreenOfARecoveredSession() = runTest {
        val seen = mutableListOf<DashboardMode>()
        val dispatcher = lateHu(seen) { link -> startListening(link, backgroundScope, recovering = true) }

        assertEquals(ScreenGrant.CONFIRMED, dispatcher.screenGrant.value)
        assertEquals(ScreenHold(ScreenGrant.CONFIRMED), dispatcher.screenHold.value)
        assertEquals(DashboardMode.SAB_MODE, dispatcher.currentMode.value)
        assertEquals(listOf(DashboardMode.SAB_MODE), seen)
    }

    @Test
    fun anOrdinarySessionObeysAHuAtOnce() = runTest {
        val seen = mutableListOf<DashboardMode>()
        val dispatcher = lateHu(seen) { link -> startListening(link, backgroundScope) }

        assertEquals(ScreenHold(ScreenGrant.NONE, losses = 1), dispatcher.screenHold.value)
        assertEquals(DashboardMode.HU_MODE, dispatcher.currentMode.value)
        assertEquals(listOf(DashboardMode.SAB_MODE, DashboardMode.HU_MODE), seen)
    }

    /** 0x09, and 0x0A 200 ms later, on a dispatcher that [listen] has started. */
    private suspend fun TestScope.lateHu(
        seen: MutableList<DashboardMode>,
        listen: suspend DefaultInputDispatcher.(Link) -> Unit
    ): DefaultInputDispatcher {
        val time = TestTimeSource()
        val link = Link()
        val dispatcher = DefaultInputDispatcher(DefaultControlPointGateway(), time)
        backgroundScope.launch {
            dispatcher.events.collect { if (it is HandlebarEvent.ModeChanged) seen += it.mode }
        }
        dispatcher.listen(link)
        link.modes.send(byteArrayOf(9))
        runCurrent()
        time += 200.milliseconds
        link.modes.send(byteArrayOf(10))
        runCurrent()
        return dispatcher
    }

    @Test
    fun receiptDoesNotGrantAndOnlyALiveGrantAllowsMirrorPresses() = runTest {
        val link = Link()
        val gateway = DefaultControlPointGateway()
        val dispatcher = DefaultInputDispatcher(gateway)
        suspend fun press() = dispatcher.injectMirrorPress(FunctionId.NEXT, renderToken = 1, pressedAt = 1)

        dispatcher.startListening(link, backgroundScope)
        dispatcher.requestSabMode(link, 3).getOrThrow()
        assertEquals(DashboardMode.HU_MODE, dispatcher.currentMode.value)
        assertFalse(dispatcher.hasGrantedThisSession)
        assertTrue(press().isFailure)

        link.modes.send(byteArrayOf(9))
        runCurrent()
        assertEquals(ScreenHold(ScreenGrant.CONFIRMED), dispatcher.screenHold.value)
        assertTrue(press().isSuccess)

        link.modes.send(byteArrayOf(10))
        runCurrent()
        assertEquals(ScreenHold(ScreenGrant.NONE, losses = 1), dispatcher.screenHold.value)
        assertTrue(press().isFailure)
        assertFalse(dispatcher.assumeSabMode())

        dispatcher.stopListening()
        gateway.stop()
        assertFalse(dispatcher.hasGrantedThisSession)
        dispatcher.startListening(Link(), backgroundScope)
        link.modes.send(byteArrayOf(9))
        runCurrent()
        assertEquals(ScreenGrant.NONE, dispatcher.screenGrant.value)
        dispatcher.stopListening()
        gateway.stop()
    }
}
