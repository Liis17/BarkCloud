package com.barkfluff.BarkCloud.ui.gallery

import com.barkfluff.BarkCloud.ui.components.addItemsToAlbums

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import com.barkfluff.BarkCloud.BarkCloudApplication
import com.barkfluff.BarkCloud.data.NotificationPermissionRequests
import com.barkfluff.BarkCloud.data.cloud.CloudRepository
import com.barkfluff.BarkCloud.data.gallery.AutoUploadNetworkPolicy
import com.barkfluff.BarkCloud.data.gallery.AutoUploadScheduler
import com.barkfluff.BarkCloud.data.gallery.AutoUploadSettings
import com.barkfluff.BarkCloud.data.gallery.CloudPresenceChecker
import com.barkfluff.BarkCloud.data.gallery.DeviceMedia
import com.barkfluff.BarkCloud.data.gallery.DeviceMediaStore
import com.barkfluff.BarkCloud.data.gallery.MediaCloudState
import com.barkfluff.BarkCloud.data.gallery.MediaCloudStatus
import com.barkfluff.BarkCloud.data.gallery.DeviceDeleteExecutor
import com.barkfluff.BarkCloud.data.gallery.DeviceDeleteItem
import com.barkfluff.BarkCloud.data.gallery.DeviceDeleteMode
import com.barkfluff.BarkCloud.data.gallery.DeviceDeletePlan
import com.barkfluff.BarkCloud.data.gallery.HiddenDeviceSession
import com.barkfluff.BarkCloud.data.gallery.MediaHasher
import com.barkfluff.BarkCloud.data.gallery.planDeviceCopyCleanup
import com.barkfluff.BarkCloud.data.gallery.planDeviceDelete
import com.barkfluff.BarkCloud.data.gallery.resolveCloudCopies
import com.barkfluff.BarkCloud.data.cloud.CloudCopy
import com.barkfluff.BarkCloud.data.persistence.BarkCloudDatabase
import com.barkfluff.BarkCloud.data.persistence.MediaCloudStateDao
import com.barkfluff.BarkCloud.data.upload.UploadDestination
import com.barkfluff.BarkCloud.data.upload.UploadScheduler
import com.barkfluff.BarkCloud.data.upload.UploadSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class GalleryUiState(
    val permissionGranted: Boolean = false,
    val isLoading: Boolean = false,
    val items: List<DeviceMedia> = emptyList(),
    val selecting: Boolean = false,
    val selected: Set<String> = emptySet(),
    val cloudStates: Map<String, MediaCloudStatus> = emptyMap(),
    val isQueueing: Boolean = false,
    val autoUploadPolicy: AutoUploadNetworkPolicy = AutoUploadNetworkPolicy.OFF,
    val lastAutoUploadCount: Int = 0,
    val snackbar: String? = null,
    val mediaScanSucceeded: Boolean = false,
) {
    val cleanupKnownEmpty: Boolean get() = permissionGranted && mediaScanSucceeded && !isLoading &&
        items.all { cloudStates[it.mediaKey] in setOf(MediaCloudStatus.IN_CLOUD, MediaCloudStatus.NOT_IN_CLOUD, MediaCloudStatus.QUEUED, MediaCloudStatus.UPLOADING) } && reclaimableCount == 0
    val reclaimableCount: Int get() = items.count { cloudStates[it.mediaKey] == MediaCloudStatus.IN_CLOUD }
    val reclaimableBytes: Long get() = items.sumOf {
        if (cloudStates[it.mediaKey] == MediaCloudStatus.IN_CLOUD) it.sizeBytes.coerceAtLeast(0) else 0L
    }
    internal val selectionActions: PhotoSelectionActions get() = photoSelectionActions(selected)
}

