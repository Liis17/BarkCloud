package com.barkfluff.BarkCloud.ui.search

import com.barkfluff.BarkCloud.ui.components.NoticeHost
import com.barkfluff.BarkCloud.ui.theme.BarkCloudTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import barkcloud.files.FilesApiOuterClass.SearchHit
import barkcloud.files.FilesApiOuterClass.SearchHitKind
import barkcloud.files.FilesApiOuterClass.SearchSection
import barkcloud.files.FilesApiOuterClass.SearchSectionPage
import barkcloud.files.FilesApiOuterClass.SearchSectionResult
import com.barkfluff.BarkCloud.data.search.SearchHistoryAccess
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class SearchScreenUiTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun filtersAndHistoryClearAreAccessibleActions() {
        val history = UiSearchHistory(listOf("saved query"))
        val viewModel = SearchViewModel(search = { _, _ -> emptyList() }, historyStore = history)
        compose.setContent {
            BarkCloudTheme {
                NoticeHost {
                    SearchScreen(onOpenAlbum = { _, _ -> }, onOpenFolder = { _, _ -> }, onOpenSmartFolder = { _, _ -> }, viewModel = viewModel)
                }
            }
        }

        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText("saved query").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("saved query").assertIsDisplayed()
        compose.onNodeWithTag("search-filter-VIDEOS").assertIsDisplayed().performClick().assertIsSelected()
        compose.onNodeWithTag("search-filter-FOLDERS").performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithTag("search-history-clear").assertIsDisplayed().performClick()
        compose.waitUntil(timeoutMillis = 5_000) {
            history.values.isEmpty() && compose.onAllNodesWithText("История поиска пуста").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("История поиска пуста").assertIsDisplayed()
    }

    @Test
    fun firstSearchErrorShowsManualRetryAndNeverShowsServerText() {
        val attempts = AtomicInteger()
        val viewModel = SearchViewModel(
            search = { _, _ ->
                if (attempts.getAndIncrement() == 0) throw IllegalStateException("private server detail")
                listOf(section(SearchSection.SEARCH_SECTION_FILES, listOf(hit("file-1", "Found file", SearchHitKind.SEARCH_HIT_KIND_FILE))))
            },
            historyStore = UiSearchHistory(),
        )
        compose.setContent {
            BarkCloudTheme {
                NoticeHost {
                    SearchScreen(onOpenAlbum = { _, _ -> }, onOpenFolder = { _, _ -> }, onOpenSmartFolder = { _, _ -> }, viewModel = viewModel)
                }
            }
        }
        compose.runOnIdle {
            viewModel.setQuery("cats")
            viewModel.submitSearch()
        }
        compose.waitUntil(timeoutMillis = 5_000) { viewModel.state.value.initialErrorRes != null }

        compose.onNodeWithText("Повторить").assertIsDisplayed().performClick()
        compose.waitUntil(timeoutMillis = 5_000) { viewModel.state.value.sections.any { it.hitsCount > 0 } }
        compose.onNodeWithText("Found file").assertIsDisplayed()
        compose.onNodeWithText("private server detail").assertDoesNotExist()
        compose.runOnIdle { assertEquals(2, attempts.get()) }
    }

    @Test
    fun searchShowsScopedPreviewFallbackRoutesAndPaginatesInViewer() {
        val pagesRequested = CopyOnWriteArrayList<SearchSectionPage>()
        val photos = SearchSection.SEARCH_SECTION_PHOTOS
        val folders = SearchSection.SEARCH_SECTION_FOLDERS
        val history = UiSearchHistory()
        val viewModel = SearchViewModel(
            search = { query, pages ->
                assertEquals("cats", query)
                pagesRequested.addAll(pages)
                if (pages.singleOrNull()?.cursor?.isNotEmpty() == true) {
                    listOf(section(photos, listOf(hit("photo-3", "Third photo", SearchHitKind.SEARCH_HIT_KIND_PHOTO))))
                } else {
                    listOf(
                        section(
                            photos,
                            listOf(
                                hit("photo-preview", "First photo", SearchHitKind.SEARCH_HIT_KIND_PHOTO, previewUrl = "http://127.0.0.1:1/preview"),
                                hit("photo-no-preview", "Second photo", SearchHitKind.SEARCH_HIT_KIND_PHOTO),
                            ),
                            hasMore = true,
                            cursor = "photo-cursor",
                        ),
                        section(
                            SearchSection.SEARCH_SECTION_FILES,
                            listOf(hit("file-preview", "Document preview", SearchHitKind.SEARCH_HIT_KIND_FILE, previewUrl = "http://127.0.0.1:1/file-preview")),
                        ),
                        section(folders, listOf(hit("folder-1", "Folder result", SearchHitKind.SEARCH_HIT_KIND_FOLDER))),
                    )
                }
            },
            historyStore = history,
        )
        val openedFolder = mutableListOf<Pair<String, String>>()
        compose.setContent {
            BarkCloudTheme {
                NoticeHost {
                    SearchScreen(
                        onOpenAlbum = { _, _ -> },
                        onOpenFolder = { id, title -> openedFolder += id to title },
                        onOpenSmartFolder = { _, _ -> },
                        viewModel = viewModel,
                    )
                }
            }
        }

        compose.runOnIdle {
            viewModel.setQuery("cats")
            viewModel.submitSearch()
        }
        compose.waitUntil(timeoutMillis = 5_000) {
            viewModel.state.value.sections.any { it.section == photos && it.hitsCount == 2 }
        }
        val first = compose.onNodeWithContentDescription("First photo").getBoundsInRoot()
        val second = compose.onNodeWithContentDescription("Second photo").getBoundsInRoot()
        assertEquals(first.top, second.top)
        assertEquals((first.right - first.left).value, (first.bottom - first.top).value, 1f)
        compose.onNodeWithTag("search-thumbnail-photo-preview", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Document preview").performScrollTo()
        compose.onNodeWithTag("search-thumbnail-file-preview", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("search-placeholder-photo-no-preview", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Folder result").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf("folder-1" to "Folder result"), openedFolder) }
        compose.waitUntil(timeoutMillis = 5_000) { history.values == listOf("cats") }

        compose.onNodeWithContentDescription("First photo").performScrollTo().performClick()
        compose.waitUntil(timeoutMillis = 5_000) {
            viewModel.state.value.sections.first { it.section == photos }.hitsCount == 3
        }
        compose.onNodeWithContentDescription("Назад").assertExists().performClick()
        compose.onNodeWithContentDescription("Third photo").assertExists()
        compose.runOnIdle { assertEquals("photo-cursor", pagesRequested.last().cursor) }
    }

    private fun hit(
        id: String,
        title: String,
        kind: SearchHitKind,
        previewUrl: String = "",
    ) = SearchHit.newBuilder()
        .setId(id)
        .setFileId("file-$id")
        .setKind(kind)
        .setTitle(title)
        .setPreviewUrl(previewUrl)
        .build()

    private fun section(
        section: SearchSection,
        hits: List<SearchHit>,
        hasMore: Boolean = false,
        cursor: String = "",
    ) = SearchSectionResult.newBuilder()
        .setSection(section)
        .addAllHits(hits)
        .setHasMore(hasMore)
        .setNextCursor(cursor)
        .build()

    private class UiSearchHistory(initial: List<String> = emptyList()) : SearchHistoryAccess {
        override val sessionActive = MutableStateFlow(true)
        override fun scopeIdentity(): String = "ui-session"
        val values = initial.toMutableList()
        override suspend fun entries(): List<String> = values.toList()
        override suspend fun record(query: String) {
            values.removeAll { it.equals(query, ignoreCase = true) }
            values.add(0, query)
        }
        override suspend fun remove(query: String) { values.removeAll { it.equals(query, ignoreCase = true) } }
        override suspend fun clearCurrent() { values.clear() }
        override suspend fun clearAll() { values.clear() }
    }
}
