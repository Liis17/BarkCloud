package com.barkfluff.BarkCloud.ui.gallery

import com.barkfluff.BarkCloud.ui.components.rememberLocalCopyDeleter
import com.barkfluff.BarkCloud.ui.components.rememberNoticeHostState

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.BackHandler
import androidx.activity.result.IntentSenderRequest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.LibraryAdd
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import com.barkfluff.BarkCloud.ui.components.PullRefreshHaptics
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import barkcloud.users.UsersApiOuterClass.User
import com.barkfluff.BarkCloud.BarkCloudApplication
import com.barkfluff.BarkCloud.R
import com.barkfluff.BarkCloud.net.FileTransferService
import com.barkfluff.BarkCloud.data.cloud.AlbumCard
import com.barkfluff.BarkCloud.data.cloud.CloudMediaKind
import com.barkfluff.BarkCloud.data.cloud.MediaAsset
import com.barkfluff.BarkCloud.data.gallery.DeviceDeleteMode
import com.barkfluff.BarkCloud.data.gallery.DeviceDeletePlan
import com.barkfluff.BarkCloud.data.gallery.DeviceMedia
import com.barkfluff.BarkCloud.data.gallery.MediaCloudStatus
import com.barkfluff.BarkCloud.ui.components.CloudAlbumPickerDialog
import com.barkfluff.BarkCloud.ui.common.CloudRetryMessage
import com.barkfluff.BarkCloud.ui.components.CloudMediaViewer
import com.barkfluff.BarkCloud.ui.components.loadAllAlbumsOrShowError
import com.barkfluff.BarkCloud.ui.components.ViewerPagination
import com.barkfluff.BarkCloud.ui.components.CloudMediaTransitionLayout
import com.barkfluff.BarkCloud.ui.components.RefreshContentSurface
import com.barkfluff.BarkCloud.ui.components.RefreshIndicator
import com.barkfluff.BarkCloud.ui.components.contentSurfaceTopPx
import com.barkfluff.BarkCloud.ui.components.MediaThumb
import com.barkfluff.BarkCloud.ui.components.RemoteImage
import com.barkfluff.BarkCloud.ui.components.mediaDateSections
import com.barkfluff.BarkCloud.ui.media.MediaCell
import com.barkfluff.BarkCloud.ui.selection.SelectionAction
import com.barkfluff.BarkCloud.ui.selection.SelectionActionBar
import com.barkfluff.BarkCloud.ui.selection.dragSelection
import com.barkfluff.BarkCloud.ui.selection.rememberSelectionSharer
import com.barkfluff.BarkCloud.ui.selection.rememberDragSelection
import com.barkfluff.BarkCloud.ui.selection.viewportBounds
import com.barkfluff.BarkCloud.ui.selection.visibleCells
import com.barkfluff.BarkCloud.ui.media.MediaGridViewModel
import com.barkfluff.BarkCloud.ui.theme.BarkMotion
import com.barkfluff.BarkCloud.ui.upload.UploadQueueUiState
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.outlined.DateRange
import androidx.compose.material3.ModalBottomSheet
import java.text.DateFormat
import java.util.Date
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.launch
import kotlin.math.min

