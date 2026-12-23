package com.opensab.app.source.garage

import com.opensab.cluster.garage.GarageAdmission
import com.opensab.cluster.garage.GarageExecutionGate
import com.opensab.cluster.garage.GarageRoute
import com.opensab.cluster.garage.garageGate
import com.opensab.domain.garage.GarageAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The gate frees its place when the client ends, so the client may not end before its call does.
 * OkHttp cancels in its own time: here every call stays inside an interceptor until it is released.
 */
class GarageGateWithRealClientTest {

    private val door = GarageAction(id = "door", name = "Door", url = "https://door.example/hook")
    private val calls = AtomicInteger()
    private val entered = CountDownLatch(1)
    private val release = CountDownLatch(1)
    private val http = OkHttpClient.Builder().addInterceptor { chain ->
        calls.incrementAndGet()
        entered.countDown()
        release.await(10, TimeUnit.SECONDS)
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
            .code(200).message("OK").body("".toResponseBody()).build()
    }.build()
    private val gate = garageGate(webhookClient = OkHttpGarageWebhookClient(http))
    private val sessions = mutableListOf<CoroutineScope>()

    @After
    fun tearDown() {
        release.countDown()
        sessions.forEach { it.cancel() }
        http.dispatcher.executorService.shutdown()
    }

    private fun newSession() = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1)).also { sessions += it }

    private fun GarageExecutionGate.confirm(route: GarageRoute) = submit(requireNotNull(present(route, door)))

    private fun assertHeldUntilTheCallEnds() = runBlocking {
        val next = requireNotNull(gate.present(GarageRoute.MENU, door))
        delay(300) // Long enough for the cancelled coroutine to have ended if it were going to.
        assertEquals(GarageAdmission.BUSY, gate.submit(next))
        assertEquals(1, calls.get())

        release.countDown()
        withTimeout(5_000) { while (gate.submit(next) != GarageAdmission.ACCEPTED) delay(5) }
        withTimeout(5_000) { while (calls.get() < 2) delay(5) }
    }

    @Test
    fun aDismissedPromptKeepsItsPlaceUntilTheCallHasEnded() {
        gate.open(newSession())
        assertEquals(GarageAdmission.ACCEPTED, gate.confirm(GarageRoute.PROMPT))
        assertTrue(entered.await(5, TimeUnit.SECONDS))

        gate.dismiss(GarageRoute.PROMPT)

        assertHeldUntilTheCallEnds()
    }

    @Test
    fun aReplacedSessionEndsAtOnceAndItsCallKeepsItsPlace() {
        val session = newSession()
        gate.open(session)
        assertEquals(GarageAdmission.ACCEPTED, gate.confirm(GarageRoute.PROMPT))
        assertTrue(entered.await(5, TimeUnit.SECONDS))

        gate.close()
        runBlocking { withTimeout(2_000) { session.coroutineContext.job.cancelAndJoin() } }
        gate.open(newSession())

        assertHeldUntilTheCallEnds()
    }
}
