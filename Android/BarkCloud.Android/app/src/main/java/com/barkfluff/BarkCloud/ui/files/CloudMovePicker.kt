package com.barkfluff.BarkCloud.ui.files

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.barkfluff.BarkCloud.BarkCloudApplication
import com.barkfluff.BarkCloud.R
import com.barkfluff.BarkCloud.data.cloud.CloudDirectory
import com.barkfluff.BarkCloud.ui.common.CloudRetryMessage
import com.barkfluff.BarkCloud.ui.common.cloudErrorMessageRes
import com.barkfluff.BarkCloud.ui.common.isAccessDeniedOrMissing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Диалог выбора целевой папки в облаке: навигация по дереву + кнопка «Переместить сюда».
 * [excludeIds] исключает сами перемещаемые папки (нельзя положить папку в себя).
 */
@Composable
fun CloudMovePicker(
    excludeIds: Set<String>,
    onPicked: (targetDirectoryId: String) -> Unit,
    onDismiss: () -> Unit,
    allowRoot: Boolean = true,
    onPickedNamed: ((targetDirectoryId: String, name: String) -> Unit)? = null,
) {
    val app = LocalContext.current.applicationContext as BarkCloudApplication
    CloudMovePickerContent(
        excludeIds = excludeIds,
        onPicked = onPicked,
        onDismiss = onDismiss,
        allowRoot = allowRoot,
        onPickedNamed = onPickedNamed,
        listSubdirectories = { currentId -> app.cloudRepository.listDirectoryPage(currentId, limit = 1).subdirs },
        hasNetwork = { app.networkStatus.hasNetwork },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CloudMovePickerContent(
    excludeIds: Set<String>,
    onPicked: (targetDirectoryId: String) -> Unit,
    onDismiss: () -> Unit,
    allowRoot: Boolean = true,
    onPickedNamed: ((targetDirectoryId: String, name: String) -> Unit)? = null,
    listSubdirectories: suspend (String) -> List<CloudDirectory>,
    hasNetwork: () -> Boolean?,
) {
    val listing = remember { CloudMovePickerListing(listSubdirectories, hasNetwork) }
    val listingState by listing.state.collectAsState()
    var stack by remember { mutableStateOf<List<CloudDirectory>>(emptyList()) }
    var retryGeneration by remember { mutableStateOf(0) }
    val currentId = stack.lastOrNull()?.id ?: ""

    androidx.compose.runtime.LaunchedEffect(currentId, retryGeneration) {
        listing.load(currentId)
    }
    val currentDirectory = listingState.directoryId == currentId
    val subdirs = if (currentDirectory) listingState.subdirs.filterNot { it.id in excludeIds } else emptyList()
    val loading = !currentDirectory || listingState.isLoading
    val errorRes = listingState.errorRes.takeIf { currentDirectory }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Scaffold(
                topBar = {
                    TopAppBar(
                        title = { Text(stack.lastOrNull()?.name ?: stringResource(R.string.files_pick_folder_title)) },
                        navigationIcon = {
                            if (stack.isEmpty()) {
                                IconButton(onClick = onDismiss) { Icon(Icons.Outlined.Close, contentDescription = null) }
                            } else {
                                IconButton(onClick = { stack = stack.dropLast(1) }) {
                                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = null)
                                }
                            }
                        },
                    )
                },
                bottomBar = {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        TextButton(onClick = onDismiss, modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.common_cancel))
                        }
                        Button(
                            onClick = {
                                onPicked(currentId)
                                onPickedNamed?.invoke(currentId, stack.lastOrNull()?.name.orEmpty())
                            },
                            enabled = allowRoot || stack.isNotEmpty(),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(stringResource(R.string.files_pick_folder_confirm))
                        }
                    }
                },
            ) { padding ->
                Box(Modifier.fillMaxSize().padding(padding)) {
                    LazyColumn(Modifier.fillMaxSize()) {
                        if (loading && subdirs.isEmpty()) {
                            item { Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() } }
                        }
                        items(subdirs, key = { it.id }) { dir ->
                            ListItem(
                                headlineContent = { Text(dir.name) },
                                leadingContent = { com.barkfluff.BarkCloud.ui.components.FolderTile(dir.iconKey, dir.iconColor) },
                                modifier = Modifier.clickable { stack = stack + dir },
                            )
                        }
                    }
                    errorRes?.let { error ->
                        CloudRetryMessage(
                            messageRes = error,
                            onRetry = { retryGeneration++ },
                            modifier = Modifier.align(if (subdirs.isEmpty()) Alignment.Center else Alignment.BottomCenter).padding(16.dp),
                        )
                    }
                }
            }
        }
    }
}

internal data class CloudMovePickerListingState(
    val directoryId: String? = null,
    val subdirs: List<CloudDirectory> = emptyList(),
    val isLoading: Boolean = false,
    val errorRes: Int? = null,
)

internal class CloudMovePickerListing(
    private val listSubdirectories: suspend (String) -> List<CloudDirectory>,
    private val hasNetwork: () -> Boolean?,
) {
    private val _state = MutableStateFlow(CloudMovePickerListingState())
    val state = _state.asStateFlow()

    suspend fun load(directoryId: String) {
        _state.update {
            it.copy(
                directoryId = directoryId,
                subdirs = if (it.directoryId == directoryId) it.subdirs else emptyList(),
                isLoading = true,
                errorRes = null,
            )
        }
        try {
            val subdirs = listSubdirectories(directoryId)
            currentCoroutineContext().ensureActive()
            _state.update { current ->
                if (current.directoryId == directoryId) current.copy(subdirs = subdirs, isLoading = false, errorRes = null)
                else current
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            _state.update { current ->
                if (current.directoryId == directoryId) {
                    current.copy(
                        subdirs = if (error.isAccessDeniedOrMissing()) emptyList() else current.subdirs,
                        isLoading = false,
                        errorRes = cloudErrorMessageRes(error, hasNetwork()),
                    )
                } else current
            }
        }
    }
}
