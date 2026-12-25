package com.barkfluff.BarkCloud.ui.search

import androidx.annotation.StringRes
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import barkcloud.files.FilesApiOuterClass.SearchSection
import barkcloud.files.FilesApiOuterClass.SearchSectionPage
import barkcloud.files.FilesApiOuterClass.SearchSectionResult
import com.barkfluff.BarkCloud.BarkCloudApplication
import com.barkfluff.BarkCloud.R
import com.barkfluff.BarkCloud.data.cloud.CloudRepository
import com.barkfluff.BarkCloud.data.search.SearchHistoryAccess
import com.barkfluff.BarkCloud.ui.common.cloudErrorMessageRes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class SearchType(@StringRes val labelRes: Int, internal val sections: List<SearchSection>) {
    ALL(
        R.string.search_type_all,
        listOf(
            SearchSection.SEARCH_SECTION_PHOTOS,
            SearchSection.SEARCH_SECTION_VIDEOS,
            SearchSection.SEARCH_SECTION_FILES,
            SearchSection.SEARCH_SECTION_ALBUMS,
            SearchSection.SEARCH_SECTION_FOLDERS,
        ),
    ),
    PHOTOS(R.string.search_type_photos, listOf(SearchSection.SEARCH_SECTION_PHOTOS)),
    VIDEOS(R.string.search_type_videos, listOf(SearchSection.SEARCH_SECTION_VIDEOS)),
    FILES(R.string.search_type_files, listOf(SearchSection.SEARCH_SECTION_FILES)),
    ALBUMS(R.string.search_albums, listOf(SearchSection.SEARCH_SECTION_ALBUMS)),
    FOLDERS(R.string.search_folders, listOf(SearchSection.SEARCH_SECTION_FOLDERS));

    companion object {
        val choices: List<SearchType> = entries
        fun fromSavedValue(value: String?): SearchType = entries.firstOrNull { it.name == value } ?: ALL
    }
}

data class SearchUiState(
    val query: String = "",
    val type: SearchType = SearchType.ALL,
    val isInitialLoading: Boolean = false,
    val loadingMore: Set<SearchSection> = emptySet(),
    val sections: List<SearchSectionResult> = emptyList(),
    val pagesCompleted: Map<SearchSection, Int> = emptyMap(),
    @StringRes val initialErrorRes: Int? = null,
    val appendErrors: Map<SearchSection, Int> = emptyMap(),
    val history: List<String> = emptyList(),
) {
    val isLoading: Boolean get() = isInitialLoading || loadingMore.isNotEmpty()
}

