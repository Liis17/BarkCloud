package com.barkfluff.BarkCloud.ui.files

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.automirrored.outlined.ViewList
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.DriveFileMove
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.LibraryAdd
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material.icons.outlined.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.barkfluff.BarkCloud.BarkCloudApplication
import com.barkfluff.BarkCloud.R
import com.barkfluff.BarkCloud.data.cloud.AlbumCard
import com.barkfluff.BarkCloud.data.cloud.CloudDirectory
import com.barkfluff.BarkCloud.data.cloud.CloudFileEntry
import com.barkfluff.BarkCloud.data.cloud.CloudSort
import com.barkfluff.BarkCloud.data.cloud.CloudSortField
import com.barkfluff.BarkCloud.data.cloud.MediaAsset
import com.barkfluff.BarkCloud.data.cloud.PlaylistCard
import com.barkfluff.BarkCloud.data.offline.OfflineRootKind
import com.barkfluff.BarkCloud.ui.common.CloudRetryMessage
import com.barkfluff.BarkCloud.ui.common.cloudErrorMessage
import com.barkfluff.BarkCloud.ui.components.CloudAlbumPickerDialog
import com.barkfluff.BarkCloud.ui.components.CloudMediaViewer
import com.barkfluff.BarkCloud.ui.components.CloudSortMenu
import com.barkfluff.BarkCloud.ui.components.FolderTile
import com.barkfluff.BarkCloud.ui.components.RefreshableContentSurface
import com.barkfluff.BarkCloud.ui.components.SavedAtLabel
import com.barkfluff.BarkCloud.ui.components.TextInputDialog
import com.barkfluff.BarkCloud.ui.components.ViewerPagination
import com.barkfluff.BarkCloud.ui.components.loadAllAlbumsOrShowError
import com.barkfluff.BarkCloud.ui.components.rememberLocalCopyDeleter
import com.barkfluff.BarkCloud.ui.components.rememberNoticeHostState
import com.barkfluff.BarkCloud.ui.components.rememberRemoteOpener
import com.barkfluff.BarkCloud.ui.offline.SavedOnDeviceIcon
import com.barkfluff.BarkCloud.ui.offline.SavedOnDeviceMark
import com.barkfluff.BarkCloud.ui.offline.offlineActionIcon
import com.barkfluff.BarkCloud.ui.offline.offlineActionLabel
import com.barkfluff.BarkCloud.ui.offline.rememberOfflineActions
import com.barkfluff.BarkCloud.ui.selection.SelectionAction
import com.barkfluff.BarkCloud.ui.selection.SelectionActionBar
import com.barkfluff.BarkCloud.ui.selection.dragSelection
import com.barkfluff.BarkCloud.ui.selection.rememberDragSelection
import com.barkfluff.BarkCloud.ui.selection.toggled
import com.barkfluff.BarkCloud.ui.selection.viewportBounds
import com.barkfluff.BarkCloud.ui.selection.visibleCells
import com.barkfluff.BarkCloud.ui.selection.visibleRows
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private sealed interface CloudTarget {
    data class Dir(val id: String, val name: String) : CloudTarget
    data class File(val entryId: String, val name: String, val fileId: String) : CloudTarget
}

