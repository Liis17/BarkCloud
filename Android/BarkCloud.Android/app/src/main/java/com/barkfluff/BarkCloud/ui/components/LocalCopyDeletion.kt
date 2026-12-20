package com.barkfluff.BarkCloud.ui.components

import android.app.Activity
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.barkfluff.BarkCloud.BarkCloudApplication
import com.barkfluff.BarkCloud.R
import com.barkfluff.BarkCloud.data.gallery.DeviceMediaStore
import com.barkfluff.BarkCloud.data.gallery.MediaCloudState
import com.barkfluff.BarkCloud.data.persistence.BarkCloudDatabase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Ключи медиа устройства, чья записанная облачная копия входит в [fileIds]. */
internal fun localCopyKeysFor(rows: List<MediaCloudState>, fileIds: Collection<String>): List<String> {
    val ids = fileIds.toSet()
    return rows.filter { it.cloudFileId != null && it.cloudFileId in ids }.map { it.mediaKey }.distinct()
}

/**
 * Удаление с облачных экранов удаляет и копию на устройстве: иначе автозагрузка снова отправит её
 * в облако. [deleteLocalCopiesFirst] находит копии по записанным облачным ID, показывает системное
 * подтверждение Android и только после одобрения разрешает облачное удаление. Отказ отменяет всё
 * удаление и показывает предупреждение.
 */
internal data class VerifiedLocalCopy(val row: MediaCloudState, val uri: Uri)
internal data class VerifiedCopyScan(val copies: List<VerifiedLocalCopy>, val incomplete: Boolean)

internal class LocalCopyDeleter internal constructor(
    private val context: Context,
    private val requestSystemDelete: suspend (List<Uri>) -> Boolean,
    private val onCancelled: () -> Unit,
) {
    suspend fun verifiedCopies(fileIds: Collection<String>): VerifiedCopyScan = withContext(Dispatchers.IO) {
        val ids = fileIds.toSet()
        if (ids.isEmpty()) return@withContext VerifiedCopyScan(emptyList(), false)
        val rows = BarkCloudDatabase.get(context).mediaCloudStateDao().all()
        val copies = mutableListOf<VerifiedLocalCopy>()
        var incomplete = false
        for (row in rows) {
            if (row.cloudFileId !in ids || row.status != com.barkfluff.BarkCloud.data.gallery.MediaCloudStatus.IN_CLOUD) continue
            val uri = DeviceMediaStore.uriForKey(row.mediaKey) ?: continue
            val permission = if (android.os.Build.VERSION.SDK_INT >= 33) {
                if (row.isVideo) android.Manifest.permission.READ_MEDIA_VIDEO else android.Manifest.permission.READ_MEDIA_IMAGES
            } else android.Manifest.permission.READ_EXTERNAL_STORAGE
            val fullAccess = androidx.core.content.ContextCompat.checkSelfPermission(context, permission) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
            try {
                val fields = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED)
                val cursor = context.contentResolver.query(uri, fields, null, null, null)
                if (cursor == null) { incomplete = true; continue }
                cursor.use {
                    if (!it.moveToFirst()) {
                        // With partial/denied media access, an empty cursor does not prove absence.
                        if (!fullAccess) incomplete = true
                    } else if (!it.isNull(1) && !it.isNull(2) && it.getLong(0) == row.mediaId &&
                        it.getLong(1) == row.sizeBytes && it.getLong(2) == row.dateModifiedSeconds) {
                        copies += VerifiedLocalCopy(row, uri)
                    } else {
                        incomplete = true // ID reused or bytes changed: do not request removal.
                    }
                }
            } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
            catch (_: Exception) { incomplete = true }
        }
        VerifiedCopyScan(copies.distinctBy { it.uri }, incomplete)
    }

    /** Only request the exact set counted in the dialog; never add newly discovered files here. */
    suspend fun deleteVerifiedCopies(snapshot: List<VerifiedLocalCopy>): Boolean {
        if (snapshot.isEmpty()) return true
        val current = verifiedCopies(snapshot.mapNotNull { it.row.cloudFileId }).copies.toSet()
        if (!current.containsAll(snapshot)) throw IllegalStateException(context.getString(R.string.gallery_trash_copies_changed))
        if (!requestSystemDelete(snapshot.map { it.uri })) { onCancelled(); return false }
        val app = context.applicationContext as BarkCloudApplication
        withContext(Dispatchers.IO) {
            val dao = BarkCloudDatabase.get(app).mediaCloudStateDao()
            snapshot.forEach {
                app.uploadQueue.cancelLiveForMediaKey(it.row.mediaKey)
                dao.delete(it.row.mediaKey)
            }
        }
        return true
    }

    /** true — можно удалять в облаке (локальных копий нет или они удалены); false — удаление отменено. */
    suspend fun deleteLocalCopiesFirst(fileIds: Collection<String>): Boolean {
        if (fileIds.isEmpty()) return true
        val app = context.applicationContext as BarkCloudApplication
        val dao = BarkCloudDatabase.get(app).mediaCloudStateDao()
        val copies = withContext(Dispatchers.IO) {
            localCopyKeysFor(dao.all(), fileIds).mapNotNull { key ->
                DeviceMediaStore.uriForKey(key)?.takeIf { exists(it) }?.let { key to it }
            }
        }
        if (copies.isEmpty()) return true
        val approved = try {
            requestSystemDelete(copies.map { it.second })
        } catch (_: Exception) {
            false
        }
        if (!approved) {
            onCancelled()
            return false
        }
        withContext(Dispatchers.IO) {
            copies.forEach { (key, _) ->
                app.uploadQueue.cancelLiveForMediaKey(key)
                dao.delete(key)
            }
        }
        return true
    }

    private fun exists(uri: Uri): Boolean = runCatching {
        context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns._ID), null, null, null)?.use { it.count > 0 }
    }.getOrNull() == true
}

@Composable
internal fun rememberLocalCopyDeleter(): LocalCopyDeleter {
    val context = LocalContext.current
    var pending by remember { mutableStateOf<CompletableDeferred<Boolean>?>(null) }
    var cancelledNotice by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        pending?.complete(result.resultCode == Activity.RESULT_OK)
        pending = null
    }
    val currentLauncher by rememberUpdatedState(launcher)
    if (cancelledNotice) {
        AlertDialog(
            onDismissRequest = { cancelledNotice = false },
            title = { Text(stringResource(R.string.local_copy_delete_cancelled_title)) },
            text = { Text(stringResource(R.string.local_copy_delete_cancelled_message)) },
            confirmButton = { TextButton(onClick = { cancelledNotice = false }) { Text(stringResource(R.string.local_copy_delete_ack)) } },
        )
    }
    return remember(context) {
        LocalCopyDeleter(
            context = context,
            requestSystemDelete = { uris ->
                val deferred = CompletableDeferred<Boolean>()
                pending?.complete(false)
                pending = deferred
                val request = MediaStore.createDeleteRequest(context.contentResolver, uris)
                currentLauncher.launch(IntentSenderRequest.Builder(request.intentSender).build())
                deferred.await()
            },
            onCancelled = { cancelledNotice = true },
        )
    }
}
