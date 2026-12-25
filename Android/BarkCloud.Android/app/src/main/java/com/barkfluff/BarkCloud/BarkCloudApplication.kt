package com.barkfluff.BarkCloud

import android.app.Application
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import coil3.video.VideoFrameDecoder
import com.barkfluff.BarkCloud.data.AppLockManager
import com.barkfluff.BarkCloud.data.AppLockStore
import com.barkfluff.BarkCloud.data.AuthRepository
import com.barkfluff.BarkCloud.data.AuthFlowRepository
import com.barkfluff.BarkCloud.data.PendingRegistrationStore
import com.barkfluff.BarkCloud.data.GlobalParam
import com.barkfluff.BarkCloud.data.NetworkStatus
import com.barkfluff.BarkCloud.data.ServerConnection
import com.barkfluff.BarkCloud.data.SessionManager
import com.barkfluff.BarkCloud.data.SessionForegroundObserver
import com.barkfluff.BarkCloud.data.search.SearchHistoryStore
import com.barkfluff.BarkCloud.data.cache.FileCachePolicy
import com.barkfluff.BarkCloud.data.cache.FileCacheService
import com.barkfluff.BarkCloud.data.cache.FileCacheSettings
import com.barkfluff.BarkCloud.data.cache.CacheScope
import com.barkfluff.BarkCloud.data.cache.CloudListingCache
import com.barkfluff.BarkCloud.data.cache.CloudImageFetcherFactory
import com.barkfluff.BarkCloud.data.cache.CloudImageKeyer
import com.barkfluff.BarkCloud.data.cache.AndroidLocalMediaThumbnailLoader
import com.barkfluff.BarkCloud.data.cache.LocalMediaImageFetcherFactory
import com.barkfluff.BarkCloud.data.cache.LocalMediaImageKeyer
import com.barkfluff.BarkCloud.data.cache.FileTransferCacheLoader
import com.barkfluff.BarkCloud.data.cloud.AlbumRepository
import com.barkfluff.BarkCloud.data.cloud.CloudLibraryChange
import com.barkfluff.BarkCloud.data.cloud.CloudLibraryChanges
import com.barkfluff.BarkCloud.data.cloud.CloudRepository
import com.barkfluff.BarkCloud.data.cloud.DynamicFolderRepository
import com.barkfluff.BarkCloud.data.cloud.MusicRepository
import com.barkfluff.BarkCloud.data.cloud.SharedRepository
import com.barkfluff.BarkCloud.data.gallery.AutoUploadScheduler
import com.barkfluff.BarkCloud.data.gallery.AutoUploadSettings
import com.barkfluff.BarkCloud.data.upload.UploadQueueStore
import com.barkfluff.BarkCloud.data.upload.UploadScheduler
import com.barkfluff.BarkCloud.data.upload.observeUploadStartupForSession
import com.barkfluff.BarkCloud.data.users.UserRepository
import com.barkfluff.BarkCloud.data.update.AndroidUpdateRepository
import com.barkfluff.BarkCloud.data.gallery.DeviceDeleteExecutor
import com.barkfluff.BarkCloud.data.gallery.CloudDeleteAdapter
import com.barkfluff.BarkCloud.data.gallery.DeviceCopyAdapter
import com.barkfluff.BarkCloud.data.gallery.DeviceDeleteOperationStore
import com.barkfluff.BarkCloud.data.gallery.HiddenDeviceSession
import com.barkfluff.BarkCloud.data.gallery.VaultAdapter
import com.barkfluff.BarkCloud.data.offline.CloudOfflineRemote
import com.barkfluff.BarkCloud.data.offline.OfflineDatabase
import com.barkfluff.BarkCloud.data.offline.OfflineFileIndex
import com.barkfluff.BarkCloud.data.offline.OfflineLibrary
import com.barkfluff.BarkCloud.data.offline.OfflineRootState
import com.barkfluff.BarkCloud.data.offline.OfflineSettings
import com.barkfluff.BarkCloud.data.offline.OfflineSyncScheduler
import com.barkfluff.BarkCloud.data.offline.OfflineSynchronizer
import com.barkfluff.BarkCloud.data.persistence.BarkCloudDatabase
import com.barkfluff.BarkCloud.data.persistence.RoomFileCacheIndex
import com.barkfluff.BarkCloud.data.vault.VaultStore
import com.barkfluff.BarkCloud.files.data.LocalFileRepository
import com.barkfluff.BarkCloud.grpc.ClientMetadataInterceptor
import com.barkfluff.BarkCloud.grpc.FilesConnectionInterceptor
import com.barkfluff.BarkCloud.grpc.GrpcManager
import com.barkfluff.BarkCloud.grpc.ReflectionServerConnectionProbe
import com.barkfluff.BarkCloud.grpc.ServerSettings
import com.barkfluff.BarkCloud.net.FileTransferService
import com.barkfluff.BarkCloud.net.InsecureHttp
import com.barkfluff.BarkCloud.widgets.WidgetRefresh
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import java.io.File
import okio.Path.Companion.toOkioPath

