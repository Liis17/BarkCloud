package com.barkfluff.BarkCloud.data.search

import android.content.Context
import android.content.SharedPreferences
import com.barkfluff.BarkCloud.data.GlobalParam
import com.barkfluff.BarkCloud.data.cache.CacheScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

internal interface SearchHistoryAccess {
    val sessionActive: StateFlow<Boolean>
    fun scopeIdentity(): String?
    suspend fun entries(): List<String>
    suspend fun record(query: String)
    suspend fun remove(query: String)
    suspend fun clearCurrent()
    suspend fun clearAll()
}

internal interface SearchHistoryPersistence {
    suspend fun read(key: String): String?
    suspend fun write(key: String, value: String)
    suspend fun remove(key: String)
    suspend fun clear()
}

/** Device-local MRU search strings, isolated by the active server and user account. */
class SearchHistoryStore internal constructor(
    private val globalParam: GlobalParam,
    private val serverKey: () -> String,
    private val persistence: SearchHistoryPersistence,
    observerScope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : SearchHistoryAccess {
    constructor(
        context: Context,
        globalParam: GlobalParam,
        serverKey: () -> String,
        observerScope: CoroutineScope,
    ) : this(globalParam, serverKey, SharedPreferencesSearchHistory(context), observerScope)

    override val sessionActive: StateFlow<Boolean> = globalParam.sessionActive

    private val mutex = Mutex()
    private val generation = AtomicLong(0)
    private val memory = mutableMapOf<String, List<String>>()
    init {
        observerScope.launch {
            globalParam.sessionActive.collect { active ->
                if (!active) clearAll()
            }
        }
    }
    override fun scopeIdentity(): String? = currentScope()?.let(::scopeHash)

    override suspend fun entries(): List<String> {
        val scope = scopeOrClearOnLogout() ?: return emptyList()
        val key = storageKey(scope)
        val startedAt = generation.get()
        return withContext(ioDispatcher) {
            mutex.withLock {
                if (!isCurrent(scope, startedAt)) {
                    if (!sessionUsable()) clearAllLocked()
                    return@withLock emptyList()
                }
                memory[key]?.let { return@withLock it }
                val loaded = readEntries(key)
                if (!isCurrent(scope, startedAt)) {
                    if (!sessionUsable()) clearAllLocked()
                    return@withLock emptyList()
                }
                memory[key] = loaded
                loaded
            }
        }
    }

    override suspend fun record(query: String) {
        val normalized = query.trim().takeIf { it.length >= MIN_QUERY_LENGTH } ?: return
        val scope = scopeOrClearOnLogout() ?: return
        val key = storageKey(scope)
        val startedAt = generation.get()
        withContext(ioDispatcher) {
            mutex.withLock {
                if (!isCurrent(scope, startedAt)) {
                    if (!sessionUsable()) clearAllLocked()
                    return@withLock
                }
                val current = memory[key] ?: readEntries(key)
                val updated = (listOf(normalized) + current.filterNot {
                    it.equals(normalized, ignoreCase = true)
                }).take(MAX_ENTRIES)
                persistence.write(key, JSONArray(updated).toString())
                if (!sessionUsable()) {
                    clearAllLocked()
                    return@withLock
                }
                if (generation.get() != startedAt || currentScope() != scope) return@withLock
                memory[key] = updated
            }
        }
    }

    override suspend fun remove(query: String) {
        val scope = scopeOrClearOnLogout() ?: return
        val key = storageKey(scope)
        val startedAt = generation.get()
        withContext(ioDispatcher) {
            mutex.withLock {
                if (!isCurrent(scope, startedAt)) {
                    if (!sessionUsable()) clearAllLocked()
                    return@withLock
                }
                val updated = (memory[key] ?: readEntries(key)).filterNot {
                    it.equals(query.trim(), ignoreCase = true)
                }
                if (updated.isEmpty()) persistence.remove(key)
                else persistence.write(key, JSONArray(updated).toString())
                if (!sessionUsable()) {
                    clearAllLocked()
                    return@withLock
                }
                if (generation.get() != startedAt || currentScope() != scope) return@withLock
                if (updated.isEmpty()) memory.remove(key) else memory[key] = updated
            }
        }
    }

    override suspend fun clearCurrent() {
        val scope = scopeOrClearOnLogout() ?: return
        val key = storageKey(scope)
        val startedAt = generation.incrementAndGet()
        withContext(ioDispatcher) {
            mutex.withLock {
                if (!isCurrent(scope, startedAt)) {
                    if (!sessionUsable()) clearAllLocked()
                    return@withLock
                }
                persistence.remove(key)
                if (!sessionUsable()) {
                    clearAllLocked()
                    return@withLock
                }
                if (generation.get() == startedAt && currentScope() == scope) memory.remove(key)
            }
        }
    }

    override suspend fun clearAll() {
        withContext(ioDispatcher) {
            mutex.withLock { clearAllLocked() }
        }
    }

    private suspend fun scopeOrClearOnLogout(): CacheScope? {
        if (!sessionUsable()) {
            clearAll()
            return null
        }
        return currentScope()
    }

    private fun currentScope(): CacheScope? {
        if (!sessionUsable()) return null
        val accountId = globalParam.persistedUserId() ?: return null
        val canonicalServerKey = serverKey().takeIf(String::isNotBlank) ?: return null
        return CacheScope(canonicalServerKey, accountId)
    }

    private fun sessionUsable(): Boolean = globalParam.sessionActive.value && globalParam.hasStoredSession()

    private fun isCurrent(scope: CacheScope, startedAt: Long): Boolean =
        generation.get() == startedAt && currentScope() == scope

    private suspend fun readEntries(key: String): List<String> {
        val raw = persistence.read(key) ?: return emptyList()
        val decoded = decode(raw)
        if (decoded == null) {
            persistence.remove(key)
            return emptyList()
        }
        return decoded
    }

    private suspend fun clearAllLocked() {
        generation.incrementAndGet()
        memory.clear()
        persistence.clear()
    }

    private fun storageKey(scope: CacheScope): String = "$PREFERENCE_KEY_PREFIX${scopeHash(scope)}"

    private fun scopeHash(scope: CacheScope): String = sha256(
        "${scope.serverKey.length}:${scope.serverKey}${scope.accountId.length}:${scope.accountId}",
    )

    private fun decode(raw: String): List<String>? = try {
        val json = JSONArray(raw)
        val normalized = buildList {
            repeat(json.length()) { index ->
                val value = json.optString(index).trim()
                if (value.length >= MIN_QUERY_LENGTH) add(value)
            }
        }
        normalizeHistory(normalized)
    } catch (_: Exception) {
        null
    }

    private fun normalizeHistory(values: List<String>): List<String> {
        val seen = mutableSetOf<String>()
        return values.map(String::trim)
            .filter { it.length >= MIN_QUERY_LENGTH && seen.add(it.lowercase(Locale.ROOT)) }
            .take(MAX_ENTRIES)
    }

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray())
        .joinToString("") { "%02x".format(it) }

    private class SharedPreferencesSearchHistory(context: Context) : SearchHistoryPersistence {
        private val preferences: SharedPreferences = context.applicationContext.getSharedPreferences(
            PREFERENCES_NAME,
            Context.MODE_PRIVATE,
        )

        override suspend fun read(key: String): String? = preferences.getString(key, null)

        override suspend fun write(key: String, value: String) {
            check(preferences.edit().putString(key, value).commit())
        }

        override suspend fun remove(key: String) {
            check(preferences.edit().remove(key).commit())
        }

        override suspend fun clear() {
            check(preferences.edit().clear().commit())
        }
    }

    private companion object {
        const val PREFERENCES_NAME = "barkcloud_search_history"
        const val PREFERENCE_KEY_PREFIX = "scope_"
        const val MAX_ENTRIES = 20
        const val MIN_QUERY_LENGTH = 2
    }
}
