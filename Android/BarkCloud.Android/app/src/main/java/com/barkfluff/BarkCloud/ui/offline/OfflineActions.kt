package com.barkfluff.BarkCloud.ui.offline

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DownloadForOffline
import androidx.compose.material.icons.outlined.OfflinePin
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.barkfluff.BarkCloud.BarkCloudApplication
import com.barkfluff.BarkCloud.R
import com.barkfluff.BarkCloud.data.NotificationPermissionRequests
import com.barkfluff.BarkCloud.data.cloud.CloudDirectory
import com.barkfluff.BarkCloud.data.cloud.MediaAsset
import com.barkfluff.BarkCloud.data.offline.OfflineLibrary
import com.barkfluff.BarkCloud.data.offline.OfflineRootKind
import com.barkfluff.BarkCloud.ui.components.rememberNoticeHostState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** «Сохранить на устройстве» и «Убрать с устройства»; [saved] — то, что пользователь сохранил сам. */
@Stable
internal class OfflineActions(
    private val context: Context,
    private val library: OfflineLibrary?,
    private val scope: CoroutineScope,
    private val notices: SnackbarHostState,
    private val saved: Set<Pair<OfflineRootKind, String>>,
) {
    fun isSaved(kind: OfflineRootKind, ids: Collection<String>): Boolean = ids.isNotEmpty() && ids.all { kind to it in saved }

    fun areSaved(directories: List<CloudDirectory>, fileIds: List<String>): Boolean =
        directories.size + fileIds.size > 0 &&
            directories.all { OfflineRootKind.DIRECTORY to it.id in saved } &&
            fileIds.all { OfflineRootKind.FILE to it in saved }

    fun toggleFiles(files: List<Pair<MediaAsset, String>>) = toggle(emptyList(), files)

    fun toggle(directories: List<CloudDirectory>, files: List<Pair<MediaAsset, String>>) {
        val fileIds = files.map { it.first.id }
        if (areSaved(directories, fileIds)) {
            remove {
                it.removeTargets(OfflineRootKind.DIRECTORY, directories.map { directory -> directory.id })
                it.removeTargets(OfflineRootKind.FILE, fileIds)
            }
        } else {
            save {
                (directories.isEmpty() || it.saveDirectories(directories.map { directory -> directory.id to directory.name })) &&
                    (files.isEmpty() || it.saveFiles(files))
            }
        }
    }

    fun toggleAlbum(albumId: String, name: String) {
        if (isSaved(OfflineRootKind.ALBUM, listOf(albumId))) remove { it.removeTargets(OfflineRootKind.ALBUM, listOf(albumId)) }
        else save { it.saveAlbum(albumId, name) }
    }

    private fun save(block: suspend (OfflineLibrary) -> Boolean) {
        val target = library ?: return
        NotificationPermissionRequests.request()
        scope.launch { notify(if (block(target)) R.string.offline_save_started else R.string.offline_save_failed) }
    }

    private fun remove(block: suspend (OfflineLibrary) -> Unit) {
        val target = library ?: return
        scope.launch {
            block(target)
            notify(R.string.offline_removed)
        }
    }

    private suspend fun notify(message: Int) {
        notices.showSnackbar(context.getString(message))
    }
}

@Composable
internal fun rememberOfflineActions(): OfflineActions {
    val context = LocalContext.current
    val library = (context.applicationContext as? BarkCloudApplication)?.offlineLibrary
    val scope = rememberCoroutineScope()
    val notices = rememberNoticeHostState()
    val saved by remember(library) {
        (library?.roots ?: flowOf(emptyList())).map { roots -> roots.map { it.kind to it.targetId }.toSet() }.distinctUntilChanged()
    }.collectAsState(emptySet())
    return remember(context, library, scope, notices, saved) { OfflineActions(context, library, scope, notices, saved) }
}

internal fun offlineActionIcon(saved: Boolean): ImageVector =
    if (saved) Icons.Outlined.OfflinePin else Icons.Outlined.DownloadForOffline

@Composable
internal fun offlineActionLabel(saved: Boolean): String =
    stringResource(if (saved) R.string.offline_action_remove else R.string.offline_action_save)

/** Значок файла, оригинал которого лежит на устройстве. */
@Composable
internal fun SavedOnDeviceMark(fileId: String, modifier: Modifier = Modifier) {
    val ids = (LocalContext.current.applicationContext as? BarkCloudApplication)?.offlineLibrary?.savedFileIds ?: return
    val saved by remember(ids, fileId) { ids.map { fileId in it }.distinctUntilChanged() }.collectAsState(fileId in ids.value)
    if (saved) SavedOnDeviceIcon(modifier)
}

@Composable
internal fun SavedOnDeviceIcon(modifier: Modifier = Modifier) {
    Icon(
        Icons.Outlined.OfflinePin,
        contentDescription = stringResource(R.string.offline_saved_mark),
        tint = MaterialTheme.colorScheme.primary,
        modifier = modifier.background(MaterialTheme.colorScheme.surface, CircleShape).padding(1.dp).size(16.dp),
    )
}