class SearchViewModel internal constructor(
    private val search: suspend (String, List<SearchSectionPage>) -> List<SearchSectionResult>,
    private val historyStore: SearchHistoryAccess? = null,
    private val savedStateHandle: SavedStateHandle = SavedStateHandle(),
    private val hasNetwork: () -> Boolean? = { null },
) : ViewModel() {
    internal constructor(
        repository: CloudRepository,
        historyStore: SearchHistoryAccess? = null,
        savedStateHandle: SavedStateHandle = SavedStateHandle(),
        hasNetwork: () -> Boolean? = { null },
    ) : this(repository::search, historyStore, savedStateHandle, hasNetwork)

    private val _state = MutableStateFlow(SearchUiState())
    val state = _state.asStateFlow()

    private var requestGeneration = 0L
    private var initialJob: Job? = null
    private var initialRequestStarted = false
    private var initialJobGeneration = -1L
    private val appendJobs = mutableMapOf<SearchSection, Job>()
    private var historyJob: Job? = null

    init {
        val activeScope = historyStore?.scopeIdentity()
        val savedScope: String? = savedStateHandle[KEY_SCOPE]
        val canRestore = activeScope != null && savedScope == activeScope
        val restoredQuery = if (canRestore) savedStateHandle.get<String>(KEY_QUERY).orEmpty() else ""
        val restoredType = if (canRestore) SearchType.fromSavedValue(savedStateHandle[KEY_TYPE]) else SearchType.ALL
        _state.value = SearchUiState(query = restoredQuery, type = restoredType, isInitialLoading = restoredQuery.trim().length >= MIN_QUERY_LENGTH)
        saveSearchState(restoredQuery, restoredType)

        historyStore?.let { store ->
            viewModelScope.launch {
                store.sessionActive.collect { active ->
                    if (active) refreshHistory()
                    else clearForLogout()
                }
            }
        }

        if (restoredQuery.trim().length >= MIN_QUERY_LENGTH) {
            startInitialSearch(requestGeneration, restoredQuery.trim(), restoredType, debounce = true)
        }
    }

    fun setQuery(query: String) {
        if (_state.value.query == query) return
        requestGeneration++
        cancelSearchJobs()
        val type = _state.value.type
        val valid = query.trim().length >= MIN_QUERY_LENGTH
        _state.value = SearchUiState(
            query = query,
            type = type,
            isInitialLoading = valid,
            history = if (query.isBlank()) _state.value.history else emptyList(),
        )
        saveSearchState(query, type)
        if (valid) startInitialSearch(requestGeneration, query.trim(), type, debounce = true)
        else if (query.isBlank()) refreshHistory()
    }

    fun setType(type: SearchType) {
        if (_state.value.type == type) return
        requestGeneration++
        cancelSearchJobs()
        val query = _state.value.query
        val valid = query.trim().length >= MIN_QUERY_LENGTH
        _state.value = SearchUiState(
            query = query,
            type = type,
            isInitialLoading = valid,
            history = if (query.isBlank()) _state.value.history else emptyList(),
        )
        saveSearchState(query, type)
        if (valid) startInitialSearch(requestGeneration, query.trim(), type, debounce = true)
    }

    fun submitSearch() {
        val query = _state.value.query.trim()
        if (query.length < MIN_QUERY_LENGTH) return
        recordCurrentQuery()
        if (initialJob?.isActive == true && initialJobGeneration == requestGeneration && initialRequestStarted) return
        requestGeneration++
        cancelSearchJobs()
        startInitialSearch(requestGeneration, query, _state.value.type, debounce = false)
    }

    fun selectHistory(query: String) {
        val normalized = query.trim()
        if (normalized.length < MIN_QUERY_LENGTH) return
        if (_state.value.query == normalized) {
            submitSearch()
            return
        }
        requestGeneration++
        cancelSearchJobs()
        val type = _state.value.type
        _state.value = SearchUiState(query = normalized, type = type, isInitialLoading = true)
        saveSearchState(normalized, type)
        recordQuery(normalized)
        startInitialSearch(requestGeneration, normalized, type, debounce = false)
    }

    /** Called only for IME Search or when a result is deliberately opened. */
    fun recordCurrentQuery() = recordQuery(_state.value.query)

    fun removeHistory(query: String) {
        val store = historyStore ?: return
        val scope = store.scopeIdentity() ?: return
        viewModelScope.launch {
            store.remove(query)
            val updated = store.entries()
            if (store.scopeIdentity() == scope && _state.value.query.isBlank()) {
                _state.update { it.copy(history = updated) }
            }
        }
    }

    fun clearHistory() {
        val store = historyStore ?: return
        val scope = store.scopeIdentity() ?: return
        viewModelScope.launch {
            store.clearCurrent()
            if (store.scopeIdentity() == scope && _state.value.query.isBlank()) {
                _state.update { it.copy(history = emptyList()) }
            }
        }
    }

    fun retryInitial() {
        val query = _state.value.query.trim()
        if (query.length < MIN_QUERY_LENGTH) return
        requestGeneration++
        cancelSearchJobs()
        _state.update {
            it.copy(
                isInitialLoading = true,
                loadingMore = emptySet(),
                initialErrorRes = null,
                appendErrors = emptyMap(),
            )
        }
        startInitialSearch(requestGeneration, query, _state.value.type, debounce = false)
    }

    fun loadMore(section: SearchSectionResult) {
        val state = _state.value
        if (state.isInitialLoading || section.section !in state.type.sections || !section.hasMore) return
        val current = state.sections.firstOrNull { it.section == section.section } ?: return
        if (!current.hasMore || current.nextCursor != section.nextCursor || section.section in state.loadingMore) return
        startAppend(section.section, current.nextCursor, requestGeneration, state.query.trim(), state.type)
    }

    fun retryMore(section: SearchSection) {
        val current = _state.value.sections.firstOrNull { it.section == section } ?: return
        loadMore(current)
    }

    private fun startInitialSearch(generation: Long, query: String, type: SearchType, debounce: Boolean) {
        initialJob?.cancel()
        initialJobGeneration = generation
        initialRequestStarted = false
        _state.update {
            it.copy(
                isInitialLoading = true,
                loadingMore = emptySet(),
                initialErrorRes = null,
                appendErrors = emptyMap(),
            )
        }
        initialJob = viewModelScope.launch {
            if (debounce) delay(DEBOUNCE_MILLIS)
            if (!isCurrent(generation, query, type)) return@launch
            initialRequestStarted = true
            try {
                val pages = type.sections.map(::page)
                val response = search(query, pages)
                currentCoroutineContext().ensureActive()
                if (!isCurrent(generation, query, type)) return@launch
                val results = type.sections.map { section ->
                    response.firstOrNull { it.section == section } ?: emptySection(section)
                }
                _state.update { current ->
                    if (!isCurrent(generation, query, type)) current
                    else current.copy(
                        isInitialLoading = false,
                        sections = results,
                        pagesCompleted = type.sections.associateWith { (current.pagesCompleted[it] ?: 0) + 1 },
                        initialErrorRes = null,
                        appendErrors = emptyMap(),
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (isCurrent(generation, query, type)) {
                    _state.update {
                        it.copy(isInitialLoading = false, initialErrorRes = cloudErrorMessageRes(error, hasNetwork()))
                    }
                }
            }
        }
    }

    private fun startAppend(
        section: SearchSection,
        cursor: String,
        generation: Long,
        query: String,
        type: SearchType,
    ) {
        if (appendJobs[section]?.isActive == true || !isCurrent(generation, query, type)) return
        _state.update {
            it.copy(
                loadingMore = it.loadingMore + section,
                appendErrors = it.appendErrors - section,
            )
        }
        appendJobs[section] = viewModelScope.launch {
            try {
                val response = search(query, listOf(page(section, cursor)))
                currentCoroutineContext().ensureActive()
                if (!isCurrent(generation, query, type)) return@launch
                val next = response.firstOrNull { it.section == section } ?: emptySection(section)
                _state.update { current ->
                    if (!isCurrent(generation, query, type)) current
                    else {
                        val previous = current.sections.firstOrNull { it.section == section } ?: emptySection(section)
                        val merged = previous.toBuilder()
                            .clearHits()
                            .addAllHits((previous.hitsList + next.hitsList).distinctBy { it.kind to it.id })
                            .setHasMore(next.hasMore)
                            .setNextCursor(next.nextCursor)
                            .build()
                        current.copy(
                            loadingMore = current.loadingMore - section,
                            sections = current.sections.map { if (it.section == section) merged else it },
                            pagesCompleted = current.pagesCompleted + (section to ((current.pagesCompleted[section] ?: 0) + 1)),
                            appendErrors = current.appendErrors - section,
                        )
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (isCurrent(generation, query, type)) {
                    _state.update {
                        it.copy(
                            loadingMore = it.loadingMore - section,
                            appendErrors = it.appendErrors + (section to cloudErrorMessageRes(error, hasNetwork())),
                        )
                    }
                }
            } finally {
                if (generation == requestGeneration) appendJobs.remove(section)
            }
        }
    }

    private fun recordQuery(query: String) {
        val normalized = query.trim()
        val store = historyStore ?: return
        if (normalized.length < MIN_QUERY_LENGTH) return
        val scope = store.scopeIdentity() ?: return
        viewModelScope.launch {
            store.record(normalized)
            val updated = store.entries()
            if (store.scopeIdentity() == scope && _state.value.query.trim() == normalized) {
                _state.update { it.copy(history = updated) }
            }
        }
    }

    private fun refreshHistory() {
        val store = historyStore ?: return
        val scope = store.scopeIdentity() ?: return
        historyJob?.cancel()
        historyJob = viewModelScope.launch {
            val entries = store.entries()
            if (store.scopeIdentity() == scope && _state.value.query.isBlank()) {
                _state.update { it.copy(history = entries) }
            }
        }
    }

    private fun clearForLogout() {
        requestGeneration++
        cancelSearchJobs()
        _state.value = SearchUiState()
        savedStateHandle[KEY_QUERY] = ""
        savedStateHandle[KEY_TYPE] = SearchType.ALL.name
        savedStateHandle[KEY_SCOPE] = null
    }

    private fun saveSearchState(query: String, type: SearchType) {
        val scope = historyStore?.scopeIdentity()
        savedStateHandle[KEY_QUERY] = if (scope == null) "" else query
        savedStateHandle[KEY_TYPE] = if (scope == null) SearchType.ALL.name else type.name
        savedStateHandle[KEY_SCOPE] = scope
    }

    private fun cancelSearchJobs() {
        initialJob?.cancel()
        initialJob = null
        initialRequestStarted = false
        appendJobs.values.forEach(Job::cancel)
        appendJobs.clear()
    }

    private fun isCurrent(generation: Long, query: String, type: SearchType): Boolean =
        generation == requestGeneration && _state.value.query.trim() == query && _state.value.type == type

    private fun page(section: SearchSection, cursor: String = ""): SearchSectionPage =
        SearchSectionPage.newBuilder().setSection(section).setLimit(PAGE_SIZE).setCursor(cursor).build()

    private fun emptySection(section: SearchSection): SearchSectionResult =
        SearchSectionResult.newBuilder().setSection(section).build()

    companion object {
        private const val KEY_QUERY = "search.query"
        private const val KEY_TYPE = "search.type"
        private const val KEY_SCOPE = "search.scope"
        private const val MIN_QUERY_LENGTH = 2
        private const val PAGE_SIZE = 20
        private const val DEBOUNCE_MILLIS = 350L

        fun factory(): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
                val app = extras[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as BarkCloudApplication
                return SearchViewModel(app.cloudRepository, app.searchHistoryStore, extras.createSavedStateHandle()) { app.networkStatus.hasNetwork } as T
            }
        }
    }
}
