package com.barkfluff.BarkCloud.ui.components

import com.barkfluff.BarkCloud.data.cloud.CloudMediaOrigin

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.LibraryAdd
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import com.barkfluff.BarkCloud.data.cloud.AlbumCard
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.barkfluff.BarkCloud.BarkCloudApplication
import com.barkfluff.BarkCloud.R
import com.barkfluff.BarkCloud.data.cache.LocalShareFileCache
import com.barkfluff.BarkCloud.data.cache.withCloudOriginal
import com.barkfluff.BarkCloud.data.cloud.MediaAsset
import com.barkfluff.BarkCloud.data.offline.OfflineRootKind
import com.barkfluff.BarkCloud.ui.common.cloudErrorMessageRes
import com.barkfluff.BarkCloud.files.data.FileShareHelper
import com.barkfluff.BarkCloud.files.data.MimeIcon
import com.barkfluff.BarkCloud.ui.offline.offlineActionIcon
import com.barkfluff.BarkCloud.ui.offline.offlineActionLabel
import com.barkfluff.BarkCloud.ui.offline.rememberOfflineActions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

private enum class CloudMediaAction {
    SHARE,
    COPY,
    DOWNLOAD,
    DELETE,
    FAVORITE,
    ALBUM,
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun CloudMediaActions(
    asset: MediaAsset,
    infoEnabled: Boolean,
    onInfo: () -> Unit,
    onDelete: (suspend (MediaAsset) -> Unit)?,
    scope: CoroutineScope,
    modifier: Modifier = Modifier,
    overflowOnly: Boolean = false,
) {
    val context = LocalContext.current
    val app = context.applicationContext as BarkCloudApplication
    val actions = cloudMediaActionVisibility(
        isVideo = asset.isVideo,
        infoEnabled = infoEnabled,
        canDelete = onDelete != null,
        origin = asset.origin,
    )
    var runningAction by remember(asset.id) { mutableStateOf<CloudMediaAction?>(null) }
    var menuOpen by remember(asset.id) { mutableStateOf(false) }
    var albums by remember(asset.id) { mutableStateOf<List<AlbumCard>?>(null) }
    var deleteConfirmation by remember(asset.id) { mutableStateOf(false) }
    var favorite by remember(asset.viewerId) { mutableStateOf<Boolean?>(null) }
    var changed by remember(asset.viewerId) { mutableStateOf(false) }
    LaunchedEffect(asset.viewerId, overflowOnly, actions.favorite) {
        if (!overflowOnly && actions.favorite) {
            val result = app.cloudRepository.mediaFavorite(asset)
            if (!changed) favorite = result
        }
    }
    val localCopies = rememberLocalCopyDeleter()

    val notices = rememberNoticeHostState()
    val offline = rememberOfflineActions()

    fun showToast(message: String) {
        scope.launch { notices.showSnackbar(message) }
    }

    fun runAction(
        action: CloudMediaAction,
        successMessage: Int? = null,
        block: suspend () -> Unit,
    ) {
        if (runningAction != null) return
        menuOpen = false
        runningAction = action
        scope.launch {
            try {
                block()
                successMessage?.let { showToast(context.getString(it)) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                showToast(context.getString(cloudErrorMessageRes(error, app.networkStatus.hasNetwork)))
            } finally {
                runningAction = null
            }
        }
    }

    suspend fun withExportCopy(action: suspend (File) -> Unit) {
        withCloudOriginal(asset, app.fileCache, { fileId -> app.sharedRepository.getSharedFileDownloadUrl(fileId) }) { original ->
            val exportCopy = withContext(Dispatchers.IO) {
                LocalShareFileCache.prepare(context.cacheDir, original, displayName = asset.fileName)
            }
            action(exportCopy)
        }
    }

    val actionContent: @Composable () -> Unit = {
        if (!overflowOnly && actions.share) {
            CloudMediaActionButton(
                icon = Icons.Outlined.Share,
                label = stringResource(R.string.viewer_action_share),
                loading = runningAction == CloudMediaAction.SHARE,
                enabled = runningAction == null,
                onClick = {
                    runAction(CloudMediaAction.SHARE) {
                        withExportCopy { exportCopy ->
                            withContext(Dispatchers.Main.immediate) {
                                val shareIntent = FileShareHelper.buildShareIntent(context, listOf(exportCopy))
                                context.startActivity(
                                    Intent.createChooser(
                                        shareIntent,
                                        context.getString(R.string.viewer_action_share_title),
                                    ),
                                )
                            }
                        }
                    }
                },
            )
        }
        if (!overflowOnly && actions.info) {
            CloudMediaActionButton(
                icon = Icons.Outlined.Info,
                label = stringResource(R.string.viewer_action_info),
                enabled = runningAction == null,
                onClick = { menuOpen = false; onInfo() },
            )
        }
        if (!overflowOnly && actions.album) {
            CloudMediaActionButton(Icons.Outlined.LibraryAdd, stringResource(R.string.viewer_action_album), runningAction == null, onClick = {
                runAction(CloudMediaAction.ALBUM) {
                    albums = loadAllAlbums(app.albumRepository)
                }
            })
        }
        if (!overflowOnly && actions.download) {
            CloudMediaActionButton(
                icon = Icons.Outlined.FileDownload,
                label = stringResource(R.string.viewer_action_download),
                loading = runningAction == CloudMediaAction.DOWNLOAD,
                enabled = runningAction == null,
                onClick = {
                    runAction(CloudMediaAction.DOWNLOAD, R.string.viewer_action_download_complete) {
                        val target = cloudMediaStoreTarget(asset.isVideo, MimeIcon.mimeFor(asset.fileName))
                        withCloudOriginal(asset, app.fileCache, { fileId -> app.sharedRepository.getSharedFileDownloadUrl(fileId) }) { original ->
                            saveToMediaStore(context, original, asset.fileName, target)
                        }
                    }
                },
            )
        }
        if (!overflowOnly && actions.favorite) {
            CloudMediaActionButton(if (favorite == true) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder, stringResource(if (favorite == true) R.string.favorites_remove else R.string.media_add_favorite), runningAction == null, onClick = {
                runAction(CloudMediaAction.FAVORITE) {
                    val remove = favorite == true
                    if (remove) app.cloudRepository.removeFavorite(asset.id) else app.cloudRepository.addFavorite(asset.id)
                    changed = true
                    favorite = !remove
                }
            })
        }
        if (overflowOnly && actions.copy) {
            CloudMediaActionButton(
                icon = Icons.Outlined.ContentCopy,
                menuItem = true,
                label = stringResource(R.string.viewer_action_copy),
                loading = runningAction == CloudMediaAction.COPY,
                enabled = runningAction == null,
                onClick = {
                    runAction(CloudMediaAction.COPY) {
                        withExportCopy { exportCopy ->
                            withContext(Dispatchers.Main.immediate) {
                                val uri = FileShareHelper.uriFor(context, exportCopy)
                                val clip = ClipData.newUri(context.contentResolver, asset.fileName, uri)
                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                clipboard.setPrimaryClip(clip)
                                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                                    showToast(context.getString(R.string.viewer_action_copied))
                                }
                            }
                        }
                    }
                },
            )
        }
        if (overflowOnly && actions.offline) {
            val saved = offline.isSaved(OfflineRootKind.FILE, listOf(asset.id))
            CloudMediaActionButton(
                icon = offlineActionIcon(saved),
                menuItem = true,
                label = offlineActionLabel(saved),
                enabled = runningAction == null,
                onClick = { menuOpen = false; offline.toggleFiles(listOf(asset to asset.fileName)) },
            )
        }
        if (overflowOnly && actions.delete) {
            CloudMediaActionButton(
                icon = Icons.Outlined.Delete,
                menuItem = true,
                label = stringResource(R.string.viewer_action_delete),
                loading = runningAction == CloudMediaAction.DELETE,
                enabled = runningAction == null,
                onClick = { menuOpen = false; deleteConfirmation = true },
            )
        }
    }

    if (overflowOnly) {
        Box(modifier) {
            IconButton(onClick = { menuOpen = true }) {
                Icon(Icons.Outlined.MoreVert, stringResource(R.string.files_action_more), tint = androidx.compose.ui.graphics.Color.White)
            }
            DropdownMenu(
                expanded = menuOpen,
                onDismissRequest = { menuOpen = false },
                modifier = Modifier.widthIn(min = 200.dp),
                shape = MaterialTheme.shapes.large,
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                shadowElevation = 3.dp,
            ) { actionContent() }
        }
    } else {
        androidx.compose.material3.Surface(modifier = modifier, shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            androidx.compose.foundation.layout.Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp),
                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp)) { actionContent() }
        }
    }
    albums?.let { choices ->
        CloudAlbumPickerDialog(
            albums = choices,
            fileIds = listOf(asset.id),
            enabled = runningAction == null,
            onPick = { picked ->
                runAction(CloudMediaAction.ALBUM, R.string.viewer_album_added) {
                    app.albumRepository.addItemsToAlbums(picked.map { it.id }, listOf(asset.id))
                    albums = null
                }
            },
            onDismiss = { albums = null },
        )
    }

    if (deleteConfirmation) {
        AlertDialog(
            onDismissRequest = { if (runningAction != CloudMediaAction.DELETE) deleteConfirmation = false },
            title = { Text(stringResource(R.string.viewer_action_delete_title)) },
            text = { Text(stringResource(R.string.viewer_action_delete_message, asset.fileName)) },
            confirmButton = {
                TextButton(
                    enabled = runningAction == null,
                    onClick = {
                        val delete = onDelete
                        if (delete != null && runningAction == null) {
                            runningAction = CloudMediaAction.DELETE
                            scope.launch {
                                try {
                                    // Копия на устройстве удаляется первой; отказ в системном диалоге отменяет удаление.
                                    if (asset.origin == CloudMediaOrigin.OWN && !localCopies.deleteLocalCopiesFirst(listOf(asset.id))) {
                                        deleteConfirmation = false
                                        return@launch
                                    }
                                    delete(asset)
                                    deleteConfirmation = false
                                } catch (error: CancellationException) {
                                    throw error
                                } catch (_: Exception) {
                                    showToast(context.getString(R.string.viewer_action_failed))
                                } finally {
                                    runningAction = null
                                }
                            }
                        }
                    },
                ) {
                    if (runningAction == CloudMediaAction.DELETE) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    } else {
                        Text(stringResource(R.string.viewer_action_delete))
                    }
                }
            },
            dismissButton = {
                TextButton(
                    enabled = runningAction == null,
                    onClick = { deleteConfirmation = false },
                ) {
                    Text(stringResource(R.string.viewer_action_cancel))
                }
            },
        )
    }
}

