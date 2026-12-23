package com.opensab.domain.garage

import java.net.IDN
import java.net.URI
import java.net.URISyntaxException
import java.util.Locale

/**
 * Why a [GarageAction] webhook failed. Closed on purpose: it reaches the session journal, which riders
 * attach to public issues, so it must never carry a host, an address or an exception message.
 *
 * Every reason but [ANSWER_LOST] and [HTTP_STATUS] promises that the request was never sent.
 */
enum class GarageFailureReason {
    INVALID_URL,
    INVALID_TOKEN,

    /** `http://` to a host outside the local network. */
    CLEARTEXT_NOT_LOCAL,

    /** The phone has not been allowed to reach local network devices. Nothing was sent. */
    LOCAL_NETWORK_DENIED,
    HOST_NOT_FOUND,
    TIMEOUT,
    TLS,
    CONNECTION,

    /**
     * The request went out and no answer came back. The server may have acted on it, so this is an
     * unknown outcome and never a reason to send again without the rider asking.
     */
    ANSWER_LOST,

    /** The server answered with a non-2xx status. */
    HTTP_STATUS,
}

/** Outcome of firing a [GarageAction] webhook. */
sealed interface GarageTriggerResult {
    data class Success(val httpCode: Int) : GarageTriggerResult
    data class Failure(val reason: GarageFailureReason, val httpCode: Int? = null) : GarageTriggerResult
}

/**
 * Executes a rider-configured HTTP webhook. Pure contract; platform client lives in `:app`.
 *
 * [trigger] ends when its request has really ended, and not before, also when it is cancelled: it
 * asks the request to stop, waits until it has, and only then throws. Whoever sends one request at a
 * time counts on that to know there is none left. Its connection and its answer must have a time limit.
 * A name lookup may not have one, as it is up to the system: until it returns, [trigger] does not end.
 */
fun interface GarageWebhookClient {
    suspend fun trigger(action: GarageAction, bearerToken: String?): GarageTriggerResult
}

/**
 * Canonical `scheme://host[:port]` origin for a [GarageAction] URL.
 *
 * Used to bind stored Bearer tokens to a specific endpoint origin so editing an action to a
 * different host, scheme, or port can never reuse credentials belonging to the previous origin.
 */
object GarageUrlOrigin {

    private val ALLOWED_SCHEMES = setOf("http", "https")

    fun of(rawUrl: String): String? {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return null
        val uri = try {
            URI(trimmed)
        } catch (_: URISyntaxException) {
            return null
        }
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
        if (scheme !in ALLOWED_SCHEMES) return null
        val rawHost = uri.host?.takeIf { it.isNotBlank() } ?: return null
        val host = if (rawHost.startsWith("[") && rawHost.endsWith("]")) {
            rawHost.lowercase(Locale.ROOT)
        } else {
            runCatching { IDN.toASCII(rawHost) }.getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?.lowercase(Locale.ROOT)
                ?: return null
        }
        val defaultPort = if (scheme == "https") 443 else 80
        val effectivePort = when (val port = uri.port) {
            -1 -> defaultPort
            in 1..65535 -> port
            else -> return null
        }
        return if (effectivePort == defaultPort) {
            "$scheme://$host"
        } else {
            "$scheme://$host:$effectivePort"
        }
    }
}

/** One token going from [from] to [to]; null is none. Not a data class: its text would show both. */
class TokenChange(val actionId: String, val url: String, val from: String?, val to: String?)

/**
 * Encrypted storage for optional per-action Bearer tokens, keeping credentials out of plain
 * `AppSettings` JSON and binding every secret to `(actionId, canonicalOrigin)`.
 */
interface GarageSecretStore {
    /** Reads the token bound to ([actionId], canonical origin of [url]), or null if absent or invalid URL. */
    fun getToken(actionId: String, url: String): String?

    /** Stores or clears [token] bound to ([actionId], canonical origin of [url]). */
    fun setToken(actionId: String, url: String, token: String?)

    /**
     * Makes every one of [changes] or none: only if each token is still [TokenChange.from], or already
     * [TokenChange.to] from an attempt that was cut. No other call to the store gets in between.
     * @return whether they were made.
     */
    fun replaceTokens(changes: List<TokenChange>): Boolean

    /** Removes the token bound to ([actionId], canonical origin of [url]). */
    fun removeToken(actionId: String, url: String)

    /** Removes every stored token for [actionId] across all origins (including any legacy unbound entry). */
    fun removeAllForAction(actionId: String)
}

/** In-memory [GarageSecretStore] for JVM tests and harnesses. */
class InMemoryGarageSecretStore : GarageSecretStore {
    private val tokens = mutableMapOf<Pair<String, String>, String>()

    override fun getToken(actionId: String, url: String): String? {
        val origin = GarageUrlOrigin.of(url) ?: return null
        return synchronized(tokens) { tokens[actionId to origin] }
    }

    override fun setToken(actionId: String, url: String, token: String?) {
        val origin = GarageUrlOrigin.of(url) ?: return
        val trimmed = token?.trim().orEmpty()
        synchronized(tokens) {
            if (trimmed.isEmpty()) {
                tokens.remove(actionId to origin)
            } else {
                tokens[actionId to origin] = trimmed
            }
        }
    }

    override fun replaceTokens(changes: List<TokenChange>): Boolean = synchronized(tokens) {
        val asExpected = changes.all { change -> getToken(change.actionId, change.url).let { it == change.from || it == change.to } }
        if (asExpected) changes.forEach { setToken(it.actionId, it.url, it.to) }
        asExpected
    }

    override fun removeToken(actionId: String, url: String) {
        val origin = GarageUrlOrigin.of(url) ?: return
        synchronized(tokens) { tokens.remove(actionId to origin) }
    }

    override fun removeAllForAction(actionId: String) {
        synchronized(tokens) {
            tokens.keys.removeAll { it.first == actionId }
        }
    }
}
