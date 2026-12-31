package com.opensab.app.e2e

import com.opensab.domain.settings.SabModeWelcome
import com.opensab.sab.protocol.projection.ActiveIndicator
import com.opensab.sab.protocol.projection.BodyType
import com.opensab.sab.protocol.projection.CommandId
import com.opensab.sab.protocol.projection.ReceiptStatus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** What a motorcycle gets while it is asked for its screen, with the settings of a new installation. */
@OptIn(ExperimentalCoroutinesApi::class)
class WelcomeE2eTest {

    /** The status bar aside, which has its own clock. */
    private fun BtuSimulator.screenCommands(): List<Int> =
        frames.map { it.commandId }.filter { it != CommandId.ACTIVE_INDICATORS_CONTROL.value }

    private suspend fun TestScope.connected(
        btu: BtuSimulator = BtuSimulator(),
        online: Boolean = true,
        welcome: SabModeWelcome? = null
    ): SessionHarness {
        val harness = SessionHarness(backgroundScope, btu = btu)
        welcome?.let { chosen -> harness.settings.set { it.copy(sabModeWelcome = chosen) } }
        harness.online.value = online
        harness.connect().getOrThrow()
        runCurrent()
        return harness
    }

    private fun TestScope.pass(time: Duration) {
        advanceTimeBy(time)
        runCurrent()
    }

    @Test
    fun aSilentClusterIsGreetedByDefault() = runTest {
        val harness = connected()

        pass(4_999.milliseconds)
        assertEquals(listOf(REQUEST), harness.btu.screenCommands())
        pass(1.milliseconds)
        assertEquals(listOf(REQUEST, PAGE, REQUEST), harness.btu.screenCommands())
        val welcome = harness.btu.baseFrames().single()
        assertEquals(BodyType.MENU.value, welcome.bodyType)
        val text = welcome.payload.toString(Charsets.UTF_8)
        assertTrue(text, "OpenSAB" in text && "Connecting" in text)

        pass(120.seconds)
        assertEquals(listOf(REQUEST, PAGE, REQUEST), harness.btu.screenCommands())
    }

    @Test
    fun aLateGrantAfterTheWelcomeShowsTheMenu() = runTest {
        val harness = connected()
        pass(5_500.milliseconds)

        harness.handOverScreen()
        runCurrent()

        assertEquals(listOf(REQUEST, PAGE, REQUEST, PAGE), harness.btu.screenCommands())
        val menu = harness.btu.baseFrames().last().payload.toString(Charsets.UTF_8)
        assertTrue(menu, "Connecting" !in menu)
        assertEquals("RootMenu", harness.engine.stack.peek()?.name)
    }

    /** `0536` with every capability: whatever the network, it gets the bytes it always got. */
    @Test
    fun aQuickGrantIsWrittenAsBefore() {
        for (grantAfter in listOf(800.milliseconds, 4_900.milliseconds)) {
            val before = openingWith(SabModeWelcome.OFF, online = true, grantAfter)
            assertEquals(listOf(REQUEST, PAGE), before.map { it.first().toInt() })
            for (online in listOf(true, false)) {
                assertEquals("$grantAfter, online=$online", before, openingWith(null, online, grantAfter))
            }
        }
    }

    /** Every byte up to the first page, the status bar included. Nothing but the request comes before the grant. */
    private fun openingWith(welcome: SabModeWelcome?, online: Boolean, grantAfter: Duration): List<List<Byte>> {
        lateinit var opening: List<List<Byte>>
        runTest {
            val harness = connected(online = online, welcome = welcome)
            pass(grantAfter)
            assertEquals(listOf(REQUEST), harness.btu.frames.map { it.commandId })
            harness.handOverScreen()
            runCurrent()
            opening = harness.btu.frames.map { it.payload.toList() }
        }
        return opening
    }

    @Test
    fun aSilentClusterWithoutANetworkIsGreetedTheSameWay() = runTest {
        val harness = connected(online = false)

        pass(5.seconds)
        assertEquals(listOf(REQUEST, PAGE, REQUEST), harness.btu.screenCommands())
        pass(7_999.milliseconds)
        assertTrue(harness.btu.indicatorMasks.none { it != 0 })
        pass(1.milliseconds)
        assertEquals(ActiveIndicator.NO_NETWORK.bit, harness.btu.indicatorMasks.last())
        assertEquals(listOf(REQUEST, PAGE, REQUEST), harness.btu.screenCommands())
    }

    @Test
    fun aClusterWithoutPagesIsAskedTwiceAndNotGreeted() = runTest {
        val harness = connected(BtuSimulator(profile = BtuProfile(displayCapability = byteArrayOf(0x01))))

        pass(4_999.milliseconds)
        assertEquals(listOf(REQUEST), harness.btu.screenCommands())
        pass(1.milliseconds)
        assertEquals(listOf(REQUEST, REQUEST), harness.btu.screenCommands())
        pass(120.seconds)
        assertEquals(listOf(REQUEST, REQUEST), harness.btu.screenCommands())
    }

    @Test
    fun aRefusedWelcomeStillAsks() = runTest {
        val btu = BtuSimulator()
        btu.receiptStatusFor = { if (it.commandId == PAGE) 0x0C else ReceiptStatus.SUCCESS.code }
        val harness = connected(btu)

        pass(5.seconds)
        assertEquals(listOf(REQUEST, PAGE, REQUEST), harness.btu.screenCommands())
    }

    @Test
    fun returningToTheNativeScreenGreetsNobody() = runTest {
        val harness = connected()
        pass(800.milliseconds)
        harness.handOverScreen()
        runCurrent()
        harness.btu.returnToHuMode()
        runCurrent()
        val written = harness.btu.screenCommands()

        pass(120.seconds)

        assertEquals(written, harness.btu.screenCommands())
    }

    private companion object {
        val PAGE = CommandId.MYSTERY_BOX.value
        val REQUEST = CommandId.REQUEST_SAB_MODE.value
    }
}