class BarkCloudApplication : Application(), SingletonImageLoader.Factory {

    /** Общий scope для работ, которые должны завершиться после ухода экрана (например, снятие пина кеша). */
    internal val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var mediaChangeJob: Job? = null
    private var mediaObserver: ContentObserver? = null

    lateinit var globalParam: GlobalParam
        private set

    lateinit var searchHistoryStore: SearchHistoryStore
        private set

    internal lateinit var networkStatus: NetworkStatus
        private set

    internal lateinit var serverConnection: ServerConnection
        private set

    lateinit var grpcManager: GrpcManager
        private set

    lateinit var authRepository: AuthRepository
        private set

    lateinit var authFlowRepository: AuthFlowRepository
        private set

    lateinit var localFileRepository: LocalFileRepository
        private set

    lateinit var fileTransfer: FileTransferService
        private set

    /** Один экземпляр на процесс: им пользуется и [com.barkfluff.BarkCloud.data.upload.UploadWorker]. */
    lateinit var cloudListings: CloudListingCache
        private set

    lateinit var cloudRepository: CloudRepository
        private set

    lateinit var albumRepository: AlbumRepository
        private set

    lateinit var musicRepository: MusicRepository
        private set

    lateinit var dynamicFolderRepository: DynamicFolderRepository
        private set

    lateinit var sharedRepository: SharedRepository
        private set

    lateinit var userRepository: UserRepository
        private set

    lateinit var sessionManager: SessionManager
        private set

    lateinit var fileCacheSettings: FileCacheSettings
        private set

    lateinit var fileCache: FileCacheService
        private set

    lateinit var offlineSettings: OfflineSettings
        private set

    lateinit var offlineLibrary: OfflineLibrary
        private set

    lateinit var offlineSynchronizer: OfflineSynchronizer
        private set

    lateinit var autoUploadSettings: AutoUploadSettings
        private set

    lateinit var uploadQueue: UploadQueueStore
        private set

    lateinit var appLockStore: AppLockStore
        private set

    lateinit var appLockManager: AppLockManager
        private set

    lateinit var vaultStore: VaultStore

    internal lateinit var deviceDeleteStore: DeviceDeleteOperationStore

    internal lateinit var deviceDeleteExecutor: DeviceDeleteExecutor
        private set

    lateinit var androidUpdateRepository: AndroidUpdateRepository
        private set

