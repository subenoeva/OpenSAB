package com.opensab.app.source.garage

import com.opensab.domain.garage.GarageAction
import com.opensab.domain.garage.GarageFailureReason
import com.opensab.domain.garage.GarageHttpMethod
import com.opensab.domain.garage.GarageTriggerResult
import com.opensab.domain.garage.GarageWebhookClient
import com.opensab.logging.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.io.InterruptedIOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.ProtocolException
import java.net.Proxy
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLException

/**
 * [GarageWebhookClient] backed by OkHttp.
 *
 * Allows `https` to any host but cleartext `http` only to local-network hosts (loopback, private
 * and link-local ranges, `.local`/`.lan`/`.home`/`.internal`/`.home.arpa` names and single-label
 * names). Cleartext routes use direct connections and require every resolved address to be local.
 * Redirects are disabled for both schemes, and a request is written at most once per trigger: a
 * webhook may toggle a door, so a lost answer is reported as [GarageFailureReason.ANSWER_LOST]
 * instead of being resent.
 * Without [LocalNetworkAccess] a local destination is refused before anything is sent; Android would
 * otherwise let it run into a timeout.
 * Attaches optional `Authorization: Bearer <token>` headers without ever logging the token,
 * cancels the in-flight HTTP call if the caller coroutine is cancelled and waits for it to end, and
 * enforces bounded timeouts so a stalled LAN endpoint never holds the next request up for long.
 */
