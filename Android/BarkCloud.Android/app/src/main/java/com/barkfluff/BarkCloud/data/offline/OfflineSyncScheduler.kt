package com.barkfluff.BarkCloud.data.offline

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.barkfluff.BarkCloud.data.gallery.AutoUploadNetworkPolicy
import com.barkfluff.BarkCloud.data.gallery.AutoUploadScheduler
import com.barkfluff.BarkCloud.data.upload.UniqueWorkEnqueuer
import kotlinx.coroutines.flow.first
import java.util.concurrent.TimeUnit

/** Ручное скачивание идёт по любой сети; фоновое обновление подчиняется [AutoUploadNetworkPolicy]. */
object OfflineSyncScheduler {
    private const val MANUAL_NAME = "barkcloud_offline_manual"
    private const val ONCE_NAME = "barkcloud_offline_once"
    private const val PERIODIC_NAME = "barkcloud_offline_periodic"

    /** При открытии приложения и после входа: продолжает незавершённое и обновляет устаревшее. */
    suspend fun resume(context: Context, policy: AutoUploadNetworkPolicy, library: OfflineLibrary) {
        val due = library.dueWork() ?: return
        apply(context, policy, changed = false)
        if (due.manual) runManual(context)
        if (due.background) runBackground(context, policy)
    }

    /** После изменений облачной библиотеки. */
    suspend fun libraryChanged(context: Context, policy: AutoUploadNetworkPolicy, library: OfflineLibrary) {
        if (library.dueWork()?.refreshable == true) runBackground(context, policy)
    }

    fun runManual(context: Context) = UniqueWorkEnqueuer.enqueue(
        WorkManager.getInstance(context),
        MANUAL_NAME,
        request(manual = true, NetworkType.CONNECTED),
        replaceWaiting = true,
    )

    fun runBackground(context: Context, policy: AutoUploadNetworkPolicy) {
        if (policy == AutoUploadNetworkPolicy.OFF) return
        UniqueWorkEnqueuer.enqueue(
            WorkManager.getInstance(context),
            ONCE_NAME,
            request(manual = false, AutoUploadScheduler.networkType(policy)),
        )
    }

    /** [changed] — политику сменил пользователь: идущая по прежней сети работа останавливается. */
    fun apply(context: Context, policy: AutoUploadNetworkPolicy, changed: Boolean) {
        val workManager = WorkManager.getInstance(context)
        if (changed || policy == AutoUploadNetworkPolicy.OFF) {
            UniqueWorkEnqueuer.cancelPending(ONCE_NAME)
            workManager.cancelUniqueWork(ONCE_NAME)
        }
        if (policy == AutoUploadNetworkPolicy.OFF) {
            workManager.cancelUniqueWork(PERIODIC_NAME)
            return
        }
        workManager.enqueueUniquePeriodicWork(
            PERIODIC_NAME,
            if (changed) ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE else ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<OfflineSyncWorker>(6, TimeUnit.HOURS)
                .setConstraints(constraints(AutoUploadScheduler.networkType(policy)))
                .build(),
        )
    }

    suspend fun cancelAndAwait(context: Context) {
        val workManager = WorkManager.getInstance(context)
        val names = listOf(MANUAL_NAME, ONCE_NAME, PERIODIC_NAME)
        names.forEach { name ->
            UniqueWorkEnqueuer.cancelPending(name)
            workManager.cancelUniqueWork(name)
        }
        names.forEach { name ->
            workManager.getWorkInfosForUniqueWorkFlow(name).first { infos -> infos.all { it.state.isFinished } }
        }
    }

    private fun request(manual: Boolean, networkType: NetworkType): OneTimeWorkRequest =
        OneTimeWorkRequestBuilder<OfflineSyncWorker>()
            .setInputData(workDataOf(OfflineSyncWorker.KEY_MANUAL to manual))
            .setConstraints(constraints(networkType))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .apply { if (manual) setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST) }
            .build()

    private fun constraints(networkType: NetworkType) = Constraints.Builder().setRequiredNetworkType(networkType).build()
}
