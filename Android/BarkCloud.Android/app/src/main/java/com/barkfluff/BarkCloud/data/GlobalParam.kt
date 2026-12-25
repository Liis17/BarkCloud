package com.barkfluff.BarkCloud.data

import android.content.Context
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class GlobalParam private constructor(private val store: TokenStoreAccess) {
    constructor(context: Context) : this(TokenStore(context))

    private val identityLock = Any()
    @Volatile private var cachedUserId = store.read()?.userId?.takeIf { it.isNotBlank() }
    // Общий для процесса: воркеры создают свои GlobalParam, и очистка сессии в воркере
    // (недействительный refresh) должна сразу вывести UI на вход, а не оставлять его без токенов.
    private val _sessionActive = sharedSessionActive.also { it.value = hasStoredSession() }
    val sessionActive: StateFlow<Boolean> = _sessionActive.asStateFlow()
    val identityGeneration: StateFlow<Long> get() = sharedIdentityGeneration
    var onCacheIdentityChanging: ((previousAccountId: String?, nextAccountId: String?) -> Unit)? = null
    var onCacheIdentityChanged: ((previousAccountId: String?, nextAccountId: String?) -> Unit)? = null

    /** Новый вход: токены выданы заново, данные прошлой сессии больше не нужны. */
    var onSignedIn: (() -> Unit)? = null

    var accessToken: String?
        get() = store.read()?.accessToken?.takeIf { it.isNotBlank() }
        set(value) = update { it.copy(accessToken = value.orEmpty()) }

    var accessTokenExpiresAt: Long
        get() = store.read()?.accessTokenExpiresAt ?: 0L
        set(value) = update { it.copy(accessTokenExpiresAt = value) }

    var refreshToken: String?
        get() = store.read()?.refreshToken?.takeIf { it.isNotBlank() }
        set(value) = update { it.copy(refreshToken = value.orEmpty()) }

    var refreshTokenExpiresAt: Long
        get() = store.read()?.refreshTokenExpiresAt ?: 0L
        set(value) = update { it.copy(refreshTokenExpiresAt = value) }

    var userId: String?
        get() = cachedUserId
        set(value) {
            val next = value.orEmpty()
            val previous: String?
            val nextId = next.takeIf { it.isNotBlank() }
            synchronized(identityLock) {
                previous = cachedUserId
                if (previous.orEmpty() == next) return
                update { it.copy(userId = next) }
                onCacheIdentityChanging?.invoke(previous, nextId)
                cachedUserId = nextId
            }
            sharedIdentityGeneration.update { it + 1 }
            onCacheIdentityChanged?.invoke(previous, nextId)
        }

    fun saveTokens(
        accessToken: String,
        accessTokenExpiresAt: Long,
        refreshToken: String,
        refreshTokenExpiresAt: Long,
    ) {
        val previous: String?
        synchronized(identityLock) {
            previous = cachedUserId
            store.save(TokenBundle(accessToken, accessTokenExpiresAt, refreshToken, refreshTokenExpiresAt))
            if (previous != null) onCacheIdentityChanging?.invoke(previous, null)
            cachedUserId = null
        }
        if (previous != null) onCacheIdentityChanged?.invoke(previous, null)
        sharedIdentityGeneration.update { it + 1 }
        publishSessionState()
        onSignedIn?.invoke()
    }

    fun saveRefreshedAccessToken(accessToken: String, accessTokenExpiresAt: Long) {
        update { it.copy(accessToken = accessToken, accessTokenExpiresAt = accessTokenExpiresAt) }
    }

    /** Помечает истёкшим только [rejectedToken]: уже обновлённый другим вызовом токен не трогается. */
    fun expireAccessToken(rejectedToken: String) {
        synchronized(identityLock) {
            val current = store.read() ?: return
            if (current.accessToken != rejectedToken || current.accessTokenExpiresAt == 0L) return
            store.save(current.copy(accessTokenExpiresAt = 0L))
        }
    }

    fun hasStoredSession(): Boolean = refreshToken != null

    /** Reads identity from shared token storage instead of this instance's possibly stale cache. */
    internal fun persistedUserId(): String? = store.read()?.userId?.takeIf(String::isNotBlank)

    fun hasValidRefreshToken(): Boolean {
        val token = refreshToken ?: return false
        if (token.isBlank()) return false
        val expiresAt = refreshTokenExpiresAt
        return expiresAt == 0L || expiresAt > System.currentTimeMillis()
    }

    fun clearSession() {
        val previous: String?
        synchronized(identityLock) {
            previous = cachedUserId
            store.clear()
            onCacheIdentityChanging?.invoke(previous, null)
            cachedUserId = null
        }
        onCacheIdentityChanged?.invoke(previous, null)
        sharedIdentityGeneration.update { it + 1 }
        publishSessionState()
    }

    private fun update(transform: (TokenBundle) -> TokenBundle) {
        synchronized(identityLock) {
            val current = store.read() ?: TokenBundle("", 0L, "", 0L)
            store.save(transform(current))
        }
        publishSessionState()
    }

    private fun publishSessionState() {
        _sessionActive.value = hasStoredSession()
    }

    companion object {
        internal fun withTokenStore(store: TokenStoreAccess) = GlobalParam(store)

        private val sharedIdentityGeneration = MutableStateFlow(0L)
        private val sharedSessionActive = MutableStateFlow(false)
    }
}