class OkHttpGarageWebhookClient(
    client: OkHttpClient = defaultClient(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val localNetwork: LocalNetworkAccess = LocalNetworkAccess { true },
) : GarageWebhookClient {

    private val client: OkHttpClient = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .addNetworkInterceptor(SendOnceInterceptor)
        .dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> =
                client.dns.lookup(hostname).also(::requireReachable)
        })
        .build()

    private val cleartextClient: OkHttpClient = this.client.newBuilder()
        .proxy(Proxy.NO_PROXY)
        .dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                val localAddresses = client.dns.lookup(hostname).filter(::isLocalNetworkAddress)
                if (localAddresses.isEmpty()) {
                    throw RefusedException(GarageFailureReason.CLEARTEXT_NOT_LOCAL)
                }
                requireReachable(localAddresses)
                return localAddresses
            }
        })
        .build()

    /** A public-looking name can still resolve to the rider's own network. */
    private fun requireReachable(addresses: List<InetAddress>) {
        val allLocal = addresses.isNotEmpty() &&
            addresses.all { isLocalNetworkAddress(it) && !it.isLoopbackAddress }
        if (allLocal && !localNetwork.isAllowed()) {
            throw RefusedException(GarageFailureReason.LOCAL_NETWORK_DENIED)
        }
    }

    override suspend fun trigger(action: GarageAction, bearerToken: String?): GarageTriggerResult =
        withContext(ioDispatcher) {
            val parsedUrl = action.url.trim().toHttpUrlOrNull()
            if (parsedUrl == null || parsedUrl.scheme !in ALLOWED_SCHEMES) {
                return@withContext GarageTriggerResult.Failure(GarageFailureReason.INVALID_URL)
            }
            if (parsedUrl.scheme == "http" && !isLocalNetworkHost(parsedUrl.host)) {
                Log.w("Garage action id=%s refused: cleartext HTTP to a non-local host", action.id)
                return@withContext GarageTriggerResult.Failure(GarageFailureReason.CLEARTEXT_NOT_LOCAL)
            }
            if (needsLocalNetworkAccess(parsedUrl.host) && !localNetwork.isAllowed()) {
                Log.w("Garage action id=%s refused: local network access not granted", action.id)
                return@withContext GarageTriggerResult.Failure(GarageFailureReason.LOCAL_NETWORK_DENIED)
            }

            val builder = Request.Builder().url(parsedUrl).tag(SentMarker::class.java, SentMarker())
            val token = bearerToken?.trim().orEmpty()
            if (token.isNotEmpty()) {
                if (!isValidHeaderToken(token)) {
                    Log.w("Garage action id=%s has invalid bearer token characters", action.id)
                    return@withContext GarageTriggerResult.Failure(GarageFailureReason.INVALID_TOKEN)
                }
                try {
                    builder.header("Authorization", "Bearer $token")
                } catch (_: IllegalArgumentException) {
                    Log.w("Garage action id=%s rejected bearer token header", action.id)
                    return@withContext GarageTriggerResult.Failure(GarageFailureReason.INVALID_TOKEN)
                }
            }

            when (action.method) {
                GarageHttpMethod.GET -> builder.get()
                GarageHttpMethod.POST -> {
                    val payload = action.body?.trim().orEmpty()
                    builder.post(payload.toRequestBody(JSON_MEDIA_TYPE))
                }
            }

            val requestClient = if (parsedUrl.scheme == "http") cleartextClient else client
            val call = requestClient.newCall(builder.build())
            val ended = CompletableDeferred<GarageTriggerResult>()
            ensureActive()
            call.enqueue(object : Callback {
                override fun onResponse(call: Call, response: Response) {
                    val result = response.use { res ->
                        val code = res.code
                        if (res.isSuccessful) {
                            Log.i("Triggered garage action id=%s -> HTTP %d", action.id, code)
                            GarageTriggerResult.Success(code)
                        } else {
                            Log.w("Garage action id=%s returned HTTP %d", action.id, code)
                            GarageTriggerResult.Failure(GarageFailureReason.HTTP_STATUS, httpCode = code)
                        }
                    }
                    ended.complete(result)
                }

                override fun onFailure(call: Call, e: IOException) {
                    val marker = call.request().tag(SentMarker::class.java)
                    val code = marker?.answeredCode
                    val reason = when {
                        code != null -> GarageFailureReason.HTTP_STATUS
                        marker?.sent?.get() == true -> GarageFailureReason.ANSWER_LOST
                        else -> reasonFor(e)
                    }
                    Log.w("Garage action id=%s failed: %s (HTTP %s)", action.id, reason, code ?: "-")
                    ended.complete(GarageTriggerResult.Failure(reason, code))
                }
            })
            try {
                ended.await()
            } catch (e: CancellationException) {
                // OkHttp only marks the call here; the thread that runs it stops some time later.
                call.cancel()
                withContext(NonCancellable) { ended.await() }
                throw e
            }
        }

    private class SentMarker {
        val sent = AtomicBoolean(false)

        /** The status the server answered with, kept for when OkHttp drops that answer to ask again. */
        @Volatile
        var answeredCode: Int? = null
    }

    /**
     * OkHttp may repeat a request whose connection died after it was written, and some error answers
     * ask for a repeat. Failing here still leaves it free to try another address while connecting,
     * which `retryOnConnectionFailure(false)` would not. OkHttp never recovers from a
     * [ProtocolException].
     */
    private object SendOnceInterceptor : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val marker = chain.request().tag(SentMarker::class.java)
            if (marker != null && !marker.sent.compareAndSet(false, true)) {
                throw ProtocolException("Garage request already sent")
            }
            return chain.proceed(chain.request()).also { marker?.answeredCode = it.code }
        }
    }

    private class RefusedException(val reason: GarageFailureReason) : IOException(reason.name)

    companion object {
        private val ALLOWED_SCHEMES = setOf("http", "https")
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        private val LOCAL_NAME_SUFFIXES = listOf(".local", ".lan", ".home", ".internal", ".home.arpa")
        private val IPV4_LITERAL = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")

        /**
         * True for hosts that stay inside the rider's network: loopback, RFC 1918, link-local and
         * IPv6 unique-local literals, `localhost`, single-label names and the usual LAN suffixes.
         * [host] is OkHttp's canonical form (lowercase, IPv6 without brackets); IP literals are
         * parsed without any DNS lookup.
         */
        internal fun isLocalNetworkHost(host: String): Boolean {
            val name = host.lowercase().trimEnd('.')
            if (name.isEmpty()) return false
            if (':' in name || IPV4_LITERAL.matches(name)) return isLocalAddressLiteral(name)
            if (name == "localhost" || '.' !in name) return true
            return LOCAL_NAME_SUFFIXES.any { name.endsWith(it) }
        }

        /** True when reaching [url] needs the local network permission, as far as its host tells. */
        internal fun targetsLocalNetwork(url: String): Boolean =
            url.trim().toHttpUrlOrNull()?.let { needsLocalNetworkAccess(it.host) } == true

        /** Loopback never leaves the phone, so it is local without needing the permission. */
        private fun needsLocalNetworkAccess(host: String): Boolean =
            isLocalNetworkHost(host) && host != "localhost" && host != "::1" &&
                !(host.startsWith("127.") && IPV4_LITERAL.matches(host))

        /** Why nothing was sent. */
        private fun reasonFor(error: IOException): GarageFailureReason = when (error) {
            is RefusedException -> error.reason
            is UnknownHostException -> GarageFailureReason.HOST_NOT_FOUND
            is InterruptedIOException -> GarageFailureReason.TIMEOUT
            is SSLException -> GarageFailureReason.TLS
            else -> GarageFailureReason.CONNECTION
        }

        private fun isLocalAddressLiteral(literal: String): Boolean {
            val address = try {
                InetAddress.getByName(literal)
            } catch (_: UnknownHostException) {
                return false
            }
            return isLocalNetworkAddress(address)
        }

        internal fun isLocalNetworkAddress(address: InetAddress): Boolean =
            address.isLoopbackAddress || address.isLinkLocalAddress ||
                when (address) {
                    is Inet4Address -> address.isSiteLocalAddress
                    is Inet6Address -> (address.address[0].toInt() and 0xFE) == 0xFC
                    else -> false
                }

        private fun isValidHeaderToken(token: String): Boolean =
            token.all { ch -> ch in '\u0020'..'\u007E' }

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }
}