class GalleryViewModel(
    private val appContext: Context,
    private val cloudRepository: CloudRepository,
    private val autoUploadSettings: AutoUploadSettings,
) : ViewModel() {

    private val mediaDao: MediaCloudStateDao = BarkCloudDatabase.get(appContext).mediaCloudStateDao()
    private val _state = MutableStateFlow(GalleryUiState())
    val state: StateFlow<GalleryUiState> = _state.asStateFlow()
    private val deletionCoordinator = GalleryDeletionCoordinator(
        scope = viewModelScope,
        deleteCloudFile = cloudRepository::deleteUserMedia,
        onDeviceFilesDeleted = ::onDeviceCopiesDeleted,
        onCloudFileDeleted = ::onCloudFileDeleted,
    )
    internal val deletionState: StateFlow<GalleryDeletionState> = deletionCoordinator.state

    private val presence = CloudPresenceChecker(
        scope = viewModelScope,
        mediaDao = mediaDao,
        hashFile = { media -> withContext(Dispatchers.IO) { MediaHasher.sha256(appContext, media.uri) } },
        presence = { hashes -> cloudRepository.checkFileHashesDetailed(hashes) },
    )
    private val mediaLoadMutex = Mutex()
    private val deviceDeleteExecutor: DeviceDeleteExecutor
        get() = (appContext as BarkCloudApplication).deviceDeleteExecutor

    init {
        _state.update {
            it.copy(
                autoUploadPolicy = autoUploadSettings.policy,
                lastAutoUploadCount = autoUploadSettings.lastUploadedCount,
            )
        }
        viewModelScope.launch {
            mediaDao.observeAll().collectLatest { states ->
                val byId = states.associate { it.mediaKey to it.status }
                _state.update { it.copy(cloudStates = byId) }
            }
        }
    }

    fun onPermissionResult(granted: Boolean) {
        _state.update { it.copy(permissionGranted = granted) }
        if (granted && _state.value.items.isEmpty()) load()
    }

    fun load() {
        viewModelScope.launch {
            reloadAndWait()
        }
    }

    suspend fun reloadAndWait() = mediaLoadMutex.withLock {
        _state.update { it.copy(isLoading = true) }
        try {
            val items = DeviceMediaStore.query(appContext)
            _state.update { it.copy(isLoading = false, items = items, mediaScanSucceeded = true) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            _state.update { it.copy(isLoading = false) }
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(isLoading = false, mediaScanSucceeded = false, snackbar = e.message) }
        }
    }

    fun toggleSelecting() = clearSelection()

    /** Полный выбор, вычисленный жестом диапазона; пустой набор выключает режим выбора. */
    fun setSelection(keys: Set<String>) = _state.update {
        if (deletionState.value.isBusy) return@update it
        it.copy(selecting = keys.isNotEmpty(), selected = keys)
    }

    fun toggle(key: String) = _state.update {
        if (deletionState.value.isBusy) return@update it
        val selection = PhotoSelection(it.selected).toggle(key)
        it.copy(selecting = selection.isSelecting, selected = selection.keys)
    }

    fun removeSelection(keys: Set<String>) = _state.update {
        if (deletionState.value.isBusy) return@update it
        val selection = PhotoSelection(it.selected).remove(keys)
        it.copy(selecting = selection.isSelecting, selected = selection.keys)
    }

    fun clearSelection() = _state.update {
        if (deletionState.value.isBusy) return@update it
        it.copy(selecting = false, selected = emptySet())
    }

    fun uploadSelected() {
        if (deletionState.value.isBusy || _state.value.isQueueing) return
        val selectedDeviceKeys = _state.value.selected
            .filter { it.startsWith(DEVICE_SELECTION_PREFIX) }
            .map { it.removePrefix(DEVICE_SELECTION_PREFIX) }
            .toSet()
        val targets = _state.value.items.filter { it.mediaKey in selectedDeviceKeys }
        if (targets.isEmpty()) return
        _state.update { it.copy(isQueueing = true) }
        viewModelScope.launch {
            val app = appContext as BarkCloudApplication
            var failures = 0
            for (media in targets) {
                val hash = presence.hashOf(media)
                runCatching {
                    app.uploadQueue.enqueue(
                        uri = media.uri,
                        fileName = media.name,
                        source = UploadSource.GALLERY,
                        destination = UploadDestination.SYSTEM_BY_MEDIA_KIND,
                        mediaKey = media.mediaKey,
                        mediaHash = hash,
                    )
                    mediaDao.upsert(mediaState(media, hash, MediaCloudStatus.QUEUED))
                }.onFailure { failures++ }
            }
            if (failures < targets.size) UploadScheduler.enqueue(appContext)
            _state.update {
                it.copy(
                    isQueueing = false,
                    selecting = false,
                    selected = emptySet(),
                    snackbar = if (failures == 0) UPLOAD_QUEUED else UPLOAD_PARTIAL,
                )
            }
        }
    }

    fun setAutoUploadPolicy(policy: AutoUploadNetworkPolicy) {
        autoUploadSettings.policy = policy
        val app = appContext as BarkCloudApplication
        viewModelScope.launch {
            if (policy == AutoUploadNetworkPolicy.OFF) {
                AutoUploadScheduler.disable(appContext)
                app.uploadQueue.pauseBackup()
            } else {
                NotificationPermissionRequests.request()
                app.uploadQueue.resumeBackup()
                AutoUploadScheduler.apply(appContext, policy)
            }
        }
        _state.update {
            it.copy(
                autoUploadPolicy = policy,
                lastAutoUploadCount = autoUploadSettings.lastUploadedCount,
                snackbar = if (policy == AutoUploadNetworkPolicy.OFF) AUTO_UPLOAD_OFF else AUTO_UPLOAD_ON,
            )
        }
    }

    fun refreshAutoUploadPolicy() = _state.update {
        it.copy(
            autoUploadPolicy = autoUploadSettings.policy,
            lastAutoUploadCount = autoUploadSettings.lastUploadedCount,
        )
    }

    fun observeCloudPresence(media: DeviceMedia) {
        presence.request(media)
    }

    /**
     * Перед системным диалогом очистки устройства: подтверждённая (пригодная для действия) облачная
     * копия по хешу. Фото без такой копии не удаляются: «удалить с устройства» сохраняет облако.
     */
    internal suspend fun prepareDeviceCopyDeletion(): DeviceCopyCleanup {
        val localItems = DeviceMediaStore.query(appContext)
        _state.update { it.copy(items = localItems) }
        val items = localItems.filter { _state.value.cloudStates[it.mediaKey] == MediaCloudStatus.IN_CLOUD }
        val copies = resolveCloudCopies(items, hashOf = presence::hashOf, presence = cloudRepository::checkFileHashesDetailed)
        val plan = planDeviceCopyCleanup(items.map { DeviceDeleteItem(it.mediaKey, copies[it.mediaKey] ?: CloudCopy.Unknown) })
        val confirmedKeys = plan.devicePhotos.toSet()
        return DeviceCopyCleanup(items.filter { it.mediaKey in confirmedKeys }, plan.unconfirmed)
    }

    /**
     * План удаления выбранных фото: [DeviceDeleteMode.KEEP_CLOUD] — только с подтверждённой копией,
     * [DeviceDeleteMode.EVERYWHERE] — с устройства и все живые облачные копии. Хеши и состояния
     * перепроверяются здесь же, сразу перед системным подтверждением.
     */
    internal suspend fun prepareDeviceDelete(mode: DeviceDeleteMode, mediaKeys: List<String>): PreparedDeviceDelete {
        val targets = selectedDeviceTargets(mediaKeys)
        val copies = resolveCloudCopies(targets, hashOf = presence::hashOf, presence = cloudRepository::checkFileHashesDetailed)
        val plan = planDeviceDelete(mode, targets.map { DeviceDeleteItem(it.mediaKey, copies[it.mediaKey] ?: CloudCopy.Unknown) })
        val hashes = targets.mapNotNull { item -> presence.hashOf(item)?.let { item.mediaKey to it } }.toMap()
        return PreparedDeviceDelete(plan, hashes)
    }

    /** Операция фиксируется до системного диалога. Без входа в аккаунт не создаётся (возвращает null). */
    internal suspend fun createDeviceDeleteOperation(prepared: PreparedDeviceDelete): String? {
        val app = appContext as BarkCloudApplication
        val scope = app.currentOperationScope() ?: return null
        val vaultIds = app.vaultStore.items().map { it.fileId }.toSet()
        return withContext(Dispatchers.IO) {
            deviceDeleteExecutor.create(scope, prepared.plan, prepared.hashes, vaultIds).id
        }
    }

    internal fun selectedDeviceTargets(mediaKeys: List<String>): List<DeviceMedia> {
        val selectedMediaKeys = mediaKeys.toSet()
        return _state.value.items.filter { it.mediaKey in selectedMediaKeys }
    }

    fun onDeviceCopiesDeleted(mediaKeys: List<String>) {
        val selectedKeys = mediaKeys.map { "$DEVICE_SELECTION_PREFIX$it" }.toSet()
        _state.update {
            val selection = PhotoSelection(it.selected).remove(selectedKeys)
            it.copy(
                items = it.items.filterNot { media -> media.mediaKey in mediaKeys },
                selecting = selection.isSelecting,
                selected = selection.keys,
            )
        }
        viewModelScope.launch {
            mediaKeys.forEach {
                mediaDao.delete(it)
                (appContext as BarkCloudApplication).uploadQueue.cancelLiveForMediaKey(it)
            }
        }
    }

    /** Добавляет выбранные облачные элементы в альбом; возвращает число переданных. */
    suspend fun addCloudSelectionToAlbums(albumIds: List<String>, fileIds: List<String>): Int {
        if (deletionState.value.isBusy || fileIds.isEmpty()) return 0
        (appContext as BarkCloudApplication).albumRepository.addItemsToAlbums(albumIds, fileIds)
        _state.update { it.copy(selected = emptySet(), selecting = false) }
        return fileIds.size
    }

    suspend fun addFavorites(fileIds: List<String>, remove: Boolean = false): Set<String> {
        if (deletionState.value.isBusy) return emptySet()
        val added = linkedSetOf<String>()
        fileIds.forEach { fileId ->
            try {
                if (remove) cloudRepository.removeFavorite(fileId) else cloudRepository.addFavorite(fileId)
                added += fileId
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                // Ошибочные элементы остаются выбранными для повтора.
            }
        }
        return added
    }

    internal fun beginSystemDelete(pending: PendingPhotoDelete): Boolean =
        !_state.value.isQueueing && deletionCoordinator.beginSystemConfirmation(pending)

    internal fun abortSystemDelete() = deletionCoordinator.abortSystemConfirmation()

    /**
     * Ответ системы. Облачные копии удаляются только после подтверждения и только для плана,
     * которому соответствует запрос; отказ оставляет облако нетронутым.
     */
    internal fun completeSystemDelete(pending: PendingPhotoDelete, approved: Boolean) {
        val operationId = pending.operationId
        if (operationId != null) {
            // Операция записана до диалога; одобрение фиксируется до облачных вызовов, отказ снимает её.
            viewModelScope.launch {
                withContext(Dispatchers.IO) {
                    if (approved) {
                        deviceDeleteExecutor.approve(operationId)
                        deviceDeleteExecutor.runCloud(operationId, allowHidden = HiddenDeviceSession.unlocked)
                    } else {
                        deviceDeleteExecutor.deny(operationId)
                    }
                }
            }
        }
        deletionCoordinator.completeSystemConfirmation(pending, approved)
    }

    internal fun deleteCloudOnly(fileIds: List<String>, totalCount: Int = fileIds.size): Boolean {
        if (_state.value.isQueueing) return false
        return deletionCoordinator.deleteCloudOnly(
            PendingPhotoDelete(
                deviceMediaKeys = emptyList(),
                cloudFileIds = fileIds,
                totalCount = totalCount,
            ),
        )
    }

    internal suspend fun deleteCloudFromViewer(fileId: String): Boolean {
        if (_state.value.isQueueing || deletionState.value.isBusy) return false
        val result = CompletableDeferred<Boolean>()
        val started = deletionCoordinator.deleteCloudOnly(
            PendingPhotoDelete(
                deviceMediaKeys = emptyList(),
                cloudFileIds = listOf(fileId),
                totalCount = 1,
            ),
        ) { deletedCount -> result.complete(deletedCount == 1) }
        if (!started) return false
        return result.await()
    }

    internal fun acknowledgeDeletedCloudIds(ids: Set<String>) = deletionCoordinator.acknowledgeDeletedCloudIds(ids)

    internal fun acknowledgeDeleteResult(id: Int) = deletionCoordinator.acknowledgeResult(id)

    private fun onCloudFileDeleted(fileId: String) {
        val key = "$CLOUD_SELECTION_PREFIX$fileId"
        _state.update {
            val selection = PhotoSelection(it.selected).remove(setOf(key))
            it.copy(selecting = selection.isSelecting, selected = selection.keys)
        }
    }

    private fun mediaState(media: DeviceMedia, hash: String?, status: MediaCloudStatus): MediaCloudState =
        MediaCloudState(
            mediaKey = media.mediaKey,
            mediaId = media.id,
            isVideo = media.isVideo,
            dateModifiedSeconds = media.dateModifiedSeconds,
            sizeBytes = media.sizeBytes,
            hash = hash,
            status = status,
            cloudFileId = null,
        )

    fun snackbarShown() = _state.update { it.copy(snackbar = null) }

    companion object {
        private const val UPLOAD_QUEUED = "Загрузка поставлена в очередь"
        private const val UPLOAD_PARTIAL = "Часть файлов не удалось поставить в очередь"
        private const val AUTO_UPLOAD_ON = "Автозагрузка включена"
        private const val AUTO_UPLOAD_OFF = "Автозагрузка отключена"

        fun factory(): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
                val app = extras[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY]
                    as BarkCloudApplication
                return GalleryViewModel(app, app.cloudRepository, app.autoUploadSettings) as T
            }
        }
    }
}

/** Кандидаты очистки устройства: подтверждённые копии и число фото, чью копию сервер не подтвердил. */
internal data class DeviceCopyCleanup(val confirmed: List<DeviceMedia>, val unconfirmed: Int)

/** Подготовленное удаление фото устройства: план и хеши, без состояния в полях ViewModel. */
internal data class PreparedDeviceDelete(val plan: DeviceDeletePlan, val hashes: Map<String, String>)