/** Ожидающий выбор назначения: альбомы или плейлист для файлов [fileIds]. */
private data class AlbumPick(val albums: List<AlbumCard>, val fileIds: List<String>)
private data class PlaylistPick(val playlists: List<PlaylistCard>, val fileIds: List<String>)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun CloudBrowserScreen(
    directoryId: String,
    title: String,
    onOpenFolder: (id: String, name: String) -> Unit,
    onNavigateUp: () -> Unit,
    viewModel: CloudBrowserViewModel = viewModel(factory = CloudBrowserViewModel.factory()),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val notices = rememberNoticeHostState()
    val openRemote = rememberRemoteOpener()
    var viewerAsset by remember { mutableStateOf<MediaAsset?>(null) }
    val viewerAssets = remember(state.files) {
        state.files.filter { it.isGalleryMedia }.map { it.asset }
    }
    CloudMediaViewer(
        assets = viewerAssets,
        selectedAsset = viewerAsset,
        onDismiss = { viewerAsset = null },
        pagination = ViewerPagination(hasMore = state.canLoadMore, isLoading = state.isLoading || state.isLoadingMore, pagesCompleted = state.pagesCompleted),
        onPageNearEnd = { viewModel.loadMore() },
    )
    val listState = rememberLazyListState()
    val gridState = rememberLazyGridState()
    val scope = rememberCoroutineScope()
    val localCopies = rememberLocalCopyDeleter()
    val context = LocalContext.current
    val app = context.applicationContext as BarkCloudApplication
    // Общий вид: для папок, где свой ещё не выбран.
    var commonGridView by remember { mutableStateOf(cloudBrowserGridView(context)) }
    val gridView by rememberUpdatedState(state.view?.grid ?: commonGridView)

    var fabMenu by remember { mutableStateOf(false) }
    var showCreate by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<CloudTarget?>(null) }
    var deleteTarget by remember { mutableStateOf<CloudTarget?>(null) }
    var moveTarget by remember { mutableStateOf<CloudTarget?>(null) }
    var moveSelection by remember { mutableStateOf(false) }
    var deleteSelection by remember { mutableStateOf(false) }
    var albumPick by remember { mutableStateOf<AlbumPick?>(null) }
    var playlistPick by remember { mutableStateOf<PlaylistPick?>(null) }
    var properties by remember { mutableStateOf<CloudSelectionTargets?>(null) }

    val selecting = state.selecting
    val targets = remember(state.selected, state.subdirs, state.files) {
        cloudSelectionTargets(state.selected, state.subdirs, state.files)
    }
    var dragging by remember { mutableStateOf(false) }
    var actionBarHeightPx by remember { mutableIntStateOf(0) }
    BackHandler(enabled = selecting) { if (!state.isProcessing) viewModel.clearSelection() }
    val orderedKeys = remember(state.subdirs, state.files) {
        state.subdirs.map { cloudDirKey(it.id) } + state.files.map { cloudFileKey(it.id) }
    }
    val dragController = rememberDragSelection(
        orderedKeys = orderedKeys,
        selected = state.selected,
        onSelectionChange = { if (!state.isProcessing) viewModel.setSelection(it) },
        visibleCells = { if (gridView) gridState.visibleCells() else listState.visibleRows() },
        viewport = {
            if (gridView) gridState.viewportBounds(bottomInsetPx = actionBarHeightPx.toFloat())
            else listState.viewportBounds(bottomInsetPx = actionBarHeightPx.toFloat())
        },
        scrollBy = { if (gridView) gridState.scrollBy(it) else listState.scrollBy(it) },
        onDragActiveChange = { dragging = it },
    )

    val mediaPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(),
    ) { uris -> if (uris.isNotEmpty()) viewModel.upload(uris) }
    val docPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris -> if (uris.isNotEmpty()) viewModel.upload(uris) }

    LaunchedEffect(directoryId) { viewModel.start(directoryId) }
    LaunchedEffect(state.snackbar) {
        val msg = state.snackbar ?: return@LaunchedEffect
        viewModel.snackbarShown()
        // Показ живёт в области экрана: перезагрузка списка не обрывает уже показанное сообщение.
        scope.launch { notices.showSnackbar(msg) }
    }
    val shouldLoadMore by remember {
        derivedStateOf {
            val last = if (gridView) gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
                else listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            val itemCount = state.subdirs.size + state.files.size + if (state.crumbs.isNotEmpty()) 1 else 0
            (itemCount > 0 && last >= itemCount - 5) || (itemCount == 0 && state.canLoadMore)
        }
    }
    LaunchedEffect(shouldLoadMore, state.files.size, state.subdirs.size, state.isLoadingMore) {
        if (shouldLoadMore) viewModel.loadMore()
    }

    fun openFile(file: CloudFileEntry) {
        if (file.isGalleryMedia) viewerAsset = file.asset else openRemote(file.fileId, file.name) { }
    }

    fun onItemTap(key: String) {
        if (selecting) {
            if (!state.isProcessing) viewModel.setSelection(state.selected.toggled(key))
            return
        }
        state.subdirs.firstOrNull { cloudDirKey(it.id) == key }?.let { onOpenFolder(it.id, it.name); return }
        state.files.firstOrNull { cloudFileKey(it.id) == key }?.let(::openFile)
    }

    fun onItemLongPress(key: String) {
        if (!state.isProcessing) viewModel.setSelection(state.selected + key)
    }

    fun pickAlbums(fileIds: List<String>) {
        scope.launch {
            loadAllAlbumsOrShowError(app.albumRepository, context, notices)?.let { albumPick = AlbumPick(it, fileIds) }
        }
    }

    fun pickPlaylist(fileIds: List<String>) {
        scope.launch {
            try {
                playlistPick = PlaylistPick(app.musicRepository.listAllPlaylists(), fileIds)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                notices.showSnackbar(cloudErrorMessage(context, e, app.networkStatus.hasNetwork))
            }
        }
    }

    val labels = CloudMenuLabels.current()
    val offline = rememberOfflineActions()
    fun offlineAction(saved: Boolean, onClick: () -> Unit) =
        CloudMenuAction(offlineActionIcon(saved), if (saved) labels.offlineRemove else labels.offlineSave, onClick = onClick)

    fun dirMenu(dir: CloudDirectory): List<List<CloudMenuAction>> = listOf(
        listOf(
            offlineAction(offline.isSaved(OfflineRootKind.DIRECTORY, listOf(dir.id))) { offline.toggle(listOf(dir), emptyList()) },
            CloudMenuAction(Icons.Outlined.Info, labels.info) { properties = CloudSelectionTargets(listOf(dir), emptyList()) },
        ),
        listOf(
            CloudMenuAction(Icons.Outlined.Edit, labels.rename) { renameTarget = CloudTarget.Dir(dir.id, dir.name) },
            CloudMenuAction(Icons.Outlined.DriveFileMove, labels.move) { moveTarget = CloudTarget.Dir(dir.id, dir.name) },
        ),
        listOf(CloudMenuAction(Icons.Outlined.Delete, labels.delete, destructive = true) { deleteTarget = CloudTarget.Dir(dir.id, dir.name) }),
    )

    fun fileMenu(file: CloudFileEntry): List<List<CloudMenuAction>> = listOf(
        buildList {
            add(CloudMenuAction(Icons.Outlined.Download, labels.download) { viewModel.download(file) })
            add(offlineAction(offline.isSaved(OfflineRootKind.FILE, listOf(file.fileId))) { offline.toggleFiles(listOf(file.asset to file.name)) })
            if (file.isGalleryMedia) {
                add(CloudMenuAction(Icons.Outlined.FavoriteBorder, labels.favorite) { viewModel.addToFavorites(listOf(file.fileId)) })
                add(CloudMenuAction(Icons.Outlined.LibraryAdd, labels.album) { pickAlbums(listOf(file.fileId)) })
            }
            if (file.isAudio) {
                add(CloudMenuAction(Icons.AutoMirrored.Outlined.PlaylistAdd, labels.playlist) { pickPlaylist(listOf(file.fileId)) })
            }
            add(CloudMenuAction(Icons.Outlined.Info, labels.info) { properties = CloudSelectionTargets(emptyList(), listOf(file)) })
        },
        listOf(
            CloudMenuAction(Icons.Outlined.Edit, labels.rename) { renameTarget = CloudTarget.File(file.id, file.name, file.fileId) },
            CloudMenuAction(Icons.Outlined.DriveFileMove, labels.move) { moveTarget = CloudTarget.File(file.id, file.name, file.fileId) },
        ),
        listOf(CloudMenuAction(Icons.Outlined.Delete, labels.delete, destructive = true) { deleteTarget = CloudTarget.File(file.id, file.name, file.fileId) }),
    )

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        floatingActionButton = {
            if (!selecting) {
                Box {
                    FloatingActionButton(onClick = { fabMenu = true }) {
                        Icon(Icons.Filled.Add, contentDescription = null)
                    }
                    DropdownMenu(expanded = fabMenu, onDismissRequest = { fabMenu = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.files_action_create_folder)) },
                            leadingIcon = { Icon(Icons.Outlined.CreateNewFolder, contentDescription = null) },
                            onClick = { fabMenu = false; showCreate = true },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.cloud_upload_media)) },
                            leadingIcon = { Icon(Icons.Outlined.UploadFile, contentDescription = null) },
                            onClick = {
                                fabMenu = false
                                mediaPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.cloud_upload_document)) },
                            leadingIcon = { Icon(Icons.Outlined.InsertDriveFile, contentDescription = null) },
                            onClick = { fabMenu = false; docPicker.launch(arrayOf("*/*")) },
                        )
                    }
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            RefreshableContentSurface(
                onRefresh = viewModel::reloadAndWait,
                header = {
                    Column {
                        TopAppBar(
                            title = {
                                if (selecting) {
                                    Text(stringResource(R.string.cloud_selected_count, state.selected.size), maxLines = 1)
                                } else {
                                    Text(title, maxLines = 1)
                                }
                            },
                            windowInsets = WindowInsets(0, 0, 0, 0),
                            navigationIcon = {
                                if (selecting) {
                                    IconButton(onClick = { if (!state.isProcessing) viewModel.clearSelection() }) {
                                        Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.files_action_clear_selection))
                                    }
                                } else {
                                    IconButton(onClick = onNavigateUp) {
                                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = null)
                                    }
                                }
                            },
                            actions = {
                                if (selecting) {
                                    IconButton(
                                        enabled = !state.isProcessing,
                                        onClick = { viewModel.setSelection(orderedKeys.toSet()) },
                                    ) {
                                        Icon(Icons.Outlined.SelectAll, contentDescription = stringResource(R.string.files_action_select_all))
                                    }
                                } else {
                                    state.view?.let { view ->
                                        CloudSortMenu(
                                            sort = view.sort ?: CloudSort.FOLDER_DEFAULT,
                                            fields = CloudSortField.entries,
                                            enabled = !state.isSavingView,
                                            onChange = viewModel::setSort,
                                        )
                                    }
                                    IconButton(enabled = !state.isLoading && !state.isSavingView, onClick = {
                                        val grid = !gridView
                                        if (state.view != null) {
                                            viewModel.setGridView(grid)
                                        } else {
                                            commonGridView = grid
                                            setCloudBrowserGridView(context, grid)
                                        }
                                    }) {
                                        Icon(
                                            if (gridView) Icons.AutoMirrored.Outlined.ViewList else Icons.Outlined.GridView,
                                            contentDescription = stringResource(if (gridView) R.string.cloud_view_list else R.string.cloud_view_grid),
                                        )
                                    }
                                }
                            },
                        )
                        SavedAtLabel(state.savedAtMillis)
                    }
                },
                modifier = Modifier.fillMaxSize(),
            ) {
                val bottomPadding = if (selecting) 120.dp else 96.dp
                if (gridView) {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(112.dp),
                        modifier = Modifier.fillMaxSize().dragSelection(dragController, ::onItemTap),
                        state = gridState,
                        userScrollEnabled = !dragging,
                        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = bottomPadding),
                        horizontalArrangement = Arrangement.spacedBy(6.4.dp),
                        verticalArrangement = Arrangement.spacedBy(6.4.dp),
                    ) {
                        if (state.crumbs.isNotEmpty()) {
                            item(span = { GridItemSpan(maxLineSpan) }) { Breadcrumbs(state.crumbs.map { it.id to it.name }, onOpenFolder) }
                        }
                        items(state.subdirs.size, key = { cloudDirKey(state.subdirs[it].id) }) { index ->
                            val dir = state.subdirs[index]
                            val key = cloudDirKey(dir.id)
                            CloudFolderGridTile(
                                modifier = Modifier.cloudItemSemantics({ onItemTap(key) }, { onItemLongPress(key) }),
                                name = dir.name,
                                iconKey = dir.iconKey,
                                iconColor = dir.iconColor,
                                savedOnDevice = offline.isSaved(OfflineRootKind.DIRECTORY, listOf(dir.id)),
                                selecting = selecting,
                                selected = cloudDirKey(dir.id) in state.selected,
                                menu = remember(dir, labels, offline) { dirMenu(dir) },
                            )
                        }
                        items(state.files.size, key = { cloudFileKey(state.files[it].id) }) { index ->
                            val file = state.files[index]
                            val key = cloudFileKey(file.id)
                            CloudFileGridTile(
                                modifier = Modifier.cloudItemSemantics({ onItemTap(key) }, { onItemLongPress(key) }),
                                file = file,
                                selecting = selecting,
                                selected = cloudFileKey(file.id) in state.selected,
                                menu = remember(file, labels, offline) { fileMenu(file) },
                            )
                        }
                        if (state.isLoadingMore) {
                            item(span = { GridItemSpan(maxLineSpan) }) {
                                Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                                    CircularProgressIndicator(Modifier.size(24.dp))
                                }
                            }
                        }
                    }
                } else {
                    LazyColumn(
                        Modifier.fillMaxSize().dragSelection(dragController, ::onItemTap),
                        state = listState,
                        userScrollEnabled = !dragging,
                        contentPadding = PaddingValues(bottom = bottomPadding),
                    ) {
                        if (state.crumbs.isNotEmpty()) {
                            item { Breadcrumbs(state.crumbs.map { it.id to it.name }, onOpenFolder) }
                        }
                        items(state.subdirs, key = { cloudDirKey(it.id) }) { dir ->
                            val key = cloudDirKey(dir.id)
                            CloudListRow(
                                modifier = Modifier.cloudItemSemantics({ onItemTap(key) }, { onItemLongPress(key) }),
                                name = dir.name,
                                selecting = selecting,
                                selected = cloudDirKey(dir.id) in state.selected,
                                menu = remember(dir, labels, offline) { dirMenu(dir) },
                                leading = { FolderTile(dir.iconKey, dir.iconColor) },
                                mark = { if (offline.isSaved(OfflineRootKind.DIRECTORY, listOf(dir.id))) SavedOnDeviceIcon() },
                            )
                        }
                        items(state.files, key = { cloudFileKey(it.id) }) { file ->
                            val key = cloudFileKey(file.id)
                            CloudListRow(
                                modifier = Modifier.cloudItemSemantics({ onItemTap(key) }, { onItemLongPress(key) }),
                                name = file.name,
                                selecting = selecting,
                                selected = cloudFileKey(file.id) in state.selected,
                                menu = remember(file, labels, offline) { fileMenu(file) },
                                leading = { CloudFileListLeading(file) },
                                mark = { SavedOnDeviceMark(file.fileId) },
                                showFullName = true,
                            )
                        }
                        if (state.isLoadingMore) {
                            item {
                                Box(
                                    Modifier.fillMaxWidth().padding(16.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    CircularProgressIndicator(Modifier.size(24.dp))
                                }
                            }
                        }
                    }
                }
            }

            state.listErrorRes?.let { errorRes ->
                CloudRetryMessage(
                    messageRes = errorRes,
                    onRetry = viewModel::retry,
                    modifier = Modifier
                        .align(if (state.subdirs.isEmpty() && state.files.isEmpty()) Alignment.Center else Alignment.BottomCenter)
                        .padding(16.dp),
                )
            }
            if (state.isEmpty) {
                Text(
                    text = stringResource(R.string.files_empty_folder),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.Center),
                )
            }
            if (state.isLoading || state.isUploading) {
                LoadingIndicator(Modifier.align(Alignment.Center))
            }
            if (selecting) {
                val busy = state.isProcessing
                SelectionActionBar(
                    modifier = Modifier.align(Alignment.BottomCenter).onSizeChanged { actionBarHeightPx = it.height },
                    actions = buildList {
                        add(SelectionAction(Icons.Outlined.DriveFileMove, labels.move, enabled = !busy) { moveSelection = true })
                        val offlineSaved = offline.areSaved(targets.directories, targets.files.map { it.fileId })
                        add(
                            SelectionAction(
                                offlineActionIcon(offlineSaved),
                                if (offlineSaved) labels.offlineRemove else labels.offlineSave,
                                enabled = !busy && targets.count > 0,
                            ) {
                                offline.toggle(targets.directories, targets.files.map { it.asset to it.name })
                                viewModel.clearSelection()
                            },
                        )
                        if (targets.mediaFileIds.isNotEmpty()) {
                            add(SelectionAction(Icons.Outlined.LibraryAdd, labels.album, enabled = !busy) { pickAlbums(targets.mediaFileIds) })
                            add(SelectionAction(Icons.Outlined.FavoriteBorder, labels.favorite, enabled = !busy) {
                                viewModel.addToFavorites(targets.mediaFileIds)
                            })
                        }
                        if (targets.audioFileIds.isNotEmpty()) {
                            add(SelectionAction(Icons.AutoMirrored.Outlined.PlaylistAdd, labels.playlist, enabled = !busy) {
                                pickPlaylist(targets.audioFileIds)
                            })
                        }
                        add(SelectionAction(Icons.Outlined.Info, labels.info, enabled = targets.count > 0) { properties = targets })
                        add(SelectionAction(Icons.Outlined.Delete, labels.delete, enabled = !busy, loading = busy) { deleteSelection = true })
                    },
                )
            }
        }
    }

    if (showCreate) {
        TextInputDialog(
            title = stringResource(R.string.files_dialog_new_folder_title),
            label = stringResource(R.string.files_dialog_new_folder_hint),
            confirmText = stringResource(R.string.files_dialog_create),
            onConfirm = { name -> showCreate = false; viewModel.createFolder(name) },
            onDismiss = { showCreate = false },
        )
    }
    renameTarget?.let { target ->
        TextInputDialog(
            title = stringResource(R.string.files_dialog_rename_title),
            label = stringResource(R.string.files_dialog_rename_hint),
            confirmText = stringResource(R.string.common_save),
            initial = when (target) {
                is CloudTarget.Dir -> target.name
                is CloudTarget.File -> target.name
            },
            onConfirm = { name ->
                renameTarget = null
                when (target) {
                    is CloudTarget.Dir -> viewModel.renameDirectory(target.id, name)
                    is CloudTarget.File -> viewModel.renameFile(target.entryId, name)
                }
            },
            onDismiss = { renameTarget = null },
        )
    }
    deleteTarget?.let { target ->
        val name = when (target) { is CloudTarget.Dir -> target.name; is CloudTarget.File -> target.name }
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text(stringResource(R.string.files_dialog_delete_title)) },
            text = { Text(name) },
            confirmButton = {
                TextButton(onClick = {
                    deleteTarget = null
                    when (target) {
                        is CloudTarget.Dir -> viewModel.deleteDirectory(target.id)
                        is CloudTarget.File -> scope.launch {
                            if (localCopies.deleteLocalCopiesFirst(listOf(target.fileId))) viewModel.deleteFile(target.entryId)
                        }
                    }
                }) { Text(stringResource(R.string.common_delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text(stringResource(R.string.common_cancel)) }
            },
        )
    }
    if (deleteSelection) {
        AlertDialog(
            onDismissRequest = { deleteSelection = false },
            title = { Text(stringResource(R.string.files_dialog_delete_title)) },
            text = { Text(stringResource(R.string.cloud_delete_selected_message, targets.count)) },
            confirmButton = {
                TextButton(onClick = {
                    deleteSelection = false
                    val fileIds = targets.files.map { it.fileId }
                    scope.launch {
                        // Копии на устройстве удаляются первыми; отказ в системном диалоге отменяет удаление.
                        if (localCopies.deleteLocalCopiesFirst(fileIds)) viewModel.deleteSelected()
                    }
                }) { Text(stringResource(R.string.common_delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { deleteSelection = false }) { Text(stringResource(R.string.common_cancel)) }
            },
        )
    }
    moveTarget?.let { target ->
        CloudMovePicker(
            excludeIds = setOfNotNull((target as? CloudTarget.Dir)?.id),
            onPicked = { dest ->
                moveTarget = null
                when (target) {
                    is CloudTarget.Dir -> viewModel.moveDirectory(target.id, dest)
                    is CloudTarget.File -> viewModel.moveFile(target.entryId, dest)
                }
            },
            onDismiss = { moveTarget = null },
        )
    }
    if (moveSelection) {
        CloudMovePicker(
            excludeIds = targets.directories.mapTo(mutableSetOf()) { it.id },
            onPicked = { dest ->
                moveSelection = false
                viewModel.moveSelected(dest)
            },
            onDismiss = { moveSelection = false },
        )
    }
    albumPick?.let { pick ->
        CloudAlbumPickerDialog(
            albums = pick.albums,
            enabled = !state.isProcessing,
            onPick = { picked ->
                albumPick = null
                viewModel.addToAlbums(picked.map { it.id }, pick.fileIds)
            },
            onDismiss = { albumPick = null },
        )
    }
    playlistPick?.let { pick ->
        CloudPlaylistPickerSheet(
            playlists = pick.playlists,
            onPick = { playlist ->
                playlistPick = null
                viewModel.addToPlaylist(playlist.id, pick.fileIds)
            },
            onCreate = { name ->
                playlistPick = null
                viewModel.createPlaylistAndAdd(name, pick.fileIds)
            },
            onDismiss = { playlistPick = null },
        )
    }
    properties?.let { target ->
        CloudPropertiesSheet(targets = target, onDismiss = { properties = null })
    }
}

/** Подписи действий меню и панели выбора. */
private data class CloudMenuLabels(
    val download: String,
    val favorite: String,
    val album: String,
    val playlist: String,
    val info: String,
    val rename: String,
    val move: String,
    val delete: String,
    val offlineSave: String,
    val offlineRemove: String,
) {
    companion object {
        @Composable
        fun current() = CloudMenuLabels(
            download = stringResource(R.string.viewer_action_download),
            favorite = stringResource(R.string.media_add_favorite),
            album = stringResource(R.string.viewer_action_album),
            playlist = stringResource(R.string.cloud_action_playlist),
            info = stringResource(R.string.viewer_action_info),
            rename = stringResource(R.string.files_action_rename),
            move = stringResource(R.string.files_action_move),
            delete = stringResource(R.string.files_action_delete),
            offlineSave = offlineActionLabel(saved = false),
            offlineRemove = offlineActionLabel(saved = true),
        )
    }
}

@Composable
private fun Breadcrumbs(crumbs: List<Pair<String, String>>, onOpen: (String, String) -> Unit) {
    val scroll = rememberScrollState()
    LaunchedEffect(crumbs.lastOrNull()?.first, scroll.maxValue) {
        scroll.scrollTo(scroll.maxValue)
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.horizontalScroll(scroll).padding(horizontal = 8.dp),
    ) {
        crumbs.forEachIndexed { index, (id, name) ->
            Text(
                text = name,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (index == crumbs.lastIndex) FontWeight.Bold else FontWeight.Normal,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.clickable { onOpen(id, name) }
                    .heightIn(min = 48.dp).wrapContentHeight().padding(horizontal = 8.dp),
            )
            if (index != crumbs.lastIndex) Text(" / ", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private const val CLOUD_BROWSER_PREFS = "barkcloud_cloud_browser"
private const val KEY_GRID_VIEW = "grid_view"

/** Общий вид облачных папок (сетка или список) для папок без своего вида; сохраняется между запусками. */
private fun cloudBrowserGridView(context: Context): Boolean =
    context.getSharedPreferences(CLOUD_BROWSER_PREFS, Context.MODE_PRIVATE).getBoolean(KEY_GRID_VIEW, false)

private fun setCloudBrowserGridView(context: Context, enabled: Boolean) =
    context.getSharedPreferences(CLOUD_BROWSER_PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_GRID_VIEW, enabled).apply()