private fun requiredMediaPermissions(): Array<String> =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
    } else {
        arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

internal val pendingPhotoDeleteSaver = listSaver<PendingPhotoDelete?, Any>(
    save = { pending ->
        if (pending == null) emptyList() else listOf(
            ArrayList(pending.deviceMediaKeys),
            ArrayList(pending.cloudFileIds),
            pending.totalCount,
            pending.accountReclaim,
        )
    },
    restore = { saved ->
        if (saved.isEmpty()) null else PendingPhotoDelete(
            deviceMediaKeys = saved[0] as List<String>,
            cloudFileIds = saved[1] as List<String>,
            totalCount = saved[2] as Int,
            accountReclaim = saved[3] as Boolean,
        )
    },
)

private enum class AccountMenuDestination {
    SETTINGS,
    UPLOADS,
    CLEANUP,
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun GalleryScreen(
    uploadState: UploadQueueUiState,
    onOpenSettings: () -> Unit,
    onOpenUploads: () -> Unit,
    onOpenCleanup: () -> Unit,
    onSelectingChange: (Boolean) -> Unit = {},
    viewModel: GalleryViewModel = viewModel(factory = GalleryViewModel.factory()),
    statusBarInsetConsumed: Boolean = false,
    scrollRequest: Int = 0,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val deletionState by viewModel.deletionState.collectAsStateWithLifecycle()
    val photos: MediaGridViewModel = viewModel(key = "cloud-photos", factory = MediaGridViewModel.factory(CloudMediaKind.PHOTO))
    val videos: MediaGridViewModel = viewModel(key = "cloud-videos", factory = MediaGridViewModel.factory(CloudMediaKind.VIDEO))
    val cloudPhotos by photos.state.collectAsStateWithLifecycle()
    val cloudVideos by videos.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val app = context.applicationContext as BarkCloudApplication
    val isOnline by app.networkStatus.isOnline.collectAsStateWithLifecycle()
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val permissions = remember { requiredMediaPermissions() }
    val snackbarHostState = rememberNoticeHostState()
    val gridState = rememberLazyGridState()
    val pullToRefreshState = rememberPullToRefreshState()
    var viewer by remember { mutableStateOf<DeviceMedia?>(null) }
    var cloudViewer by remember { mutableStateOf<MediaAsset?>(null) }
    var deleteDialogOpen by remember { mutableStateOf(false) }
    var deviceConfirm by remember { mutableStateOf<DeviceDeleteConfirm?>(null) }
    var albumPick by remember { mutableStateOf<List<AlbumCard>?>(null) }
    var loadingAlbums by remember { mutableStateOf(false) }
    var pendingDelete by rememberSaveable(stateSaver = pendingPhotoDeleteSaver) {
        mutableStateOf<PendingPhotoDelete?>(null)
    }
    var datesOpen by remember { mutableStateOf(false) }
    var accountDialogOpen by remember { mutableStateOf(false) }
    var pendingNavigation by remember { mutableStateOf<AccountMenuDestination?>(null) }
    var profile by remember { mutableStateOf<User?>(null) }
    var storageInfo by remember { mutableStateOf<FileTransferService.StorageInfo?>(null) }
    var storageLoading by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    var refreshQueued by remember { mutableStateOf(false) }
    var dragSelecting by remember { mutableStateOf(false) }
    var selectionToolbarHeightPx by remember { mutableStateOf(0) }
    val sharer = rememberSelectionSharer()

    val timeline = remember(cloudPhotos.items, cloudVideos.items) {
        (cloudPhotos.items + cloudVideos.items).distinctBy { it.id }.map { PhotoTimelineItem.Cloud(it) }
            .sortedByDescending { it.dateMillis }
    }
    val dateSections = remember(timeline) { mediaDateSections(timeline) { it.dateMillis } }
    val cloudAssets = remember(timeline) { timeline.mapNotNull { (it as? PhotoTimelineItem.Cloud)?.asset } }
    val selectedDeviceMediaKeys = state.selected
        .filter { it.startsWith(DEVICE_SELECTION_PREFIX) }
        .map { it.removePrefix(DEVICE_SELECTION_PREFIX) }
    val selectedCloudIds = state.selected
        .filter { it.startsWith(CLOUD_SELECTION_PREFIX) }
        .map { it.removePrefix(CLOUD_SELECTION_PREFIX) }

    val selectableKeys = remember(dateSections) { dateSections.flatMap { section -> section.items.map { it.key } } }
    val timelineByKey = remember(timeline) { timeline.associateBy { it.key } }
    val dragController = rememberDragSelection(
        orderedKeys = selectableKeys,
        selected = state.selected,
        onSelectionChange = viewModel::setSelection,
        visibleCells = { gridState.visibleCells() },
        viewport = { gridState.viewportBounds(bottomInsetPx = selectionToolbarHeightPx.toFloat()) },
        scrollBy = { gridState.scrollBy(it) },
        onDragActiveChange = { dragSelecting = it },
    )

    fun requestRefresh() {
        if (deletionState.isBusy || dragSelecting) return
        if (refreshing) {
            refreshQueued = true
            return
        }
        refreshing = true
        scope.launch {
            try {
                do {
                    refreshQueued = false
                    coroutineScope {
                        val local = async { if (state.permissionGranted) viewModel.reloadAndWait() }
                        val cloudPhotosReload = async { photos.reloadAndWait() }
                        val cloudVideosReload = async { videos.reloadAndWait() }
                        local.await()
                        cloudPhotosReload.await()
                        cloudVideosReload.await()
                    }
                } while (refreshQueued)
            } finally {
                refreshing = false
            }
        }
    }

    val statusBarHeight = if (statusBarInsetConsumed) 0.dp
        else androidx.compose.foundation.layout.WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val statusBarHeightPx = with(density) { statusBarHeight.toPx() }
    val headerHeight = statusBarHeight + 64.dp
    val headerHeightPx = with(density) { headerHeight.toPx() }
    val maxHeaderCollapsePx = headerHeightPx
    val pullThresholdPx = with(density) { PullToRefreshDefaults.PositionalThreshold.toPx() }
    var headerCollapsePx by rememberSaveable { mutableStateOf(0f) }
    LaunchedEffect(maxHeaderCollapsePx) { headerCollapsePx = headerCollapsePx.coerceAtMost(maxHeaderCollapsePx) }
    var handledScroll by remember { mutableIntStateOf(scrollRequest) }
    LaunchedEffect(scrollRequest) {
        if (handledScroll != scrollRequest) {
            handledScroll = scrollRequest
            gridState.animateScrollToItem(0)
            headerCollapsePx = 0f
        }
    }
    var columnOverride by rememberSaveable { mutableIntStateOf(0) }
    val paginationSectionSizes by rememberUpdatedState(remember(dateSections) { dateSections.map { it.items.size } })
    var dateHeadingHeightPx by remember { mutableIntStateOf(0) }
    LaunchedEffect(gridState, photos, videos) {
        snapshotFlow {
            val layout = gridState.layoutInfo
            val last = layout.visibleItemsInfo.lastOrNull()
            val columns = columnOverride.takeIf { it > 0 }
                ?: (layout.viewportSize.width / with(density) { 120.dp.toPx() }).toInt().coerceAtLeast(1)
            val cellHeight = layout.visibleItemsInfo.firstOrNull { it.size.height == it.size.width }?.size?.height
                ?: (layout.viewportSize.width / columns)
            val remaining = if (last != null) galleryRemainingPx(
                paginationSectionSizes, columns, last.index,
                last.offset.y + last.size.height - layout.viewportEndOffset + layout.afterContentPadding,
                cellHeight, dateHeadingHeightPx,
            ) else Int.MAX_VALUE
            Triple(
                remaining <= 500 && paginationSectionSizes.isNotEmpty() && !deletionState.isBusy && !refreshing &&
                    !cloudPhotos.isLoading && !cloudVideos.isLoading,
                cloudPhotos.items.size,
                cloudVideos.items.size,
            )
        }.collect { (nearEnd, _, _) ->
            if (nearEnd) {
                if (cloudPhotos.canLoadMore && !cloudPhotos.isLoadingMore) photos.loadMore()
                if (cloudVideos.canLoadMore && !cloudVideos.isLoadingMore) videos.loadMore()
            }
        }
    }

    val headerScrollConnection = remember(gridState, maxHeaderCollapsePx) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                val delta = available.y
                if (delta < 0f) {
                    val consumed = min(-delta, maxHeaderCollapsePx - headerCollapsePx)
                    if (consumed > 0f) {
                        headerCollapsePx += consumed
                        return Offset(0f, -consumed)
                    }
                } else if (delta > 0f) {
                    val consumed = min(delta, headerCollapsePx)
                    if (consumed > 0f) {
                        headerCollapsePx -= consumed
                        return Offset(0f, consumed)
                    }
                }
                return Offset.Zero
            }

            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource,
            ): Offset {
                if (available.y <= 0f || gridState.canScrollBackward) return Offset.Zero
                val expanded = min(available.y, headerCollapsePx)
                if (expanded <= 0f) return Offset.Zero
                headerCollapsePx -= expanded
                return Offset(0f, expanded)
            }
        }
    }

    LaunchedEffect(Unit) {
        runCatching { app.userRepository.getUser() }.onSuccess { profile = it }
    }
    LaunchedEffect(accountDialogOpen) {
        if (accountDialogOpen) {
            viewModel.refreshAutoUploadPolicy()
            storageLoading = true
            storageInfo = null
            runCatching { app.fileTransfer.storageInfo() }.onSuccess {
                storageInfo = it
            }
            storageLoading = false
        }
    }
    LaunchedEffect(accountDialogOpen, pendingNavigation) {
        if (!accountDialogOpen && pendingNavigation != null) {
            val destination = pendingNavigation
            pendingNavigation = null
            when (destination) {
                AccountMenuDestination.SETTINGS -> onOpenSettings()
                AccountMenuDestination.UPLOADS -> onOpenUploads()
                AccountMenuDestination.CLEANUP -> onOpenCleanup()
                null -> Unit
            }
        }
    }
    LaunchedEffect(isOnline) {
        if (isOnline) {
            photos.reload()
            videos.reload()
        } else {
            photos.loadIfNeeded()
            videos.loadIfNeeded()
        }
    }
    LaunchedEffect(cloudPhotos.snackbar) {
        cloudPhotos.snackbar?.let { snackbarHostState.showSnackbar(it); photos.snackbarShown() }
    }
    LaunchedEffect(cloudVideos.snackbar) {
        cloudVideos.snackbar?.let { snackbarHostState.showSnackbar(it); videos.snackbarShown() }
    }
    LaunchedEffect(state.snackbar) {
        state.snackbar?.let { snackbarHostState.showSnackbar(it); viewModel.snackbarShown() }
    }
    LaunchedEffect(deletionState.deletedCloudIds) {
        val deletedIds = deletionState.deletedCloudIds
        if (deletedIds.isNotEmpty()) {
            photos.removeItems(deletedIds)
            videos.removeItems(deletedIds)
            viewModel.acknowledgeDeletedCloudIds(deletedIds)
        }
    }
    LaunchedEffect(deletionState.results.firstOrNull()?.id) {
        val result = deletionState.results.firstOrNull() ?: return@LaunchedEffect
        val message = if (result.accountReclaim) {
            context.getString(R.string.gallery_device_copies_deleted, result.deletedCount)
        } else {
            context.getString(R.string.gallery_delete_result, result.deletedCount, result.totalCount)
        }
        snackbarHostState.showSnackbar(message)
        viewModel.acknowledgeDeleteResult(result.id)
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { result -> viewModel.onPermissionResult(result.values.all { it }) }
    val deleteLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        val pending = pendingDelete
        pendingDelete = null
        if (pending != null) {
            viewModel.completeSystemDelete(pending, result.resultCode == Activity.RESULT_OK)
        }
    }

    fun launchSystemDelete(
        pending: PendingPhotoDelete,
        uris: List<android.net.Uri>,
    ) {
        if (uris.isEmpty() || !viewModel.beginSystemDelete(pending)) return
        try {
            val request = MediaStore.createDeleteRequest(context.contentResolver, uris)
            pendingDelete = pending
            deleteLauncher.launch(IntentSenderRequest.Builder(request.intentSender).build())
        } catch (e: Exception) {
            pendingDelete = null
            viewModel.abortSystemDelete()
            scope.launch { snackbarHostState.showSnackbar(e.message ?: context.getString(R.string.common_error_generic)) }
        }
    }

    /** План проверяется сейчас (хеши и облако), число копий показывается до системного диалога. */
    fun beginDeviceDelete(mode: DeviceDeleteMode, deviceMediaKeys: List<String>, cloudIds: List<String>) {
        scope.launch {
            val prepared = viewModel.prepareDeviceDelete(mode, deviceMediaKeys)
            val plan = prepared.plan
            if (plan.devicePhotos.isEmpty()) {

                snackbarHostState.showSnackbar(context.getString(R.string.device_delete_nothing))
                return@launch
            }
            deviceConfirm = DeviceDeleteConfirm(prepared, cloudIds)
        }
    }

    val localCopies = rememberLocalCopyDeleter()

    /** Облачное удаление сначала удаляет копии на устройстве, иначе автозагрузка вернёт их в облако. */
    fun deleteCloudOnly(fileIds: List<String>) {
        scope.launch { if (localCopies.deleteLocalCopiesFirst(fileIds)) viewModel.deleteCloudOnly(fileIds) }
    }

    LaunchedEffect(Unit) {
        val permissionGranted = permissions.all {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }
        if (permissionGranted) viewModel.onPermissionResult(true) else permissionLauncher.launch(permissions)
    }
    BackHandler(enabled = state.selecting) { viewModel.clearSelection() }
    // Во время выделения нижние вкладки скрываются, их место занимает панель действий.
    LaunchedEffect(state.selecting) { onSelectingChange(state.selecting) }

    val profileName = profile?.let { listOf(it.firstName, it.lastName).filter(String::isNotBlank).joinToString(" ") }
        ?.takeIf { it.isNotBlank() }
        ?: profile?.username
    val avatarUrl = profile?.let { it.profilePicture.ifEmpty { it.profilePicturePreview }.ifEmpty { null } }
    CloudMediaTransitionLayout(cloudViewer?.id) {
    Box(
        Modifier.fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        // Шапка выбора рисуется поверх сетки: подложка не сдвигается при входе в выбор, иначе ряды
        // уезжают из-под пальца и протягивание захватывает лишний ряд.
        val header: @Composable () -> Unit = {
            GalleryHeader(
                height = headerHeight,
                avatarUrl = avatarUrl,
                uploadActive = uploadState.isActive,
                uploadProgress = uploadState.progress,
                onAccount = { accountDialogOpen = true },
                onDates = if (dateSections.size > 1) ({ datesOpen = true }) else null,
                selecting = state.selecting,
                selectedCount = state.selected.size,
                onClearSelection = viewModel::clearSelection,
                enabled = !deletionState.isBusy,
                modifier = Modifier.align(Alignment.TopCenter).graphicsLayer {
                    translationY = if (state.selecting) 0f else -headerCollapsePx
                },
            )
        }
        if (!state.selecting) header()

        PullRefreshHaptics(pullToRefreshState, refreshing)
        PullToRefreshBox(
            state = pullToRefreshState,
            isRefreshing = refreshing,
            onRefresh = ::requestRefresh,
            modifier = Modifier.fillMaxSize().nestedScroll(headerScrollConnection),
            indicator = {
                RefreshIndicator(
                    pullProgress = { pullToRefreshState.distanceFraction },
                    isRefreshing = refreshing,
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = statusBarHeight),
                    gapHeightPx = {
                        headerHeightPx - statusBarHeightPx - headerCollapsePx +
                            pullThresholdPx * pullToRefreshState.distanceFraction
                    },
                )
            },
        ) {
            RefreshContentSurface(
                modifier = Modifier.fillMaxSize(),
                topOffsetPx = {
                    contentSurfaceTopPx(
                        headerHeightPx = headerHeightPx,
                        collapsedHeaderPx = headerCollapsePx,
                    )
                },
                pullOffsetPx = { pullThresholdPx * pullToRefreshState.distanceFraction },
            ) {
                LazyVerticalGrid(
                    columns = if (columnOverride == 0) GridCells.Adaptive(120.dp) else GridCells.Fixed(columnOverride),
                    modifier = Modifier.fillMaxSize().galleryZoom(state.selecting, { columnOverride }) {
                        columnOverride = it
                    }.dragSelection(dragController) { key ->
                        if (!deletionState.isBusy) {
                            if (state.selecting) {
                                viewModel.toggle(key)
                            } else when (val item = timelineByKey[key]) {
                                is PhotoTimelineItem.Device -> viewer = item.media
                                is PhotoTimelineItem.Cloud -> cloudViewer = item.asset
                                null -> Unit
                            }
                        }
                    },
                    state = gridState,
                    userScrollEnabled = !dragSelecting,
                    contentPadding = PaddingValues(
                        bottom = 20.dp + if (state.selecting) with(density) { selectionToolbarHeightPx.toDp() } else 0.dp,
                    ),
                ) {
                    if (!refreshing && timeline.isEmpty() && (cloudPhotos.isLoading || cloudVideos.isLoading)) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                                LoadingIndicator()
                            }
                        }
                    }
                    dateSections.forEach { section ->
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Text(
                                section.title,
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.fillMaxWidth()
                                    .onSizeChanged { dateHeadingHeightPx = it.height }
                                    .clickable(enabled = !deletionState.isBusy) {
                                        val keys = section.items.map { it.key }
                                        viewModel.setSelection(
                                            if (state.selected.containsAll(keys)) state.selected - keys.toSet()
                                            else state.selected + keys,
                                        )
                                    }
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                            )
                        }
                        items(section.items, key = { it.key }) { item ->
                            when (item) {
                                is PhotoTimelineItem.Device -> GalleryCell(
                                    media = item.media,
                                    selecting = state.selecting,
                                    selected = item.key in state.selected,
                                    cloudStatus = state.cloudStates[item.media.mediaKey],
                                    onAppear = { viewModel.observeCloudPresence(item.media) },
                                )
                                is PhotoTimelineItem.Cloud -> MediaCell(
                                    asset = item.asset,
                                    selecting = state.selecting,
                                    selected = item.key in state.selected,
                                )
                            }
                        }
                    }
                    cloudPhotos.listErrorRes?.let { errorRes ->
                        item(key = "cloud-photos-error", span = { GridItemSpan(maxLineSpan) }) {
                            CloudRetryMessage(errorRes, photos::retry, Modifier.fillMaxWidth().padding(8.dp))
                        }
                    }
                    cloudVideos.listErrorRes?.let { errorRes ->
                        item(key = "cloud-videos-error", span = { GridItemSpan(maxLineSpan) }) {
                            CloudRetryMessage(errorRes, videos::retry, Modifier.fillMaxWidth().padding(8.dp))
                        }
                    }
                    if (timeline.isEmpty() && !cloudPhotos.isLoading && !cloudVideos.isLoading &&
                        cloudPhotos.listErrorRes == null && cloudVideos.listErrorRes == null
                    ) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Text(stringResource(R.string.photos_empty), modifier = Modifier.padding(24.dp))
                        }
                    }

                }
            }
        }

        if (state.selecting) header()

        AnimatedVisibility(
            visible = state.selecting,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = slideInVertically(BarkMotion.spatial()) { it } + fadeIn(BarkMotion.effect()),
            exit = ExitTransition.None,
        ) {
            GallerySelectionToolbar(
                modifier = Modifier.onSizeChanged { selectionToolbarHeightPx = it.height }
                    .windowInsetsPadding(WindowInsets.navigationBars),
                actions = state.selectionActions,
                isBusy = deletionState.isBusy || state.isQueueing || loadingAlbums,
                isQueueing = state.isQueueing,
                isSharing = sharer.isPreparing,
                isLoadingAlbums = loadingAlbums,
                onShare = {
                    sharer.share(
                        cloud = selectedCloudIds.mapNotNull { id -> (timelineByKey["$CLOUD_SELECTION_PREFIX$id"] as? PhotoTimelineItem.Cloud)?.asset },
                        device = viewModel.selectedDeviceTargets(selectedDeviceMediaKeys),
                    )
                },
                onUpload = viewModel::uploadSelected,
                onAlbum = {
                    scope.launch {
                        loadingAlbums = true
                        try { albumPick = loadAllAlbumsOrShowError(app.albumRepository, app, snackbarHostState) }
                        finally { loadingAlbums = false }
                    }
                },
                onFavorite = {
                    scope.launch {
                        val added = viewModel.addFavorites(selectedCloudIds)
                        viewModel.removeSelection(added.map { "$CLOUD_SELECTION_PREFIX$it" }.toSet())
                        snackbarHostState.showSnackbar(
                            context.getString(R.string.gallery_favorite_result, added.size, selectedCloudIds.size),
                        )
                    }
                },
                onDelete = { deleteDialogOpen = true },
            )
        }

        if (state.isQueueing) {
            Box(
                Modifier.fillMaxSize().background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.35f)),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    LoadingIndicator()
                    Text(
                        text = stringResource(R.string.share_staging),
                        color = Color.White,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }
            }
        }
    }

    albumPick?.let { choices ->
        CloudAlbumPickerDialog(
            albums = choices,
            enabled = !deletionState.isBusy,
            onPick = { picked ->
                albumPick = null
                scope.launch {
                    val added = viewModel.addCloudSelectionToAlbums(picked.map { it.id }, selectedCloudIds)
                    if (added > 0) snackbarHostState.showSnackbar(context.getString(R.string.viewer_album_added))
                }
            },
            onDismiss = { albumPick = null },
        )
    }

    deviceConfirm?.let { confirm ->
        val plan = confirm.prepared.plan
        AlertDialog(
            onDismissRequest = { deviceConfirm = null },
            title = { Text(stringResource(R.string.gallery_delete_selected_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        if (plan.mode == DeviceDeleteMode.KEEP_CLOUD) {
                            stringResource(R.string.device_confirm_keep_cloud, plan.devicePhotos.size)
                        } else {
                            stringResource(R.string.device_confirm_everywhere, plan.devicePhotos.size, plan.cloudCopyCount)
                        },
                    )
                    if (plan.skipped.isNotEmpty()) Text(stringResource(R.string.device_confirm_skipped, plan.skipped.size))
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    deviceConfirm = null
                    scope.launch {
                        val operationId = viewModel.createDeviceDeleteOperation(confirm.prepared)
                        if (operationId == null) {
                            snackbarHostState.showSnackbar(context.getString(R.string.device_op_login))
                            return@launch
                        }
                        val targets = viewModel.selectedDeviceTargets(plan.devicePhotos)
                        launchSystemDelete(
                            PendingPhotoDelete(
                                deviceMediaKeys = plan.devicePhotos,
                                cloudFileIds = confirm.cloudIds,
                                totalCount = plan.devicePhotos.size + confirm.cloudIds.size,
                                operationId = operationId,
                            ),
                            targets.map { it.uri },
                        )
                    }
                }) { Text(stringResource(R.string.common_delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { deviceConfirm = null }) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }

    if (deleteDialogOpen) {
        AlertDialog(
            onDismissRequest = { deleteDialogOpen = false },
            title = { Text(stringResource(R.string.gallery_delete_selected_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    photoDeleteActions(state.selectionActions).forEach { action ->
                        TextButton(
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !deletionState.isBusy,
                            onClick = {
                                deleteDialogOpen = false
                                when (action) {
                                    PhotoDeleteAction.DEVICE -> beginDeviceDelete(
                                        DeviceDeleteMode.KEEP_CLOUD,
                                        selectedDeviceMediaKeys,
                                        emptyList(),
                                    )
                                    PhotoDeleteAction.CLOUD -> deleteCloudOnly(selectedCloudIds)
                                    PhotoDeleteAction.BOTH -> beginDeviceDelete(
                                        DeviceDeleteMode.EVERYWHERE,
                                        selectedDeviceMediaKeys,
                                        selectedCloudIds,
                                    )
                                }
                            },
                        ) {
                            Text(
                                when (action) {
                                    PhotoDeleteAction.DEVICE -> stringResource(R.string.gallery_delete_device_count, state.selectionActions.deviceCount)
                                    PhotoDeleteAction.CLOUD -> stringResource(R.string.gallery_delete_cloud_count, state.selectionActions.cloudCount)
                                    PhotoDeleteAction.BOTH -> stringResource(R.string.gallery_delete_both_count, state.selectionActions.deleteCount)
                                },
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { deleteDialogOpen = false }) { Text(stringResource(R.string.common_cancel)) }
            },
        )
    }

    if (datesOpen) {
        val formatter = remember { DateFormat.getDateInstance(DateFormat.LONG) }
        val headings = remember(dateSections) {
            dateSections.runningFold(0) { index, section -> index + 1 + section.items.size }
        }
        ModalBottomSheet(onDismissRequest = { datesOpen = false }) {
            Text(stringResource(R.string.gallery_dates), Modifier.padding(16.dp), style = MaterialTheme.typography.titleLarge)
            LazyColumn {
                items(dateSections.size) { index ->
                    Text(
                        formatter.format(Date(dateSections[index].items.first().dateMillis)),
                        Modifier.fillMaxWidth().clickable {
                            datesOpen = false
                            scope.launch { gridState.scrollToItem(headings[index]) }
                        }.padding(horizontal = 24.dp, vertical = 16.dp),
                    )
                }
            }
        }
    }
    if (accountDialogOpen) {
        GalleryAccountDialog(
            displayName = profileName,
            username = profile?.username,
            avatarUrl = avatarUrl,
            storageInfo = storageInfo,
            storageLoading = storageLoading,
            uploadState = uploadState,
            reclaimableBytes = state.reclaimableBytes,
            onOpenUploads = { accountDialogOpen = false; pendingNavigation = AccountMenuDestination.UPLOADS },
            onFreeDeviceSpace = { accountDialogOpen = false; pendingNavigation = AccountMenuDestination.CLEANUP },
            onOpenSettings = { accountDialogOpen = false; pendingNavigation = AccountMenuDestination.SETTINGS },
            onDismiss = { accountDialogOpen = false },
        )
    }

    CloudMediaViewer(
        assets = cloudAssets,
        selectedAsset = cloudViewer,
        onDismiss = { cloudViewer = null },
        pagination = ViewerPagination(
            hasMore = cloudPhotos.canLoadMore || cloudVideos.canLoadMore,
            pagesCompleted = cloudPhotos.pagesCompleted + cloudVideos.pagesCompleted,
            isLoading = cloudPhotos.isLoadingMore || cloudVideos.isLoadingMore,
        ),
        onDelete = { item ->
            if (!viewModel.deleteCloudFromViewer(item.id)) throw IllegalStateException()
        },
        onPageNearEnd = {
            if (cloudPhotos.canLoadMore && !cloudPhotos.isLoadingMore) photos.loadMore()
            if (cloudVideos.canLoadMore && !cloudVideos.isLoadingMore) videos.loadMore()
        },
    )
    }
    DeviceMediaViewer(
        items = listOfNotNull(viewer),
        selected = viewer,
        onDismiss = { viewer = null },
    )
}

@Composable
internal fun GalleryHeader(
    height: androidx.compose.ui.unit.Dp,
    avatarUrl: String?,
    uploadActive: Boolean = false,
    uploadProgress: Float = 0f,
    onAccount: () -> Unit,
    onDates: (() -> Unit)? = null,
    selecting: Boolean = false,
    selectedCount: Int = 0,
    onClearSelection: () -> Unit = {},
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier.fillMaxWidth().height(height).background(MaterialTheme.colorScheme.background),
    ) {
        Row(
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(64.dp).padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!selecting && onDates != null) {
                IconButton(onClick = onDates) {
                    Icon(Icons.Outlined.DateRange, contentDescription = stringResource(R.string.gallery_dates))
                }
            }
            if (selecting) {
                Text(
                    stringResource(R.string.gallery_selection_count, selectedCount),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onClearSelection, enabled = enabled) {
                    Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.common_cancel))
                }
            } else Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                if (uploadActive) {
                    CircularProgressIndicator(
                        progress = { uploadProgress.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxSize(),
                        strokeWidth = 3.dp,
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.outlineVariant,
                    )
                }
                Box(
                Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant)
                    .combinedClickable(onClick = onAccount),
                contentAlignment = Alignment.Center,
            ) {
                if (avatarUrl != null) {
                    RemoteImage(
                        url = avatarUrl,
                        contentDescription = stringResource(R.string.gallery_account_menu),
                        normalize = true,
                        modifier = Modifier.fillMaxSize().clip(CircleShape),
                    )
                } else {
                    Icon(Icons.Outlined.Person, contentDescription = stringResource(R.string.gallery_account_menu))
                }
            }
            }
        }
    }
}