@Composable
private fun CloudMediaActionButton(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    loading: Boolean = false,
    menuItem: Boolean = false,
    onClick: () -> Unit,
) {
    if (menuItem) {
        DropdownMenuItem(
            text = { Text(label, style = MaterialTheme.typography.labelLarge) },
            leadingIcon = { Icon(icon, null) },
            enabled = enabled,
            onClick = onClick,
            colors = MenuDefaults.itemColors(
                textColor = MaterialTheme.colorScheme.onSurface,
                leadingIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
            ),
            contentPadding = PaddingValues(horizontal = 16.dp),
        )
        return
    }
    IconButton(modifier = Modifier.width(64.dp).size(56.dp), onClick = onClick, enabled = enabled) {
        if (loading) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        } else {
            Icon(imageVector = icon, contentDescription = label)
        }
    }
}

internal suspend fun saveToMediaStore(
    context: Context,
    source: File,
    fileName: String,
    target: CloudMediaStoreTarget,
) = withContext(Dispatchers.IO) {
    val collection = when (target.collection) {
        CloudMediaStoreCollection.IMAGES -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        CloudMediaStoreCollection.VIDEOS -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        CloudMediaStoreCollection.AUDIO -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        CloudMediaStoreCollection.DOWNLOADS -> MediaStore.Downloads.EXTERNAL_CONTENT_URI
    }
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
        put(MediaStore.MediaColumns.MIME_TYPE, target.mimeType)
        put(MediaStore.MediaColumns.RELATIVE_PATH, target.relativePath)
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val resolver = context.contentResolver
    var uri: Uri? = null
    var published = false
    try {
        val insertedUri = resolver.insert(collection, values)
            ?: throw IOException("MediaStore could not create the file")
        uri = insertedUri
        resolver.openOutputStream(insertedUri, "w")?.use { output ->
            source.inputStream().use { input -> input.copyTo(output) }
        } ?: throw IOException("MediaStore could not open the file")
        val result = resolver.update(
            insertedUri,
            ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
            null,
            null,
        )
        if (result <= 0) throw IOException("MediaStore could not publish the file")
        published = true
    } finally {
        if (!published) uri?.let { pendingUri -> runCatching { resolver.delete(pendingUri, null, null) } }
    }
}
