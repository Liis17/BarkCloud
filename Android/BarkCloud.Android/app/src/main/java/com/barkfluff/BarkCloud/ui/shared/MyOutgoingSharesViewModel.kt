package com.barkfluff.BarkCloud.ui.shared

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import barkcloud.users.UsersApiOuterClass.User
import com.barkfluff.BarkCloud.BarkCloudApplication
import com.barkfluff.BarkCloud.data.cloud.OutgoingFolderShareGroup
import com.barkfluff.BarkCloud.data.cloud.OutgoingFolderShareRaw
import com.barkfluff.BarkCloud.data.cloud.OutgoingRecipient
import com.barkfluff.BarkCloud.data.cloud.OutgoingShareGroup
import com.barkfluff.BarkCloud.data.cloud.OutgoingShareRaw
import com.barkfluff.BarkCloud.data.cloud.SharedRepository
import com.barkfluff.BarkCloud.data.users.UserRepository
import com.barkfluff.BarkCloud.ui.common.cloudErrorMessage
import com.barkfluff.BarkCloud.ui.common.cloudErrorMessageRes
import com.barkfluff.BarkCloud.ui.common.isAccessDeniedOrMissing
import com.barkfluff.BarkCloud.ui.common.runCatchingNonCancellation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class MyOutgoingSharesUiState(
    val isLoading: Boolean = true,
    val groups: List<OutgoingShareGroup> = emptyList(),
    val folderGroups: List<OutgoingFolderShareGroup> = emptyList(),
    val users: Map<Long, User> = emptyMap(),
    val isLoadingMore: Boolean = false,
    val canLoadMore: Boolean = false,
    val isRefreshing: Boolean = false,
    val listErrorRes: Int? = null,
    val incompleteErrorRes: Int? = null,
    val appendFailed: Boolean = false,
    val snackbar: String? = null,
) {
    val isEmpty: Boolean get() = !isLoading && listErrorRes == null && incompleteErrorRes == null && groups.isEmpty() && folderGroups.isEmpty()
}

/**
 * Таб «Я поделился»: файловые гранты — cursor-paginated ([SharedRepository.listMyOutgoingSharesAll]),
 * папочные — best-effort без курсора. Группируются по файлу/папке (несколько получателей —
 * одна карточка). Резолв имён получателей — батчем через [UserRepository.listByIds].
 */
