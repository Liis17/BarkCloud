package com.barkfluff.BarkCloud.ui.search

import androidx.lifecycle.SavedStateHandle
import barkcloud.files.FilesApiOuterClass.SearchHit
import barkcloud.files.FilesApiOuterClass.SearchHitKind
import barkcloud.files.FilesApiOuterClass.SearchSection
import barkcloud.files.FilesApiOuterClass.SearchSectionPage
import barkcloud.files.FilesApiOuterClass.SearchSectionResult
import com.barkfluff.BarkCloud.R
import com.barkfluff.BarkCloud.data.cloud.CloudRepository
import com.barkfluff.BarkCloud.data.search.SearchHistoryAccess
import com.barkfluff.BarkCloud.support.MainDispatcherRule
import io.grpc.Status
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SearchViewModelTest {
    @get:Rule val main = MainDispatcherRule()
    private val repository = mockk<CloudRepository>()

    @Test
    fun `typing is debounced and all sends only the five supported sections`() = runTest {
        coEvery { repository.search(any(), any()) } returns listOf(section(SearchSection.SEARCH_SECTION_FILES, hit("file-1")))
        val vm = SearchViewModel(repository)

        vm.setQuery(" ca ")
        advanceTimeBy(200)
        vm.setQuery(" cats ")
        advanceTimeBy(349)
        coVerify(exactly = 0) { repository.search(any(), any()) }
        advanceTimeBy(1)
        runCurrent()

        coVerify(exactly = 0) { repository.search("ca", any()) }
        coVerify(exactly = 1) {
            repository.search(
                "cats",
                match { pages ->
                    pages.map { it.section } == listOf(
                        SearchSection.SEARCH_SECTION_PHOTOS,
                        SearchSection.SEARCH_SECTION_VIDEOS,
                        SearchSection.SEARCH_SECTION_FILES,
                        SearchSection.SEARCH_SECTION_ALBUMS,
                        SearchSection.SEARCH_SECTION_FOLDERS,
                    ) && pages.all { it.limit == 20 && it.cursor.isEmpty() }
                },
            )
        }

        vm.setQuery("x")
        advanceUntilIdle()
        assertTrue(vm.state.value.sections.isEmpty())
        assertFalse(vm.state.value.isLoading)
    }

    @Test
    fun `selected type sends one section and cancels an old response`() = runTest {
        val oldReply = CompletableDeferred<List<SearchSectionResult>>()
        coEvery { repository.search("cats", any()) } coAnswers { oldReply.await() }
        coEvery { repository.search("cats", match { it.singleOrNull()?.section == SearchSection.SEARCH_SECTION_PHOTOS }) } returns
            listOf(section(SearchSection.SEARCH_SECTION_PHOTOS, hit("photo-1", SearchHitKind.SEARCH_HIT_KIND_PHOTO)))
        val vm = SearchViewModel(repository)
        vm.setQuery("cats")
        advanceTimeBy(350)
        runCurrent()

        vm.setType(SearchType.PHOTOS)
        advanceUntilIdle()
        oldReply.complete(listOf(section(SearchSection.SEARCH_SECTION_FILES, hit("stale"))))
        advanceUntilIdle()

        assertEquals(SearchType.PHOTOS, vm.state.value.type)
        assertEquals(SearchSection.SEARCH_SECTION_PHOTOS, vm.state.value.sections.single().section)
        assertEquals("photo-1", vm.state.value.sections.single().hitsList.single().id)
        assertNull(vm.state.value.initialErrorRes)
    }

    @Test
    fun `stale error from previous query cannot replace the current result`() = runTest {
        coEvery { repository.search("old", any()) } coAnswers {
            withContext(NonCancellable) { delay(1_000) }
            throw IllegalStateException("private server detail")
        }
        coEvery { repository.search("new", any()) } returns listOf(
            section(SearchSection.SEARCH_SECTION_FILES, hit("current")),
        )
        val vm = SearchViewModel(repository)
        vm.setQuery("old")
        advanceTimeBy(350)
        runCurrent()
        vm.setQuery("new")
        advanceUntilIdle()

        assertEquals(
            "current",
            vm.state.value.sections.first { it.section == SearchSection.SEARCH_SECTION_FILES }.hitsList.single().id,
        )
        assertNull(vm.state.value.initialErrorRes)
        assertFalse(vm.state.value.isLoading)
    }

    @Test
    fun `append failure preserves hits cursor and retry deduplicates page overlap`() = runTest {
        val first = section(SearchSection.SEARCH_SECTION_FILES, hit("one"), hasMore = true, cursor = "next")
        val album = section(SearchSection.SEARCH_SECTION_ALBUMS, hit("album", SearchHitKind.SEARCH_HIT_KIND_ALBUM))
        coEvery { repository.search(any(), match { it.all { page -> page.cursor.isEmpty() } }) } returns listOf(first, album)
        val vm = SearchViewModel(repository)
        vm.setType(SearchType.FILES)
        vm.setQuery("cats")
        advanceUntilIdle()

        coEvery { repository.search(any(), match { it.singleOrNull()?.cursor == "next" }) } throws
            IllegalStateException("private server detail")
        vm.loadMore(vm.state.value.sections.single())
        advanceUntilIdle()

        assertEquals(R.string.cloud_error_generic, vm.state.value.appendErrors[SearchSection.SEARCH_SECTION_FILES])
        assertEquals(listOf("one"), vm.state.value.sections.single().hitsList.map { it.id })
        assertEquals("next", vm.state.value.sections.single().nextCursor)
        assertFalse(vm.state.value.loadingMore.contains(SearchSection.SEARCH_SECTION_FILES))

        coEvery { repository.search(any(), match { it.singleOrNull()?.cursor == "next" }) } returns listOf(
            section(
                SearchSection.SEARCH_SECTION_FILES,
                hit("one"),
                hit("two"),
                hasMore = false,
            ),
        )
        vm.retryMore(SearchSection.SEARCH_SECTION_FILES)
        advanceUntilIdle()

        assertEquals(listOf("one", "two"), vm.state.value.sections.single().hitsList.map { it.id })
        assertNull(vm.state.value.appendErrors[SearchSection.SEARCH_SECTION_FILES])
        assertEquals(2, vm.state.value.pagesCompleted[SearchSection.SEARCH_SECTION_FILES])
    }

    @Test
    fun `query change while appending ignores the late page`() = runTest {
        val append = CompletableDeferred<List<SearchSectionResult>>()
        val first = section(SearchSection.SEARCH_SECTION_FILES, hit("one"), hasMore = true, cursor = "next")
        coEvery { repository.search("old", match { it.all { page -> page.cursor.isEmpty() } }) } returns listOf(first)
        coEvery { repository.search("old", match { it.singleOrNull()?.cursor == "next" }) } coAnswers { append.await() }
        coEvery { repository.search("new", any()) } returns listOf(
            section(SearchSection.SEARCH_SECTION_FILES, hit("new-result")),
        )
        val vm = SearchViewModel(repository)
        vm.setType(SearchType.FILES)
        vm.setQuery("old")
        advanceUntilIdle()
        vm.loadMore(vm.state.value.sections.single())
        runCurrent()
        vm.setQuery("new")
        advanceUntilIdle()
        append.complete(listOf(section(SearchSection.SEARCH_SECTION_FILES, hit("stale-page"))))
        advanceUntilIdle()

        assertEquals(listOf("new-result"), vm.state.value.sections.single().hitsList.map { it.id })
        assertTrue(vm.state.value.appendErrors.isEmpty())
    }

    @Test
    fun `explicit search while appending rejects old page and cursor`() = runTest {
        val oldAppend = CompletableDeferred<List<SearchSectionResult>>()
        var rootRequests = 0
        coEvery {
            repository.search("cats", match { it.singleOrNull()?.section == SearchSection.SEARCH_SECTION_FILES && it.single().cursor.isEmpty() })
        } coAnswers {
            if (rootRequests++ == 0) listOf(section(SearchSection.SEARCH_SECTION_FILES, hit("old"), hasMore = true, cursor = "old-cursor"))
            else listOf(section(SearchSection.SEARCH_SECTION_FILES, hit("fresh"), hasMore = true, cursor = "fresh-cursor"))
        }
        coEvery {
            repository.search("cats", match { it.singleOrNull()?.cursor == "old-cursor" })
        } coAnswers { withContext(NonCancellable) { oldAppend.await() } }
        coEvery {
            repository.search("cats", match { it.singleOrNull()?.cursor == "fresh-cursor" })
        } returns listOf(section(SearchSection.SEARCH_SECTION_FILES, hit("fresh-page")))

        val vm = SearchViewModel(repository)
        vm.setType(SearchType.FILES)
        vm.setQuery("cats")
        advanceUntilIdle()
        vm.loadMore(vm.state.value.sections.single())
        runCurrent()

        vm.submitSearch()
        advanceUntilIdle()
        oldAppend.complete(listOf(section(SearchSection.SEARCH_SECTION_FILES, hit("stale-page"))))
        advanceUntilIdle()

        assertEquals(listOf("fresh"), vm.state.value.sections.single().hitsList.map { it.id })
        assertTrue(vm.state.value.loadingMore.isEmpty())
        assertEquals("fresh-cursor", vm.state.value.sections.single().nextCursor)

        vm.loadMore(vm.state.value.sections.single())
        advanceUntilIdle()

        assertEquals(listOf("fresh", "fresh-page"), vm.state.value.sections.single().hitsList.map { it.id })
        coVerify(exactly = 1) { repository.search("cats", match { it.singleOrNull()?.cursor == "fresh-cursor" }) }
    }

    @Test
    fun `unrequested server sections are ignored`() = runTest {
        coEvery { repository.search(any(), any()) } returns listOf(
            section(SearchSection.SEARCH_SECTION_PHOTOS, hit("photo", SearchHitKind.SEARCH_HIT_KIND_PHOTO)),
            section(SearchSection.SEARCH_SECTION_SHARED, hit("shared")),
        )
        val vm = SearchViewModel(repository)
        vm.setType(SearchType.PHOTOS)
        vm.setQuery("cat")
        advanceUntilIdle()

        assertEquals(listOf(SearchSection.SEARCH_SECTION_PHOTOS), vm.state.value.sections.map { it.section })
    }

    @Test
    fun `search without a network reports the missing network`() = runTest {
        coEvery { repository.search(any(), any()) } throws Status.UNAVAILABLE.asRuntimeException()
        val vm = SearchViewModel(repository, hasNetwork = { false })

        vm.setQuery("cats")
        advanceUntilIdle()

        assertEquals(R.string.cloud_error_no_network, vm.state.value.initialErrorRes)
    }

    @Test
    fun `history changes only after explicit actions and restore does not record`() = runTest {
        val history = FakeSearchHistory("scope-a")
        coEvery { repository.search(any(), any()) } returns listOf(
            section(SearchSection.SEARCH_SECTION_PHOTOS, hit("photo", SearchHitKind.SEARCH_HIT_KIND_PHOTO)),
        )
        val vm = SearchViewModel(repository, history)
        vm.setQuery(" cats ")
        advanceUntilIdle()
        assertTrue(history.values.isEmpty())

        vm.submitSearch()
        advanceUntilIdle()
        assertEquals(listOf("cats"), history.values)

        vm.setQuery("dogs")
        advanceUntilIdle()
        assertEquals(listOf("cats"), history.values)
        vm.recordCurrentQuery()
        advanceUntilIdle()
        assertEquals(listOf("dogs", "cats"), history.values)
        vm.selectHistory("cats")
        advanceUntilIdle()
        assertEquals("cats", vm.state.value.query)
        assertEquals(listOf("cats", "dogs"), history.values)
    }

    @Test
    fun `saved query restores once only for the same scope and valid type`() = runTest {
        val history = FakeSearchHistory("scope-a")
        coEvery { repository.search(any(), any()) } returns listOf(
            section(SearchSection.SEARCH_SECTION_VIDEOS, hit("video", SearchHitKind.SEARCH_HIT_KIND_VIDEO)),
        )
        val sameScope = SearchViewModel(
            repository,
            history,
            SavedStateHandle(mapOf("search.query" to "video", "search.type" to "VIDEOS", "search.scope" to "scope-a")),
        )
        advanceUntilIdle()
        assertEquals(SearchType.VIDEOS, sameScope.state.value.type)
        coVerify(exactly = 1) {
            repository.search("video", match { it.map(SearchSectionPage::getSection) == listOf(SearchSection.SEARCH_SECTION_VIDEOS) })
        }
        assertTrue(history.values.isEmpty())

        val foreignScope = SearchViewModel(
            repository,
            history.copy(scope = "scope-b"),
            SavedStateHandle(mapOf("search.query" to "private", "search.type" to "PHOTOS", "search.scope" to "scope-a")),
        )
        advanceUntilIdle()
        assertEquals("", foreignScope.state.value.query)
        assertEquals(SearchType.ALL, foreignScope.state.value.type)
        coVerify(exactly = 0) { repository.search("private", any()) }
    }

    @Test
    fun `unknown saved type falls back to all supported sections`() = runTest {
        val history = FakeSearchHistory("scope-a")
        coEvery { repository.search(any(), any()) } returns emptyList()
        val vm = SearchViewModel(
            repository,
            history,
            SavedStateHandle(mapOf("search.query" to "cats", "search.type" to "TRACKS", "search.scope" to "scope-a")),
        )
        advanceUntilIdle()

        assertEquals(SearchType.ALL, vm.state.value.type)
        coVerify(exactly = 1) {
            repository.search(
                "cats",
                match { pages -> pages.map { it.section } == SearchType.ALL.sections },
            )
        }
    }

    @Test
    fun `logout clears visible and saved search state`() = runTest {
        val history = FakeSearchHistory("scope-a")
        val savedState = SavedStateHandle()
        coEvery { repository.search(any(), any()) } returns listOf(
            section(SearchSection.SEARCH_SECTION_FILES, hit("private-result")),
        )
        val vm = SearchViewModel(repository, history, savedState)
        vm.setQuery("private query")
        advanceUntilIdle()
        assertEquals("private query", savedState.get<String>("search.query"))

        history.sessionActive.value = false
        advanceUntilIdle()

        assertEquals("", vm.state.value.query)
        assertTrue(vm.state.value.sections.isEmpty())
        assertEquals("", savedState.get<String>("search.query"))
        assertNull(savedState.get<String>("search.scope"))
    }

    private fun hit(id: String, kind: SearchHitKind = SearchHitKind.SEARCH_HIT_KIND_FILE): SearchHit =
        SearchHit.newBuilder().setId(id).setFileId("file-$id").setKind(kind).setTitle(id).build()

    private fun section(
        section: SearchSection,
        vararg hits: SearchHit,
        hasMore: Boolean = false,
        cursor: String = "",
    ): SearchSectionResult = SearchSectionResult.newBuilder()
        .setSection(section)
        .addAllHits(hits.toList())
        .setHasMore(hasMore)
        .setNextCursor(cursor)
        .build()
}

private class FakeSearchHistory(var scope: String) : SearchHistoryAccess {
    override val sessionActive = kotlinx.coroutines.flow.MutableStateFlow(true)
    val values = mutableListOf<String>()
    override fun scopeIdentity(): String? = scope.takeIf { sessionActive.value }
    override suspend fun entries(): List<String> = values.toList()
    override suspend fun record(query: String) {
        val clean = query.trim()
        values.removeAll { it.equals(clean, ignoreCase = true) }
        values.add(0, clean)
    }
    override suspend fun remove(query: String) { values.removeAll { it.equals(query, ignoreCase = true) } }
    override suspend fun clearCurrent() { values.clear() }
    override suspend fun clearAll() { values.clear() }
    fun copy(scope: String) = FakeSearchHistory(scope)
}
