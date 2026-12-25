package com.barkfluff.BarkCloud.data

import com.barkfluff.BarkCloud.grpc.errorCode
import com.barkfluff.BarkCloud.grpc.grpcFailureOrNull
import io.grpc.Status
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async

class TokenRefresher(
    private val session: GlobalParam,
    // Отдельное представление IO: ожидающие refresh вызовы блокируют потоки и не должны занять его поток.
    refreshDispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1),
    private val refreshCall: suspend (String) -> RefreshedAccessToken,
) {
    private val refreshScope = CoroutineScope(SupervisorJob() + refreshDispatcher)
    private val refreshLock = Any()
    private var refreshJob: Deferred<String?>? = null
    @Volatile private var lastRefreshAtMillis = 0L

    /**
     * Сервер отверг [rejectedToken], хотя локально он ещё не истёк (часы устройства, отзыв, смена ключа).
     * Помечаем его истёкшим, чтобы следующий вызов выполнил refresh. Свежевыпущенный токен не сбрасываем
     * чаще [MIN_INVALIDATE_INTERVAL_MILLIS], иначе отвергнутый сервером новый токен вызвал бы шторм refresh.
     */
    fun invalidate(rejectedToken: String, nowMillis: Long = System.currentTimeMillis()) {
        if (nowMillis - lastRefreshAtMillis < MIN_INVALIDATE_INTERVAL_MILLIS) return
        session.expireAccessToken(rejectedToken)
    }

    /**
     * Один refresh на всех ожидающих. Он идёт в собственном scope: истёкший дедлайн или отмена одного
     * вызова прекращает только его ожидание.
     */
    suspend fun validAccessToken(): String? {
        validStoredAccessToken()?.let { return it }
        val current = synchronized(refreshLock) {
            validStoredAccessToken()?.let { return it }
            refreshJob?.takeIf { it.isActive } ?: refreshScope.async { refresh() }.also { refreshJob = it }
        }
        return current.await()
    }

    private suspend fun refresh(): String? {
        val refresh = session.refreshToken?.takeIf { it.isNotBlank() } ?: return null
        try {
            val refreshed = refreshCall(refresh)
            // За время запроса пользователь мог выйти или войти заново: чужую сессию не трогаем.
            if (session.refreshToken != refresh) return validStoredAccessToken()
            session.saveRefreshedAccessToken(refreshed.value, refreshed.expiresAtMillis)
            lastRefreshAtMillis = System.currentTimeMillis()
            return refreshed.value
        } catch (error: Exception) {
            val failure = error.grpcFailureOrNull()
            if (session.refreshToken == refresh && (
                    failure?.status?.code == Status.Code.UNAUTHENTICATED ||
                        failure?.status?.code == Status.Code.PERMISSION_DENIED ||
                        failure?.errorCode() == INVALID_REFRESH_TOKEN
                    )
            ) {
                session.clearSession()
            }
            throw error
        }
    }

    private fun validStoredAccessToken(): String? {
        val token = session.accessToken?.takeIf { it.isNotBlank() } ?: return null
        return token.takeIf { session.accessTokenExpiresAt > System.currentTimeMillis() + REFRESH_THRESHOLD_MILLIS }
    }

    data class RefreshedAccessToken(val value: String, val expiresAtMillis: Long)

    private companion object {
        const val REFRESH_THRESHOLD_MILLIS = 60_000L
        const val MIN_INVALIDATE_INTERVAL_MILLIS = 30_000L
        const val INVALID_REFRESH_TOKEN = "7E6A31C5-3C4D-412E-87BC-0A387617A5D3"
    }
}