class MyOutgoingSharesViewModel(
    private val repo: SharedRepository,
    private val users: UserRepository,
    private val context: Context? = null,
    private val hasNetwork: () -> Boolean? = { null },
) : ViewModel() {

    private val _state = MutableStateFlow(MyOutgoingSharesUiState())
    val state: StateFlow<MyOutgoingSharesUiState> = _state.asStateFlow()

    private var raw: List<OutgoingShareRaw> = emptyList()
    private var folderRaw: List<OutgoingFolderShareRaw> = emptyList()
    private var cursorSharedAt: Long? = null
    private var cursorGrantId: String = ""

    fun loadIfNeeded() {
        if (raw.isEmpty() && folderRaw.isEmpty() && _state.value.isLoading) reload()
    }

    fun reload() {
        viewModelScope.launch {
            _state.update {
                it.copy(
                    isRefreshing = it.groups.isNotEmpty() || it.folderGroups.isNotEmpty(),
                    isLoading = it.groups.isEmpty() && it.folderGroups.isEmpty(),
                    listErrorRes = null,
                    incompleteErrorRes = null,
                    appendFailed = false,
                )
            }
            try {
                val page = repo.listMyOutgoingSharesAll(limit = 60)
                raw = page.items
                cursorSharedAt = page.nextCursorSharedAtMillis
                cursorGrantId = page.nextCursorGrantId
                val foldersResult = runCatchingNonCancellation { repo.listMyOutgoingFolderShares() }
                folderRaw = foldersResult.getOrElse { error ->
                    if (error.isAccessDeniedOrMissing()) emptyList() else folderRaw
                }
                val ids = (raw.map { it.recipientUserId } + folderRaw.map { it.recipientUserId }).distinct()
                val usersResult = runCatchingNonCancellation { users.listByIds(ids) }
                val resolved = usersResult.getOrNull()?.associateBy { it.id }
                _state.update {
                    it.copy(
                        isLoading = false,
                        isRefreshing = false,
                        groups = regroup(raw),
                        folderGroups = regroupFolders(folderRaw),
                        users = resolved?.let { fresh -> it.users + fresh }
                            ?: if (usersResult.exceptionOrNull()?.isAccessDeniedOrMissing() == true) emptyMap() else it.users,
                        canLoadMore = page.hasMore,
                        listErrorRes = null,
                        incompleteErrorRes = foldersResult.exceptionOrNull()?.let { error -> cloudErrorMessageRes(error, hasNetwork()) }
                            ?: usersResult.exceptionOrNull()?.let { error -> cloudErrorMessageRes(error, hasNetwork()) },
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e.isAccessDeniedOrMissing()) {
                    raw = emptyList()
                    folderRaw = emptyList()
                    cursorSharedAt = null
                    cursorGrantId = ""
                }
                _state.update {
                    it.copy(
                        isLoading = false,
                        isRefreshing = false,
                        listErrorRes = cloudErrorMessageRes(e, hasNetwork()),
                        groups = if (e.isAccessDeniedOrMissing()) emptyList() else it.groups,
                        folderGroups = if (e.isAccessDeniedOrMissing()) emptyList() else it.folderGroups,
                        users = if (e.isAccessDeniedOrMissing()) emptyMap() else it.users,
                        canLoadMore = if (e.isAccessDeniedOrMissing()) false else it.canLoadMore,
                    )
                }
            }
        }
    }

    fun loadMore() {
        val s = _state.value
        if (!s.canLoadMore || s.isLoadingMore || s.isLoading || s.listErrorRes != null) return
        _state.update { it.copy(isLoadingMore = true) }
        viewModelScope.launch {
            try {
                val page = repo.listMyOutgoingSharesAll(
                    limit = 60,
                    cursorSharedAtMillis = cursorSharedAt,
                    cursorGrantId = cursorGrantId,
                )
                raw = raw + page.items
                cursorSharedAt = page.nextCursorSharedAtMillis
                cursorGrantId = page.nextCursorGrantId
                val newIds = page.items.map { it.recipientUserId }.distinct()
                    .filterNot { _state.value.users.containsKey(it) }
                val usersResult = runCatchingNonCancellation { users.listByIds(newIds) }
                val resolved = usersResult.getOrNull()?.associateBy { it.id }
                _state.update {
                    it.copy(
                        isLoadingMore = false,
                        groups = regroup(raw),
                        users = resolved?.let { fresh -> it.users + fresh }
                            ?: if (usersResult.exceptionOrNull()?.isAccessDeniedOrMissing() == true) emptyMap() else it.users,
                        canLoadMore = page.hasMore,
                        appendFailed = false,
                        listErrorRes = null,
                        incompleteErrorRes = usersResult.exceptionOrNull()?.let { error -> cloudErrorMessageRes(error, hasNetwork()) },
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val denied = e.isAccessDeniedOrMissing()
                if (denied) {
                    raw = emptyList()
                    folderRaw = emptyList()
                    cursorSharedAt = null
                    cursorGrantId = ""
                }
                _state.update {
                    it.copy(
                        isLoadingMore = false,
                        appendFailed = !denied,
                        listErrorRes = cloudErrorMessageRes(e, hasNetwork()),
                        groups = if (denied) emptyList() else it.groups,
                        folderGroups = if (denied) emptyList() else it.folderGroups,
                        users = if (denied) emptyMap() else it.users,
                        canLoadMore = if (denied) false else it.canLoadMore,
                        incompleteErrorRes = if (denied) null else it.incompleteErrorRes,
                    )
                }
            }
        }
    }

    fun retry() {
        if (_state.value.appendFailed) {
            _state.update { it.copy(listErrorRes = null) }
            loadMore()
        } else reload()
    }

    fun revoke(grantId: String) {
        val removed = raw.firstOrNull { it.grantId == grantId } ?: return
        raw = raw.filterNot { it.grantId == grantId }
        _state.update { it.copy(groups = regroup(raw)) }
        viewModelScope.launch {
            try {
                repo.revokeUserShare(grantId)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                raw = raw + removed
                _state.update { it.copy(groups = regroup(raw), snackbar = context?.let { ctx -> cloudErrorMessage(ctx, e, hasNetwork()) } ?: "Не удалось выполнить операцию") }
            }
        }
    }

    fun revokeFolder(grantId: String) {
        val removed = folderRaw.firstOrNull { it.grantId == grantId } ?: return
        folderRaw = folderRaw.filterNot { it.grantId == grantId }
        _state.update { it.copy(folderGroups = regroupFolders(folderRaw)) }
        viewModelScope.launch {
            try {
                repo.revokeFolderUserShare(grantId)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                folderRaw = folderRaw + removed
                _state.update { it.copy(folderGroups = regroupFolders(folderRaw), snackbar = context?.let { ctx -> cloudErrorMessage(ctx, e, hasNetwork()) } ?: "Не удалось выполнить операцию") }
            }
        }
    }

    fun snackbarShown() = _state.update { it.copy(snackbar = null) }

    private fun regroup(items: List<OutgoingShareRaw>): List<OutgoingShareGroup> =
        items.groupBy { it.asset.id }
            .map { (_, entries) ->
                OutgoingShareGroup(
                    file = entries.first().asset,
                    recipients = entries.map { OutgoingRecipient(it.grantId, it.recipientUserId, it.sharedAtMillis) },
                )
            }
            .sortedByDescending { g -> g.recipients.maxOf { it.sharedAtMillis } }

    private fun regroupFolders(items: List<OutgoingFolderShareRaw>): List<OutgoingFolderShareGroup> =
        items.groupBy { it.directoryId }
            .map { (dirId, entries) ->
                OutgoingFolderShareGroup(
                    directoryId = dirId,
                    name = entries.first().name,
                    recipients = entries.map { OutgoingRecipient(it.grantId, it.recipientUserId, it.sharedAtMillis) },
                )
            }
            .sortedByDescending { g -> g.recipients.maxOf { it.sharedAtMillis } }

    companion object {
        fun factory(): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
                val app = extras[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY]
                    as BarkCloudApplication
                return MyOutgoingSharesViewModel(app.sharedRepository, app.userRepository, app) { app.networkStatus.hasNetwork } as T
            }
        }
    }
}
