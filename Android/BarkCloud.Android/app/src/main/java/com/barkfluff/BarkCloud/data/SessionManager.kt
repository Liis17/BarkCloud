package com.barkfluff.BarkCloud.data

import android.content.Context
import coil3.SingletonImageLoader
import com.barkfluff.BarkCloud.data.cache.CloudListingCache
import com.barkfluff.BarkCloud.data.cache.FileCacheService
import com.barkfluff.BarkCloud.data.gallery.AutoUploadScheduler
import com.barkfluff.BarkCloud.data.offline.OfflineLibrary
import com.barkfluff.BarkCloud.data.offline.OfflineSyncScheduler
import com.barkfluff.BarkCloud.data.upload.UploadScheduler
import com.barkfluff.BarkCloud.data.upload.UploadQueueStore
import com.barkfluff.BarkCloud.data.search.SearchHistoryStore
import com.barkfluff.BarkCloud.data.persistence.BarkCloudDatabase
import com.barkfluff.BarkCloud.data.vault.VaultStore
import com.barkfluff.BarkCloud.grpc.GrpcManager
import com.barkfluff.BarkCloud.widgets.WidgetRefresh
import kotlinx.coroutines.runBlocking

/**
 * Централизованный выход из аккаунта (зеркалит iOS `AppEnvironment.signOut`).
 * [signOut] отзывает сессию на сервере и чистит локальное состояние; [resetLocalState]
 * используется при удалении аккаунта (сервер уже инвалидировал сессию).
 */
class SessionManager(
    private val appContext: Context,
    private val authRepository: AuthRepository,
    private val globalParam: GlobalParam,
    private val grpcManager: GrpcManager,
    private val fileCache: FileCacheService,
    private val cloudListings: CloudListingCache,
    private val uploadQueue: UploadQueueStore,
    private val vaultStore: VaultStore,
    private val searchHistoryStore: SearchHistoryStore,
    private val offlineLibrary: OfflineLibrary,
) {

    suspend fun signOut() {
        authRepository.logout()
        resetLocalState()
    }

    fun resetLocalState() {
        globalParam.clearSession()
        WidgetRefresh.clearAll(appContext)
        runBlocking {
            searchHistoryStore.clearAll()
            OfflineSyncScheduler.cancelAndAwait(appContext)
            cancelUploadWorkBeforeQueueClear(
                cancelDiscovery = { AutoUploadScheduler.disableAndAwait(appContext) },
                cancelUploads = { UploadScheduler.cancelAndAwait(appContext) },
                clearLocalQueueAndState = {
                    grpcManager.shutdown()
                    vaultStore.removeAll()
                    fileCache.clearAll()
                    offlineLibrary.clear()
                    cloudListings.clear()
                    uploadQueue.clear()
                    BarkCloudDatabase.get(appContext).mediaCloudStateDao().deleteAll()
                },
            )
        }
        val loader = SingletonImageLoader.get(appContext)
        loader.memoryCache?.clear()
        loader.diskCache?.clear()
    }
}

internal suspend fun cancelUploadWorkBeforeQueueClear(
    cancelDiscovery: suspend () -> Unit,
    cancelUploads: suspend () -> Unit,
    clearLocalQueueAndState: suspend () -> Unit,
) {
    cancelDiscovery()
    cancelUploads()
    clearLocalQueueAndState()
}
