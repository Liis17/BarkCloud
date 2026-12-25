package com.barkfluff.BarkCloud.data.offline

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkInfo
import androidx.work.WorkerParameters
import com.barkfluff.BarkCloud.BarkCloudApplication
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Обновляет «Доступно офлайн». Готовые файлы остаются при любой остановке, недокачанный удаляется. */
class OfflineSyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    private val app get() = applicationContext as BarkCloudApplication
    private var foregroundRequested = false

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val progress = app.offlineLibrary.progress.value.values.firstOrNull { it.total > 0 }
        return ForegroundInfo(
            OfflineSyncNotification.ID,
            OfflineSyncNotification.create(applicationContext, progress),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
    }

    override suspend fun doWork(): Result {
        val library = app.offlineLibrary
        val scope = app.offlineScope() ?: return Result.success()
        val outcome = try {
            runCancellableSync(library.cancelRequests) {
                app.offlineSynchronizer.sync(
                    manualOnly = inputData.getBoolean(KEY_MANUAL, false),
                    lastAttempt = runAttemptCount >= MAX_ATTEMPTS,
                    onDownload = ::showForeground,
                )
            }
        } catch (error: CancellationException) {
            // Работу остановила система: WorkManager поставит её снова.
            withContext(NonCancellable) { library.interrupted(scope, byUser = false) }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                stopReason == WorkInfo.STOP_REASON_FOREGROUND_SERVICE_TIMEOUT
            ) {
                app.offlineSettings.foregroundLimitReached = true
            }
            throw error
        }
        return when (outcome) {
            OfflineSyncOutcome.DONE -> Result.success()
            OfflineSyncOutcome.RETRY -> Result.retry()
            OfflineSyncOutcome.CANCELLED_BY_USER -> {
                library.interrupted(scope, byUser = true)
                Result.success()
            }
        }
    }

    private suspend fun showForeground() {
        if (app.offlineSettings.foregroundLimitReached) return
        if (foregroundRequested && !OfflineSyncNotification.isShown(applicationContext)) return
        foregroundRequested = true
        try {
            setForeground(getForegroundInfo())
        } catch (_: IllegalStateException) {
            // Запуск службы из фона запрещён: работа идёт без уведомления.
        }
    }

    companion object {
        const val KEY_MANUAL = "manual"
        private const val MAX_ATTEMPTS = 10
    }
}

internal enum class OfflineSyncOutcome { DONE, RETRY, CANCELLED_BY_USER }

/** Выполняет [sync], пока его не отменит [cancelRequests]. Остановка снаружи пробрасывается отменой. */
internal suspend fun runCancellableSync(cancelRequests: Flow<Unit>, sync: suspend () -> Boolean): OfflineSyncOutcome =
    coroutineScope {
        val work = async { sync() }
        val cancellation = launch {
            cancelRequests.first()
            work.cancel()
        }
        work.join()
        cancellation.cancel()
        when {
            // Ошибка внутри sync отменяет весь coroutineScope и сюда не доходит.
            work.isCancelled -> OfflineSyncOutcome.CANCELLED_BY_USER
            work.await() -> OfflineSyncOutcome.RETRY
            else -> OfflineSyncOutcome.DONE
        }
    }
