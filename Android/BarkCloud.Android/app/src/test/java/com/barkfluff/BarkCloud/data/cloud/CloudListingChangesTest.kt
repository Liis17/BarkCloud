package com.barkfluff.BarkCloud.data.cloud

import barkcloud.files.AlbumApiGrpcKt
import barkcloud.files.CloudApiGrpcKt
import barkcloud.files.DynamicFolderApiGrpcKt
import barkcloud.files.FilesApiOuterClass.*
import coil3.disk.DiskCache
import com.barkfluff.BarkCloud.data.cache.CacheScope
import com.barkfluff.BarkCloud.data.cache.CloudListingCache
import com.barkfluff.BarkCloud.grpc.GrpcManager
import io.grpc.Metadata
import io.grpc.Status
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import okio.Path.Companion.toOkioPath
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Таблица сбросов: какие сохранённые страницы остаются без сети после каждой операции в облаке.
 * В каждом списке файлов лежат f1 (запись e1) и f2 (запись e2).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CloudListingChangesTest {
    @get:Rule val temp = TemporaryFolder()

    private val cloudStub = mockk<CloudApiGrpcKt.CloudApiCoroutineStub>()
    private val albumStub = mockk<AlbumApiGrpcKt.AlbumApiCoroutineStub>()
    private val dynamicStub = mockk<DynamicFolderApiGrpcKt.DynamicFolderApiCoroutineStub>()
    private val grpc = mockk<GrpcManager>()
    private val pagesDirectory by lazy { temp.newFolder() }
    private val journal by lazy { File(temp.newFolder(), "journal") }
    private var online = true
    private var session: String? = "session"
    private var nowMillis = 1_000_000L
    private var disk: DiskCache? = null
    private lateinit var cache: CloudListingCache
    private lateinit var cloud: CloudRepository
    private lateinit var albums: AlbumRepository
    private lateinit var dynamic: DynamicFolderRepository

    /** Страницы по имени: запрос через репозиторий возвращает показанные файлы. */
    private val pages: Map<String, suspend () -> List<String>> = linkedMapOf(
        "MEDIA" to { cloud.listUserMedia(CloudMediaKind.PHOTO).items.map { it.id } },
        "DIRECTORY:" to { cloud.listDirectoryPage("").files.map { it.fileId } },
        "DIRECTORY:a" to { cloud.listDirectoryPage("a").files.map { it.fileId } },
        "DIRECTORY:b" to { cloud.listDirectoryPage("b").files.map { it.fileId } },
        "PATHS" to { cloud.path("a").map { it.id } },
        "TRASH" to { cloud.listTrash().items.map { it.fileId } },
        "FAVORITES" to { cloud.listFavorites().items.map { it.asset.id } },
        "ALBUMS" to { albums.listAlbums().albums.map { it.id } },
        "ALBUM:x" to { albums.listItems("x").items.map { it.id } },
        "ALBUM:y" to { albums.listItems("y").items.map { it.id } },
        "DYNAMIC" to { dynamic.listFolders().folders.map { it.id } },
        "DYNAMIC:items" to { dynamic.listItems("d").items.map { it.id } },
    )
    private val directories = setOf("DIRECTORY:", "DIRECTORY:a", "DIRECTORY:b")
    private val albumPages = setOf("ALBUM:x", "ALBUM:y")
    private val dynamicPages = setOf("DYNAMIC", "DYNAMIC:items")
    private val filePages = setOf("MEDIA", "FAVORITES", "DYNAMIC:items") + directories + albumPages

    init {
        every { grpc.cloudStub() } returns cloudStub
        every { grpc.albumStub() } returns albumStub
        every { grpc.dynamicFolderStub() } returns dynamicStub
        every { cloudStub.withDeadlineAfter(any(), any()) } returns cloudStub
        every { albumStub.withDeadlineAfter(any(), any()) } returns albumStub
        every { dynamicStub.withDeadlineAfter(any(), any()) } returns dynamicStub

        val files = listOf("1", "2").map { UploadFileInfo.newBuilder().setId("f$it").build() }
        val entries = listOf("1", "2").map { FileEntryInfo.newBuilder().setId("e$it").setFileId("f$it").build() }
        val media = files.zip(entries) { file, entry -> UserImageItem.newBuilder().setFile(file).addEntryIds(entry.id).build() }
        coEvery { cloudStub.listUserMedia(any(), any()) } returns ListUserMediaResponse.newBuilder().addAllItems(media).build()
        coEvery { cloudStub.listDirectoryDetailed(any(), any()) } returns DirectoryListingDetailed.newBuilder()
            .addAllFiles(files.zip(entries) { file, entry -> FileEntryDetailed.newBuilder().setEntry(entry).setFile(file).build() }).build()
        coEvery { cloudStub.getPath(any(), any()) } returns
            PathResponse.newBuilder().addSegments(PathSegment.newBuilder().setId("a")).build()
        coEvery { cloudStub.listTrash(any(), any()) } returns ListTrashResponse.newBuilder()
            .addItems(TrashEntry.newBuilder().setEntry(FileEntryInfo.newBuilder().setId("e0").setFileId("f0"))).build()
        coEvery { cloudStub.listFavorites(any(), any()) } returns ListFavoritesResponse.newBuilder()
            .addAllItems(files.map { FavoriteEntry.newBuilder().setFile(it).build() }).build()
        coEvery { albumStub.listAlbums(any(), any()) } returns
            ListAlbumsResponse.newBuilder().addAlbums(AlbumInfo.newBuilder().setId("x")).build()
        coEvery { albumStub.listAlbumItems(any(), any()) } returns ListAlbumItemsResponse.newBuilder()
            .addAllItems(files.map { AlbumItemEntry.newBuilder().setFile(it).build() }).build()
        coEvery { dynamicStub.listDynamicFolders(any(), any()) } returns
            ListDynamicFoldersResponse.newBuilder().addFolders(DynamicFolderInfo.newBuilder().setId("d")).build()
        coEvery { dynamicStub.listDynamicFolderItems(any(), any()) } returns
            ListDynamicFolderItemsResponse.newBuilder().addAllItems(media).build()

        val ok = CloudEmpty.getDefaultInstance()
        coEvery { cloudStub.addFavorite(any(), any()) } returns ok
        coEvery { cloudStub.removeFavorite(any(), any()) } returns ok
        coEvery { cloudStub.createDirectory(any(), any()) } returns DirectoryInfo.getDefaultInstance()
        coEvery { cloudStub.renameDirectory(any(), any()) } returns ok
        coEvery { cloudStub.moveDirectory(any(), any()) } returns ok
        coEvery { cloudStub.deleteDirectory(any(), any()) } returns ok
        coEvery { cloudStub.attachFile(any(), any()) } returns ok
        coEvery { cloudStub.renameFileEntry(any(), any()) } returns ok
        coEvery { cloudStub.moveFileEntry(any(), any()) } returns ok
        coEvery { cloudStub.deleteFileEntry(any(), any()) } returns ok
        coEvery { cloudStub.deleteUserMedia(any(), any()) } returns ok
        coEvery { cloudStub.restoreFromTrash(any(), any()) } returns ok
        coEvery { cloudStub.deleteFromTrash(any(), any()) } returns ok
        coEvery { cloudStub.emptyTrash(any(), any()) } returns ok
        coEvery { cloudStub.createArchive(any(), any()) } returns CreateArchiveResponse.getDefaultInstance()
        coEvery { albumStub.createAlbum(any(), any()) } returns AlbumInfo.getDefaultInstance()
        coEvery { albumStub.updateAlbum(any(), any()) } returns AlbumInfo.getDefaultInstance()
        coEvery { albumStub.deleteAlbum(any(), any()) } returns ok
        coEvery { albumStub.addItemsToAlbum(any(), any()) } returns ok
        coEvery { albumStub.removeItemsFromAlbum(any(), any()) } returns ok
        coEvery { dynamicStub.createDynamicFolder(any(), any()) } returns DynamicFolderInfo.getDefaultInstance()
        coEvery { dynamicStub.updateDynamicFolder(any(), any()) } returns DynamicFolderInfo.getDefaultInstance()
        coEvery { dynamicStub.deleteDynamicFolder(any(), any()) } returns ok
    }

    @After fun tearDown() { disk?.shutdown() }

    /** Новый процесс: диск и журнал читаются заново. */
    private fun restart() {
        disk?.shutdown()
        val opened = DiskCache.Builder().directory(pagesDirectory.toOkioPath()).maxSizeBytes(4L * 1024 * 1024).build()
        disk = opened
        cache = CloudListingCache(opened, journal, { session?.let { CacheScope("server", it) } }, { online }, { nowMillis })
        cloud = CloudRepository(grpc, mockk(relaxed = true), cache)
        albums = AlbumRepository(grpc, cache)
        dynamic = DynamicFolderRepository(grpc, cache)
    }

    private suspend fun loadAll() {
        online = true
        pages.values.forEach { it() }
    }

    /** Что видно без сети после перезапуска; сброшенные страницы отсутствуют. */
    private suspend fun offline(): Map<String, List<String>> {
        online = false
        restart()
        return buildMap {
            pages.forEach { (name, read) -> runCatching { read() }.onSuccess { put(name, it) } }
        }
    }

    private fun assertDrops(vararg expected: Collection<String>, change: suspend () -> Unit) = runTest {
        restart()
        loadAll()
        change()
        assertEquals(pages.keys - expected.flatMap { it }.toSet(), offline().keys)
    }

    @Test fun `favorites`() {
        assertDrops(setOf("FAVORITES")) { cloud.addFavorite("f1") }
        assertDrops(setOf("FAVORITES")) { cloud.removeFavorite("f1") }
    }

    @Test fun `album changes`() {
        assertDrops(setOf("ALBUMS")) { albums.createAlbum("new") }
        assertDrops(setOf("ALBUMS", "ALBUM:x")) { albums.updateAlbum("x", name = "new") }
        assertDrops(setOf("ALBUMS", "ALBUM:x")) { albums.deleteAlbum("x") }
        assertDrops(setOf("ALBUMS", "ALBUM:x")) { albums.addItems("x", listOf("f1")) }
        assertDrops(setOf("ALBUMS", "ALBUM:x")) { albums.removeItems("x", listOf("f1")) }
    }

    @Test fun `directory creation`() {
        assertDrops(setOf("DIRECTORY:a")) { cloud.createDirectory("a", "new") }
        assertDrops(setOf("DIRECTORY:")) { cloud.createDirectory("", "new") }
    }

    @Test fun `file rename and move`() {
        val common = setOf("MEDIA", "FAVORITES") + dynamicPages
        assertDrops(common, setOf("DIRECTORY:a")) { cloud.renameFileEntry("e1", "new", "a") }
        assertDrops(common, setOf("DIRECTORY:a", "DIRECTORY:")) { cloud.moveFileEntry("e1", "", "a") }
        assertDrops(common, directories) { cloud.renameFileEntry("e1", "new") }
        assertDrops(common, directories) { cloud.moveFileEntry("e1", "b") }
    }

    @Test fun `directory rename and move`() {
        assertDrops(directories, dynamicPages, setOf("PATHS")) { cloud.renameDirectory("a", "new") }
        assertDrops(directories, dynamicPages, setOf("PATHS")) { cloud.moveDirectory("a", "b") }
    }

    @Test fun `file deletion keeps other lists without the file`() {
        assertDrops(setOf("TRASH", "ALBUMS")) { cloud.deleteUserMedia("f1") }
        assertDrops(setOf("TRASH", "ALBUMS")) { cloud.deleteFileEntry("e1", "f1") }
        runTest {
            restart()
            loadAll()
            cloud.deleteFileEntry("e1", "f1")
            offline().filterKeys { it in filePages }.forEach { (page, files) -> assertEquals(page, listOf("f2"), files) }
        }
    }

    @Test fun `deletion of an entry with an unknown file drops lists that cannot be filtered`() = runTest {
        restart()
        loadAll()
        cloud.deleteFileEntry("e1")
        val offline = offline()
        assertEquals(directories + "PATHS", offline.keys)
        assertEquals(listOf("f2"), offline["DIRECTORY:a"])
    }

    @Test fun `directory deletion`() = assertDrops(pages.keys) { cloud.deleteDirectory("a") }

    @Test fun `purge`() {
        val expected = setOf("TRASH", "ALBUMS", "FAVORITES") + albumPages
        assertDrops(expected) { cloud.deleteFromTrash("e0") }
        assertDrops(expected) { cloud.emptyTrash() }
    }

    @Test fun `archive goes straight to trash`() = assertDrops(setOf("TRASH")) { cloud.createPhotoArchive(listOf("f1", "f2")) }

    @Test fun `restore`() {
        assertDrops(pages.keys - "PATHS") { cloud.restoreFromTrash("e1", "f1") }
        runTest {
            restart()
            loadAll()
            cloud.deleteFileEntry("e1", "f1")
            cloud.restoreFromTrash("e1", "f1")
            loadAll()
            offline().filterKeys { it in filePages }.forEach { (page, files) -> assertEquals(page, listOf("f1", "f2"), files) }
        }
    }

    @Test fun `file attachment`() {
        val common = setOf("MEDIA") + dynamicPages
        assertDrops(common, setOf("DIRECTORY:a")) { cloud.attachFile("f3", "a", "new") }
        assertDrops(common, directories) { cloud.attachFile("f3", "", "new", routeByMediaKind = true) }
    }

    @Test fun `dynamic folders`() {
        assertDrops(dynamicPages) { dynamic.create("new", DfCombinator.forNumber(0), emptyList(), DfViewMode.forNumber(0)) }
        assertDrops(dynamicPages) { dynamic.update("d", "new", DfCombinator.forNumber(0), emptyList(), DfViewMode.forNumber(0)) }
        assertDrops(dynamicPages) { dynamic.delete("d") }
    }

    @Test fun `change rejected by the server keeps every list`() = assertDrops {
        val rejections = listOf(
            Status.PERMISSION_DENIED.asException(),
            Status.UNAUTHENTICATED.asException(),
            Status.FAILED_PRECONDITION.asException(errorCode("99E39F5F-6D5E-4B3C-8E5E-3C5B4B1C0001")),
            Status.UNKNOWN.asException(errorCode("99E39F5F-6D5E-4B3C-8E5E-3C5B4B1C0001")),
        )
        rejections.forEach {
            coEvery { cloudStub.deleteUserMedia(any(), any()) } throws it
            assertTrue(runCatching { cloud.deleteUserMedia("f1") }.isFailure)
        }
    }

    @Test fun `unexpected server error counts as applied`() = assertDrops(setOf("TRASH", "ALBUMS", "FAVORITES") + albumPages) {
        coEvery { cloudStub.emptyTrash(any(), any()) } throws
            Status.UNKNOWN.asException(errorCode("BDF4009D-24D0-4E0C-A10C-AEF33E0D0022"))
        assertTrue(runCatching { cloud.emptyTrash() }.isFailure)
    }

    @Test fun `connection lost after sending counts as applied`() = runTest {
        restart()
        loadAll()
        coEvery { cloudStub.deleteUserMedia(any(), any()) } throws Status.UNAVAILABLE.asException()
        assertTrue(runCatching { cloud.deleteUserMedia("f1") }.isFailure)
        val offline = offline()
        assertEquals(pages.keys - setOf("TRASH", "ALBUMS"), offline.keys)
        offline.filterKeys { it in filePages }.forEach { (page, files) -> assertEquals(page, listOf("f2"), files) }
    }

    @Test fun `change without a network is not sent and keeps every list`() = assertDrops {
        online = false
        val error = runCatching { cloud.deleteUserMedia("f1") }.exceptionOrNull()
        assertEquals(Status.Code.UNAVAILABLE, Status.fromThrowable(error).code)
        coVerify(exactly = 0) { cloudStub.deleteUserMedia(any(), any()) }
    }

    private fun errorCode(code: String) = Metadata().apply {
        put(Metadata.Key.of("x-error-code", Metadata.ASCII_STRING_MARSHALLER), code)
    }

    @Test fun `response requested before a deletion is shown without the deleted file`() = runTest {
        restart()
        val started = CompletableDeferred<Unit>()
        val response = CompletableDeferred<ListUserMediaResponse>()
        val live = cloudStub.listUserMedia(ListUserMediaRequest.getDefaultInstance())
        coEvery { cloudStub.listUserMedia(any(), any()) } coAnswers { started.complete(Unit); response.await() }
        val late = async { cloud.listUserMedia(CloudMediaKind.PHOTO) }
        started.await()
        cloud.deleteUserMedia("f1")
        response.complete(live)

        assertEquals(listOf("f2"), late.await().items.map { it.id })
        assertNull(late.await().savedAtMillis)
        assertEquals(listOf("f2"), offline()["MEDIA"])

        // У файла осталась другая запись: ответ на новый запрос показывает его снова, в том числе без сети.
        online = true
        coEvery { cloudStub.listUserMedia(any(), any()) } returns live
        assertEquals(listOf("f1", "f2"), cloud.listUserMedia(CloudMediaKind.PHOTO).items.map { it.id })
        assertEquals(listOf("f1", "f2"), offline()["MEDIA"])
    }

    @Test fun `change interrupted by process death counts as applied after restart`() = runTest {
        restart()
        loadAll()
        interruptDeletion()
        val offline = offline()
        assertEquals(pages.keys - setOf("TRASH", "ALBUMS"), offline.keys)
        assertEquals(listOf("f2"), offline["ALBUM:x"])
    }

    /** Копия журнала на момент вызова сервера возвращается после отмены: процесс не дожил до завершения. */
    private suspend fun TestScope.interruptDeletion() {
        val called = CompletableDeferred<Unit>()
        coEvery { cloudStub.deleteUserMedia(any(), any()) } coAnswers { called.complete(Unit); awaitCancellation() }
        val deletion: Job = launch { cloud.deleteUserMedia("f1") }
        called.await()
        val intent = journal.readBytes()
        deletion.cancelAndJoin()
        journal.writeBytes(intent)
    }

    @Test fun `cancelled change counts as applied`() = assertDrops(setOf("FAVORITES")) {
        coEvery { cloudStub.addFavorite(any(), any()) } throws CancellationException()
        runCatching { cloud.addFavorite("f1") }
    }

    @Test fun `damaged or missing journal clears the cache`() = runTest {
        restart()
        loadAll()
        cloud.addFavorite("f1")
        journal.writeText(journal.readText().dropLast(5))
        assertEquals(emptySet<String>(), offline().keys)

        loadAll()
        assertEquals(pages.keys, offline().keys)
        journal.delete()
        assertEquals(emptySet<String>(), offline().keys)
    }

    @Test fun `late commit after a deadline does not fix the old page`() = runTest {
        restart()
        loadAll()
        coEvery { cloudStub.addFavorite(any(), any()) } throws Status.DEADLINE_EXCEEDED.asException()
        runCatching { cloud.addFavorite("f3") }
        nowMillis += 59_000
        // Сервер ещё не применил изменение: ответ показан, но не сохранён.
        assertEquals(2, cloud.listFavorites().items.size)
        assertEquals(pages.keys - "FAVORITES", offline().keys)

        nowMillis += 1_000
        loadAll()
        assertEquals(pages.keys, offline().keys)
    }

    @Test fun `deadline on a deletion does not fix pages with the file`() = runTest {
        restart()
        loadAll()
        coEvery { cloudStub.deleteUserMedia(any(), any()) } throws Status.DEADLINE_EXCEEDED.asException()
        runCatching { cloud.deleteUserMedia("f1") }
        loadAll()
        val offline = offline()
        assertEquals(pages.keys - setOf("TRASH", "ALBUMS"), offline.keys)
        assertEquals(listOf("f2"), offline["MEDIA"])
        assertEquals(listOf("f2"), offline["DIRECTORY:a"])
    }

    @Test fun `too many hidden files drop everything`() = runTest {
        restart()
        loadAll()
        repeat(1_000) { cloud.deleteUserMedia("other-$it") }
        assertEquals(pages.keys - setOf("TRASH", "ALBUMS"), offline().keys)
        online = true
        cloud.deleteUserMedia("other-1000")
        assertEquals(emptySet<String>(), offline().keys)
    }

    @Test fun `clear removes pages and reports the size`() = runTest {
        restart()
        loadAll()
        assertTrue(cache.sizeBytes() > 0)
        cache.clear()
        assertEquals(0L, cache.sizeBytes())
        assertEquals(emptySet<String>(), offline().keys)
    }

    @Test fun `saved page carries its time and a server response does not`() = runTest {
        restart()
        assertNull(cloud.listTrash().savedAtMillis)
        nowMillis += 5_000
        online = false
        assertEquals(1_000_000L, cloud.listTrash().savedAtMillis)
        assertNotNull(cloud.listTrash().items.single())
    }

    @Test fun `every confirmed deletion is announced and a failed one is not`() = runTest {
        restart()
        val events = mutableListOf<CloudLibraryChange>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { CloudLibraryChanges.events.toList(events) }

        cloud.deleteUserMedia("f1")
        cloud.deleteFileEntry("e1", "f1")
        cloud.deleteDirectory("a")
        val confirmed = listOf(
            CloudLibraryChange.FileDeleted("f1"),
            CloudLibraryChange.EntryDeleted("e1", "f1"),
            CloudLibraryChange.DirectoryDeleted("a"),
        )
        assertEquals(confirmed, events)

        val error = Status.UNAVAILABLE.asException()
        coEvery { cloudStub.deleteUserMedia(any(), any()) } throws error
        coEvery { cloudStub.deleteFileEntry(any(), any()) } throws error
        coEvery { cloudStub.deleteDirectory(any(), any()) } throws error
        listOf<suspend () -> Unit>(
            { cloud.deleteUserMedia("f2") },
            { cloud.deleteFileEntry("e2", "f2") },
            { cloud.deleteDirectory("b") },
        ).forEach { delete -> assertTrue(runCatching { delete() }.isFailure) }
        assertEquals(confirmed, events)
    }
}