    override fun onCreate() {
        super.onCreate()
        ServerSettings.init(this)
        globalParam = GlobalParam(this)
        searchHistoryStore = SearchHistoryStore(this, globalParam, { ServerSettings.serverKey }, appScope)
        networkStatus = NetworkStatus(this)
        serverConnection = ServerConnection(appScope, networkStatus.hasNetwork) {
            val config = ServerSettings.config
            ReflectionServerConnectionProbe().check(config, config.filesPort, "barkcloud.files.FilesApi")
                .onSuccess { grpcManager.resetConnectBackoff() }
        }
        grpcManager = GrpcManager(
            globalParam,
            ClientMetadataInterceptor.create(this),
            hasNetwork = { networkStatus.hasNetwork },
            filesInterceptor = FilesConnectionInterceptor(serverConnection),
            onShutdown = serverConnection::channelsClosing,
        )
        networkStatus.observeChanges(serverConnection::networkChanged)
        authRepository = AuthRepository(grpcManager, globalParam)
        authFlowRepository = AuthFlowRepository(grpcManager, globalParam, PendingRegistrationStore(this))
        localFileRepository = LocalFileRepository()
        fileTransfer = FileTransferService(this, grpcManager, InsecureHttp.client)
        cloudListings = CloudListingCache(
            disk = DiskCache.Builder()
                .directory(File(cacheDir, "cloud-listings").toOkioPath())
                .maxSizeBytes(32L * 1024 * 1024)
                .build(),
            journalFile = File(cacheDir, "cloud-listings-journal.json"),
            currentScope = { globalParam.refreshToken?.let { CacheScope(ServerSettings.serverKey, it) } },
            hasNetwork = { networkStatus.hasNetwork },
        )
        globalParam.onSignedIn = { appScope.launch { cloudListings.clear() } }
        cloudRepository = CloudRepository(grpcManager, fileTransfer, cloudListings)
        albumRepository = AlbumRepository(grpcManager, cloudListings)
        musicRepository = MusicRepository(grpcManager)
        dynamicFolderRepository = DynamicFolderRepository(grpcManager, cloudListings)
        sharedRepository = SharedRepository(grpcManager)
        userRepository = UserRepository(grpcManager, fileTransfer, globalParam = globalParam)
        fileCacheSettings = FileCacheSettings(this)
        fileCache = FileCacheService(
            baseDirectory = cacheDir,
            index = RoomFileCacheIndex(BarkCloudDatabase.get(this).fileCacheEntryDao()),
            loader = FileTransferCacheLoader(fileTransfer, cacheDir),
            settings = fileCacheSettings,
            currentScope = ::currentCacheScope,
            offline = createOfflineLibrary(),
        )
        globalParam.onCacheIdentityChanging = { previous, next ->
            fileCache.accountIdentityChanged(ServerSettings.serverKey, previous, next)
            offlineLibrary.files.cancelInFlightLoads()
        }
        globalParam.onCacheIdentityChanged = { previous, next ->
            if (previous == null && next != null) {
                val serverKey = ServerSettings.serverKey
                appScope.launch { fileCache.rebindUnknownAccount(serverKey, next) }
            }
        }
        ServerSettings.onChanged = {
            fileCache.cancelInFlightLoads()
            offlineLibrary.files.cancelInFlightLoads()
            offlineLibrary.scopeChanged()
            serverConnection.serverChanged()
        }
        autoUploadSettings = AutoUploadSettings(this)
        uploadQueue = UploadQueueStore(this)
        vaultStore = VaultStore(this)
        deviceDeleteStore = DeviceDeleteOperationStore(File(filesDir, "device_delete_ops.json"))
        deviceDeleteExecutor = DeviceDeleteExecutor(
            cloud = CloudDeleteAdapter(cloudRepository),
            device = DeviceCopyAdapter(uploadQueue, BarkCloudDatabase.get(this).mediaCloudStateDao()),
            vault = VaultAdapter(vaultStore),
            store = deviceDeleteStore,
            currentScope = ::currentOperationScope,
            hiddenUnlocked = { HiddenDeviceSession.unlocked },
        )
        appScope.launch {
            // Удалённый из облака файл больше не присутствует на устройстве (для всех экранов разом).
            CloudLibraryChanges.events.collect { change ->
                if (change is CloudLibraryChange.FileDeleted) {
                    vaultStore.remove(change.fileId)
                    BarkCloudDatabase.get(this@BarkCloudApplication).mediaCloudStateDao().markCloudFileRemoved(change.fileId)
                }
            }
        }
        sessionManager = SessionManager(
            this,
            authRepository,
            globalParam,
            grpcManager,
            fileCache,
            cloudListings,
            uploadQueue,
            vaultStore,
            searchHistoryStore,
            offlineLibrary,
        )
        appLockStore = AppLockStore(this)
        appLockManager = AppLockManager(appLockStore)
        androidUpdateRepository = AndroidUpdateRepository(this)
        ProcessLifecycleOwner.get().lifecycle.addObserver(appLockManager)
        ProcessLifecycleOwner.get().lifecycle.addObserver(SessionForegroundObserver(appScope) {
            if (networkStatus.hasNetwork) grpcManager.validAccessToken()
            Unit
        })
        ProcessLifecycleOwner.get().lifecycle.addObserver(LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) serverConnection.setForeground(true)
            if (event == Lifecycle.Event.ON_STOP) serverConnection.setForeground(false)
        })
        ProcessLifecycleOwner.get().lifecycle.addObserver(LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) {
                // Выход приложения на передний план сбрасывает лимит dataSync.
                offlineSettings.foregroundLimitReached = false
                appScope.launch { resumeOfflineSync() }
            }
        })
        observeOfflineChanges()
        // Открытие приложения обновляет виджеты, чтобы после входа они не ждали периодического прохода.
        ProcessLifecycleOwner.get().lifecycle.addObserver(LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) WidgetRefresh.refreshNowIfAnyWidget(this)
        })
        appScope.launch {
            fileCache.runStartupSweepIfNeeded()
            observeUploadStartupForSession(
                sessionActive = globalParam.sessionActive,
                readPolicy = { autoUploadSettings.policy },
                initializeQueue = uploadQueue::initialize,
                activeCount = uploadQueue::activeCount,
                activeNonBackupCount = uploadQueue::activeNonBackupCount,
                enqueue = { UploadScheduler.enqueue(this@BarkCloudApplication, userInitiated = false) },
                applyPolicy = { policy -> AutoUploadScheduler.apply(this@BarkCloudApplication, policy) },
            )
        }
        observeMediaStoreChanges()
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components {
                add(CloudImageKeyer(::currentCacheScope))
                add(CloudImageFetcherFactory(fileCache, ::currentCacheScope))
                add(LocalMediaImageKeyer(::currentCacheScope))
                add(LocalMediaImageFetcherFactory(fileCache, ::currentCacheScope, AndroidLocalMediaThumbnailLoader(this@BarkCloudApplication)))
                // Превью используют ту же выбранную TLS-политику, что и upload/download.
                add(OkHttpNetworkFetcherFactory(callFactory = { InsecureHttp.client }))
                add(VideoFrameDecoder.Factory())
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(File(context.cacheDir, "BarkCloudFiles/previews").toOkioPath())
                    .maxSizeBytes(PREVIEW_CACHE_MAX_BYTES)
                    .build()
            }
            .crossfade(true)
            .build()

    override fun onTerminate() {
        mediaObserver?.let(contentResolver::unregisterContentObserver)
        grpcManager.shutdown()
        super.onTerminate()
    }

    /** Создаёт «Доступно офлайн» и возвращает его файлы: их раньше кеша и сети видит [fileCache]. */
    private fun createOfflineLibrary(): FileCacheService {
        val database = OfflineDatabase.create(this)
        offlineSettings = OfflineSettings(this)
        val files = FileCacheService(
            baseDirectory = File(filesDir, "offline"),
            index = OfflineFileIndex(RoomFileCacheIndex(database.fileCacheEntryDao())),
            // Большой файл по медленной сети качается дольше общего таймаута обычных загрузок.
            loader = FileTransferCacheLoader(FileTransferService(this, grpcManager, InsecureHttp.streaming), cacheDir),
            settings = object : FileCachePolicy {
                override val maxCacheBytes = Long.MAX_VALUE
                override val staleMaxAgeMillis = FileCacheSettings.NEVER
                override var lastSweepAtMillis = 0L
            },
            currentScope = { offlineScope() ?: CacheScope(ServerSettings.serverKey, CacheScope.UNKNOWN_ACCOUNT) },
        )
        offlineLibrary = OfflineLibrary(
            dao = database.offlineDao(),
            files = files,
            currentScope = ::offlineScope,
            requestSync = {
                OfflineSyncScheduler.runManual(this)
                OfflineSyncScheduler.apply(this, offlineSettings.policy, changed = false)
            },
            sharingScope = appScope,
        )
        offlineSynchronizer = OfflineSynchronizer(
            library = offlineLibrary,
            remote = CloudOfflineRemote(grpcManager, fileTransfer),
            currentScope = ::offlineScope,
            usableSpaceBytes = filesDir::getUsableSpace,
        )
        return files
    }

    private fun observeOfflineChanges() {
        val processStartedAt = System.currentTimeMillis()
        appScope.launch {
            // Остатки прерванной работы прошлого процесса: ненужные файлы и недокачанные загрузки.
            offlineLibrary.collectGarbage()
            FileTransferCacheLoader.deleteAbandonedDownloads(cacheDir, processStartedAt)
            combine(globalParam.sessionActive, globalParam.identityGeneration) { _, _ -> offlineScope() }
                .collectLatest { scope ->
                    offlineLibrary.scopeChanged()
                    if (scope == null) return@collectLatest
                    offlineLibrary.discardOtherScopes()
                    resumeOfflineSync()
                }
        }
        appScope.launch {
            CloudLibraryChanges.events
                .onEach { if (it is CloudLibraryChange.FileDeleted) offlineLibrary.requireFileCheck(it.fileId) }
                .collectLatest {
                    // Пачка загрузок или удалений даёт одно обновление.
                    delay(OFFLINE_CHANGES_DEBOUNCE_MILLIS)
                    val scope = offlineScope() ?: return@collectLatest
                    if (offlineLibrary.roots(scope).isNotEmpty()) {
                        OfflineSyncScheduler.runBackground(this@BarkCloudApplication, offlineSettings.policy)
                    }
                }
        }
    }

    /** Продолжает незавершённое ручное скачивание и обновляет сохранённое, если оно давно не обновлялось. */
    private suspend fun resumeOfflineSync() {
        val roots = offlineLibrary.roots(offlineScope() ?: return)
        if (roots.isEmpty()) return
        OfflineSyncScheduler.apply(this, offlineSettings.policy, changed = false)
        if (roots.any { it.manual }) OfflineSyncScheduler.runManual(this)
        val now = System.currentTimeMillis()
        val stale = roots.any {
            it.state != OfflineRootState.READY || now - (it.syncedAtMillis ?: 0L) >= OFFLINE_REFRESH_INTERVAL_MILLIS
        }
        if (stale) OfflineSyncScheduler.runBackground(this, offlineSettings.policy)
    }

    private fun observeMediaStoreChanges() {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                super.onChange(selfChange)
                mediaChangeJob?.cancel()
                mediaChangeJob = appScope.launch {
                    delay(2_000)
                    if (autoUploadSettings.enabled) {
                        AutoUploadScheduler.runOnce(this@BarkCloudApplication, autoUploadSettings.policy)
                    }
                }
            }
        }
        mediaObserver = observer
        contentResolver.registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, observer)
        contentResolver.registerContentObserver(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, observer)
    }

    private fun currentCacheScope() = CacheScope(
        serverKey = ServerSettings.serverKey,
        accountId = globalParam.userId ?: CacheScope.UNKNOWN_ACCOUNT,
    )

    /** Канонический сервер и аккаунт для durable-операций; без входа операции недоступны. */
    internal fun currentOperationScope(): CacheScope? {
        val accountId = globalParam.userId?.takeIf { it.isNotBlank() } ?: return null
        return CacheScope(serverKey = ServerSettings.serverKey, accountId = accountId)
    }

    /** Владелец офлайн-данных; после отзыва сессии они закрыты, даже если аккаунт ещё в памяти. */
    internal fun offlineScope(): CacheScope? = if (globalParam.sessionActive.value) currentOperationScope() else null

    private companion object {
        const val OFFLINE_CHANGES_DEBOUNCE_MILLIS = 5_000L
        const val OFFLINE_REFRESH_INTERVAL_MILLIS = 15L * 60 * 1000
        const val PREVIEW_CACHE_MAX_BYTES = 256L * 1024L * 1024L
    }
}