@Composable
internal fun GallerySelectionToolbar(
    modifier: Modifier = Modifier,
    actions: PhotoSelectionActions,
    isBusy: Boolean,
    isQueueing: Boolean,
    isSharing: Boolean,
    isLoadingAlbums: Boolean = false,
    onShare: () -> Unit,
    onUpload: () -> Unit,
    onFavorite: () -> Unit,
    onAlbum: () -> Unit,
    onDelete: () -> Unit,
) {
    SelectionActionBar(
        modifier = modifier,
        actions = buildList {
            add(SelectionAction(Icons.Outlined.Share, stringResource(R.string.viewer_action_share), enabled = !isBusy, loading = isSharing, onClick = onShare))
            if (actions.uploadCount > 0) {
                add(SelectionAction(Icons.Outlined.CloudUpload, stringResource(R.string.gallery_upload_selected, actions.uploadCount), enabled = !isBusy && !isQueueing, onClick = onUpload))
            }
            if (actions.cloudCount > 0) {
                add(SelectionAction(Icons.Outlined.LibraryAdd, stringResource(R.string.album_add_selected, actions.cloudCount), enabled = !isBusy, loading = isLoadingAlbums, onClick = onAlbum))
            }
            if (actions.favoriteCount > 0) {
                add(SelectionAction(Icons.Outlined.FavoriteBorder, stringResource(R.string.gallery_favorite_selected, actions.favoriteCount), enabled = !isBusy, onClick = onFavorite))
            }
            if (actions.deleteCount > 0) {
                add(SelectionAction(Icons.Outlined.Delete, stringResource(R.string.gallery_delete_selected, actions.deleteCount), enabled = !isBusy, onClick = onDelete))
            }
        },
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GalleryCell(
    media: DeviceMedia,
    selecting: Boolean,
    selected: Boolean,
    cloudStatus: MediaCloudStatus?,
    onAppear: () -> Unit,
) {
    LaunchedEffect(media.id) { onAppear() }
    val badgeScale by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (selected) 1f else 0f,
        animationSpec = BarkMotion.spatial(),
        label = "selectBadgeScale",
    )
    val overlayAlpha by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (selected) 0.25f else 0f,
        animationSpec = BarkMotion.effect(),
        label = "selectOverlayAlpha",
    )
    Box(
        modifier = Modifier.aspectRatio(1f).padding(1.dp).clip(MaterialTheme.shapes.small),
    ) {
        MediaThumb(
            model = media.uri,
            isVideo = media.isVideo,
            contentDescription = media.name,
            modifier = Modifier.fillMaxSize(),
        )
        if (cloudStatus == MediaCloudStatus.IN_CLOUD) {
            Icon(
                Icons.Filled.CloudDone,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.align(Alignment.TopStart).padding(4.dp).size(18.dp),
            )
        }
        if (cloudStatus in setOf(MediaCloudStatus.CHECKING, MediaCloudStatus.QUEUED, MediaCloudStatus.UPLOADING)) {
            CircularProgressIndicator(
                modifier = Modifier.align(Alignment.TopStart).padding(5.dp).size(16.dp),
                color = Color.White,
                strokeWidth = 2.dp,
            )
        }
        if (selecting) {
            if (!selected) {
                Icon(
                    Icons.Outlined.RadioButtonUnchecked,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).size(22.dp),
                )
            }
            Icon(
                Icons.Filled.CheckCircle,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).size(22.dp).graphicsLayer {
                    scaleX = badgeScale
                    scaleY = badgeScale
                },
            )
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.primary.copy(alpha = overlayAlpha)))
        }
    }
}

/** Подтверждаемый план удаления фото устройства и выбранные облачные элементы. */
private data class DeviceDeleteConfirm(val prepared: PreparedDeviceDelete, val cloudIds: List<String>)


internal fun Modifier.galleryZoom(
    selecting: Boolean,
    columns: () -> Int,
    onColumns: (Int) -> Unit,
): Modifier = this.pointerInput(selecting) {
    if (selecting) return@pointerInput
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false)
        var zoom = 1f
        var pinching = false
        do {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.changes.count { it.pressed } >= 2) {
                pinching = true
                zoom *= event.calculateZoom()
                if (zoom > 1.25f || zoom < 0.8f) {
                    val current = columns().takeIf { it > 0 } ?: (size.width / 120.dp.roundToPx())
                    onColumns((current + if (zoom > 1f) -1 else 1).coerceIn(2, 5))
                    zoom = 1f
                }
            }
            if (pinching) event.changes.forEach { it.consume() }
        } while (event.changes.any { it.pressed })
    }
}
