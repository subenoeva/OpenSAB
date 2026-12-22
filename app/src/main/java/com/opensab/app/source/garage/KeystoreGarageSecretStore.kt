package com.opensab.app.source.garage

import android.content.Context
import com.opensab.app.crypto.CipheredPrefsKeyValueStore
import com.opensab.domain.garage.GarageSecretStore
import com.opensab.domain.garage.GarageUrlOrigin
import com.opensab.domain.garage.TokenChange
import com.opensab.sab.session.crypto.KeyValueStore

/**
 * Android Keystore-backed [GarageSecretStore] so optional Bearer tokens are encrypted at rest,
 * never written to plain DataStore preferences JSON, and bound to `(actionId, canonicalOrigin)`.
 * One instance per process, so its lock is what makes [replaceTokens] atomic.
 */
class KeystoreGarageSecretStore internal constructor(
    private val store: KeyValueStore,
) : GarageSecretStore {

    constructor(context: Context) : this(
        CipheredPrefsKeyValueStore(
            context = context,
            fileName = FILE_NAME,
        )
    )

    @Synchronized
    override fun getToken(actionId: String, url: String): String? {
        val key = originKeyOf(actionId, url) ?: return null
        return store.getString(key)?.takeIf { it.isNotBlank() }
    }

    @Synchronized
    override fun setToken(actionId: String, url: String, token: String?) {
        val key = originKeyOf(actionId, url) ?: return
        val trimmed = token?.trim().orEmpty()
        if (trimmed.isEmpty()) {
            store.remove(key)
        } else {
            store.putString(key, trimmed)
        }
    }

    @Synchronized
    override fun replaceTokens(changes: List<TokenChange>): Boolean {
        val asExpected = changes.all { change -> getToken(change.actionId, change.url).let { it == change.from || it == change.to } }
        if (asExpected) changes.forEach { setToken(it.actionId, it.url, it.to) }
        return asExpected
    }

    @Synchronized
    override fun removeToken(actionId: String, url: String) {
        val key = originKeyOf(actionId, url) ?: return
        store.remove(key)
    }

    @Synchronized
    override fun removeAllForAction(actionId: String) {
        store.remove(legacyKeyOf(actionId))
        val prefix = actionPrefixOf(actionId)
        store.keys()
            .filter { it.startsWith(prefix) }
            .forEach { store.remove(it) }
    }

    private fun originKeyOf(actionId: String, url: String): String? {
        val origin = GarageUrlOrigin.of(url) ?: return null
        return "${actionPrefixOf(actionId)}$origin"
    }

    private fun actionPrefixOf(actionId: String): String =
        "garage_token_v2_${actionId.length}_${actionId}_"

    private fun legacyKeyOf(actionId: String): String = "garage_token_$actionId"

    private companion object {
        const val FILE_NAME = "opensab_garage_secrets_v1"
    }
}
