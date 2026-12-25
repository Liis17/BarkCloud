package com.barkfluff.BarkCloud.ui.offline

import android.text.format.DateUtils
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.PhotoAlbum
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.barkfluff.BarkCloud.R
import com.barkfluff.BarkCloud.data.cloud.CloudFileEntry
import com.barkfluff.BarkCloud.data.cloud.MediaAsset
import com.barkfluff.BarkCloud.data.offline.OfflineRootKind
import com.barkfluff.BarkCloud.files.data.MimeIcon
import com.barkfluff.BarkCloud.files.ui.formatSize
import com.barkfluff.BarkCloud.ui.components.CloudMediaViewer
import com.barkfluff.BarkCloud.ui.components.FolderTile
import com.barkfluff.BarkCloud.ui.components.rememberRemoteOpener
import com.barkfluff.BarkCloud.ui.files.CloudFileListLeading
import com.barkfluff.BarkCloud.ui.files.CloudItemMenuButton
import com.barkfluff.BarkCloud.ui.files.CloudMenuAction
import com.barkfluff.BarkCloud.ui.files.isGalleryMedia
import com.barkfluff.BarkCloud.ui.media.MediaCell
import kotlinx.coroutines.launch

/** «Доступно офлайн»: всё, что пользователь сохранил на устройстве. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OfflineScreen(
    onOpenContent: (rootId: String, directoryId: String, name: String) -> Unit,
    onNavigateUp: () -> Unit,
    viewModel: OfflineViewModel = viewModel(factory = OfflineViewModel.factory()),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val openRemote = rememberRemoteOpener()
    var viewer by remember { mutableStateOf<MediaAsset?>(null) }
    var removing by remember { mutableStateOf<OfflineRootItem?>(null) }
    var removingAll by remember { mutableStateOf(false) }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.offline_title)) },
                windowInsets = WindowInsets(0, 0, 0, 0),
                navigationIcon = { BackButton(onNavigateUp) },
                actions = {
                    if (state.items.isNotEmpty()) {
                        IconButton(onClick = { viewModel.refresh() }) {
                            Icon(Icons.Outlined.Refresh, contentDescription = stringResource(R.string.offline_refresh_all))
                        }
                        IconButton(onClick = { removingAll = true }) {
                            Icon(Icons.Outlined.DeleteSweep, contentDescription = stringResource(R.string.offline_remove_all))
                        }
                    }
                },
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            if (!state.isLoading && state.items.isEmpty()) {
                Text(
                    stringResource(R.string.offline_empty),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.align(Alignment.Center).padding(32.dp),
                )
            }
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
                if (state.items.isNotEmpty()) {
                    item {
                        Text(
                            stringResource(R.string.offline_total_size, formatSize(context, state.sizeBytes)),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        )
                    }
                }
                items(state.items, key = { it.root.id }) { item ->
                    val refreshLabel = stringResource(R.string.offline_refresh)
                    val removeLabel = stringResource(R.string.offline_action_remove)
                    ListItem(
                        modifier = Modifier.clickable {
                            if (item.root.kind != OfflineRootKind.FILE) {
                                onOpenContent(item.root.id, "", item.root.name)
                            } else {
                                scope.launch {
                                    val file = viewModel.file(item.root.id) ?: return@launch
                                    if (file.isGalleryMedia) viewer = file.asset else openRemote(file.fileId, file.name) { }
                                }
                            }
                        },
                        leadingContent = { Icon(rootIcon(item), contentDescription = null) },
                        headlineContent = { Text(item.root.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                        supportingContent = {
                            Column {
                                Text(stringResource(item.statusRes) + " · " + stringResource(R.string.offline_progress, item.savedFiles, item.totalFiles))
                                Text(
                                    listOfNotNull(
                                        formatSize(context, item.savedBytes),
                                        item.root.syncedAtMillis?.let {
                                            stringResource(
                                                R.string.offline_updated_at,
                                                DateUtils.formatDateTime(
                                                    context,
                                                    it,
                                                    DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH,
                                                ),
                                            )
                                        },
                                    ).joinToString(" · "),
                                )
                                item.progress?.let { progress ->
                                    val modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
                                    if (progress.total > 0) {
                                        LinearProgressIndicator({ progress.done.toFloat() / progress.total }, modifier)
                                    } else {
                                        LinearProgressIndicator(modifier)
                                    }
                                }
                            }
                        },
                        trailingContent = {
                            CloudItemMenuButton(
                                title = item.root.name,
                                groups = listOf(
                                    listOf(CloudMenuAction(Icons.Outlined.Refresh, refreshLabel) { viewModel.refresh(listOf(item.root.id)) }),
                                    listOf(CloudMenuAction(Icons.Outlined.Delete, removeLabel, destructive = true) { removing = item }),
                                ),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                    )
                }
            }
        }
    }
    CloudMediaViewer(assets = listOfNotNull(viewer), selectedAsset = viewer, onDismiss = { viewer = null })

    removing?.let { item ->
        RemoveDialog(item.root.name, onConfirm = { viewModel.remove(item.root.id) }, onDismiss = { removing = null })
    }
    if (removingAll) {
        RemoveDialog(
            stringResource(R.string.offline_remove_all),
            onConfirm = viewModel::removeAll,
            onDismiss = { removingAll = false },
        )
    }
}

/** Сохранённый альбом или папка. Открывается без сети. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OfflineContentScreen(
    rootId: String,
    directoryId: String,
    title: String,
    onOpenDirectory: (directoryId: String, name: String) -> Unit,
    onNavigateUp: () -> Unit,
    viewModel: OfflineContentViewModel = viewModel(factory = OfflineContentViewModel.factory()),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val openRemote = rememberRemoteOpener()
    var viewer by remember { mutableStateOf<MediaAsset?>(null) }
    val viewerAssets = remember(state.files) { state.files.filter { it.isGalleryMedia }.map { it.asset } }
    LaunchedEffect(rootId, directoryId) { viewModel.start(rootId, directoryId) }

    fun open(file: CloudFileEntry) {
        if (file.isGalleryMedia) viewer = file.asset else openRemote(file.fileId, file.name) { }
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                windowInsets = WindowInsets(0, 0, 0, 0),
                navigationIcon = { BackButton(onNavigateUp) },
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            if (!state.isLoading && state.directories.isEmpty() && state.files.isEmpty()) {
                Text(
                    stringResource(R.string.offline_content_empty),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.Center).padding(32.dp),
                )
            }
            if (state.isAlbum) {
                LazyVerticalGrid(GridCells.Adaptive(minSize = 120.dp), Modifier.fillMaxSize()) {
                    items(state.files, key = { it.id }) { file ->
                        Box(Modifier.aspectRatio(1f).clickable { open(file) }) { MediaCell(file.asset) }
                    }
                }
            } else {
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
                    items(state.directories, key = { "dir:${it.id}" }) { directory ->
                        ListItem(
                            modifier = Modifier.clickable { onOpenDirectory(directory.id, directory.name) },
                            leadingContent = { FolderTile(directory.iconKey, directory.iconColor) },
                            headlineContent = { Text(directory.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        )
                    }
                    items(state.files, key = { "file:${it.id}" }) { file ->
                        ListItem(
                            modifier = Modifier.clickable { open(file) },
                            leadingContent = { CloudFileListLeading(file) },
                            headlineContent = { Text(file.name) },
                            trailingContent = { SavedOnDeviceMark(file.fileId) },
                        )
                    }
                }
            }
        }
    }
    CloudMediaViewer(assets = viewerAssets, selectedAsset = viewer, onDismiss = { viewer = null })
}

@Composable
private fun BackButton(onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = null)
    }
}

@Composable
private fun RemoveDialog(name: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(name) },
        text = { Text(stringResource(R.string.offline_remove_message)) },
        confirmButton = {
            TextButton(onClick = { onDismiss(); onConfirm() }) {
                Text(stringResource(R.string.offline_action_remove), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } },
    )
}

private fun rootIcon(item: OfflineRootItem): ImageVector = when (item.root.kind) {
    OfflineRootKind.ALBUM -> Icons.Outlined.PhotoAlbum
    OfflineRootKind.DIRECTORY -> Icons.Outlined.Folder
    OfflineRootKind.FILE -> MimeIcon.iconFor(MimeIcon.mimeFor(item.root.name), item.root.name)
}
