package com.barkfluff.BarkCloud.data

import io.grpc.Status
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

internal enum class ServerConnectionState { ONLINE, NO_NETWORK, SERVER_UNAVAILABLE }

internal val ServerConnectionState?.isOffline: Boolean
    get() = this == ServerConnectionState.NO_NETWORK || this == ServerConnectionState.SERVER_UNAVAILABLE

/**
 * Реальная связь с сервисом Files по результатам его gRPC-вызовов и собственной проверки [checkFiles].
 * Каждый сигнал несёт номер подключения [connectionId], при котором начался вызов: после смены сети
 * или сервера старые сигналы отбрасываются.
 */
internal class ServerConnection(
    private val scope: CoroutineScope,
    hasNetwork: Boolean,
    private val checkFiles: suspend () -> Result<Unit>,
) {
    private val lock = Any()
    private var networkAvailable = hasNetwork
    private var deadlinesInRow = 0
    private var foreground = false
    private var checkJob: Job? = null
    private val _state = MutableStateFlow(initialState())

    /** null — связь после запуска, смены сети или сервера ещё не подтверждена и не опровергнута. */
    val state: StateFlow<ServerConnectionState?> = _state.asStateFlow()

    @Volatile
    var connectionId = 0L
        private set

    fun networkChanged(hasNetwork: Boolean) = synchronized(lock) {
        networkAvailable = hasNetwork
        startNewConnection()
    }

    fun serverChanged() = synchronized(lock) { startNewConnection() }

    /** Приложение само закрывает каналы: ошибки их вызовов ничего не говорят о сервере. */
    fun channelsClosing() = synchronized(lock) { startNewConnection() }

    /** Проверки идут только при открытом приложении. */
    fun setForeground(value: Boolean) = synchronized(lock) {
        foreground = value
        restartChecks()
    }

    /** Files ответил заголовками. */
    fun responded(id: Long) = synchronized(lock) {
        if (id != connectionId || !networkAvailable) return
        deadlinesInRow = 0
        _state.value = ServerConnectionState.ONLINE
    }

    /** Вызов Files завершился ошибкой; отмена и остальные коды о связи не говорят. */
    fun failed(id: Long, code: Status.Code) = synchronized(lock) {
        if (id != connectionId || !networkAvailable) return
        val unavailable = when (code) {
            Status.Code.UNAVAILABLE -> true
            Status.Code.DEADLINE_EXCEEDED -> ++deadlinesInRow >= MAX_DEADLINES_IN_ROW
            else -> false
        }
        if (unavailable) _state.value = ServerConnectionState.SERVER_UNAVAILABLE
    }

    private fun initialState() = if (networkAvailable) null else ServerConnectionState.NO_NETWORK

    private fun startNewConnection() {
        connectionId++
        deadlinesInRow = 0
        _state.value = initialState()
        restartChecks()
    }

    private fun restartChecks() {
        checkJob?.cancel()
        checkJob = null
        if (!foreground || !networkAvailable) return
        checkJob = scope.launch {
            if (state.value != ServerConnectionState.ONLINE) check()
            state.map { it == ServerConnectionState.ONLINE }.distinctUntilChanged().collectLatest { online ->
                while (!online) {
                    delay(RECHECK_INTERVAL_MILLIS)
                    check()
                }
            }
        }
    }

    private suspend fun check() {
        val id = connectionId
        checkFiles().fold(
            onSuccess = { responded(id) },
            onFailure = { failed(id, Status.fromThrowable(it).code) },
        )
    }

    private companion object {
        const val MAX_DEADLINES_IN_ROW = 2
        const val RECHECK_INTERVAL_MILLIS = 30_000L
    }
}
