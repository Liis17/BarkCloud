package com.barkfluff.BarkCloud.data.offline

import com.barkfluff.BarkCloud.data.cache.CacheScope
import com.barkfluff.BarkCloud.data.cache.FileCacheKey
import com.barkfluff.BarkCloud.data.cloud.CloudDirectoryPage
import com.barkfluff.BarkCloud.net.DownloadHttpException
import com.google.protobuf.Timestamp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Приводит сохранённое на устройстве к составу облака. Удаляет только локальные копии и только когда сервер
 * это подтвердил: полным обходом, повторённым дважды, или прямым ответом об отсутствии.
 */
class OfflineSynchronizer(
    private val library: OfflineLibrary,
    private val remote: OfflineRemote,
    private val currentScope: () -> CacheScope?,
    private val usableSpaceBytes: () -> Long,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    private val rootLocks = ConcurrentHashMap<String, Mutex>()

    private enum class PassResult { DONE, RETRY, STALE }

    /**
     * Обновляет сохранённое текущего аккаунта; [manualOnly] — только запрошенное вручную.
     * [onDownload] вызывается перед каждым скачиванием. Возвращает true, если проход стоит повторить;
     * при [lastAttempt] повтора не будет, и ручной запрос снимается.
     */
    suspend fun sync(manualOnly: Boolean, lastAttempt: Boolean, onDownload: suspend () -> Unit): Boolean {
        val scope = currentScope() ?: return false
        val handledRevisions = HashMap<String, String?>()
        var retry = !checkDeleted() && !lastAttempt
        var queue = library.roots(scope).filter { !manualOnly || it.manual }
        while (queue.isNotEmpty()) {
            if (!checkFiles(queue) && !lastAttempt) retry = true
            for (root in queue) {
                if (syncRoot(scope, root.id, manualOnly, lastAttempt, onDownload)) retry = true
                handledRevisions[root.id] = library.root(root.id)?.revision
            }
            // Запросы, пришедшие во время работы: иначе они ждали бы паузы её повтора.
            queue = library.roots(scope).filter { it.manual && handledRevisions[it.id] != it.revision }
        }
        return retry
    }

    private suspend fun syncRoot(
        scope: CacheScope,
        rootId: String,
        manualOnly: Boolean,
        lastAttempt: Boolean,
        onDownload: suspend () -> Unit,
    ): Boolean {
        rootLocks.getOrPut(rootId) { Mutex() }.withLock {
            try {
                while (true) {
                    val root = library.root(rootId) ?: return false
                    // Остановленное пользователем качается только по новому запросу.
                    if (root.state == OfflineRootState.STOPPED) return false
                    if (root.scope != scope || currentScope() != scope || (manualOnly && !root.manual)) return false
                    when (runPass(root, lastAttempt, onDownload)) {
                        PassResult.DONE -> return false
                        PassResult.RETRY -> return true
                        // Объект запросили заново, удалили или сменился аккаунт: решает перечитанная запись.
                        PassResult.STALE -> library.collectGarbage()
                    }
                }
            } finally {
                library.setProgress(rootId, null)
                // Объект могли удалить, пока скачивался его файл: такой файл уже никому не нужен.
                withContext(NonCancellable) { if (library.root(rootId) == null) library.collectGarbage() }
            }
        }
    }

    private suspend fun runPass(root: OfflineRoot, lastAttempt: Boolean, onDownload: suspend () -> Unit): PassResult {
        library.setProgress(root.id, OfflineProgress(0, 0))
        if (root.kind != OfflineRootKind.FILE) {
            val content = try {
                collect(root)
            } catch (error: CancellationException) {
                throw error
            } catch (_: OfflineSourceMissingException) {
                library.removeMissing(root)
                return PassResult.STALE
            } catch (_: Exception) {
                val state = if (root.state == OfflineRootState.READY) OfflineRootState.READY else OfflineRootState.INCOMPLETE
                return failed(root, state, lastAttempt)
            }
            if (!library.publish(root, content)) return PassResult.STALE
        }
        return download(root, lastAttempt, onDownload)
    }

    private suspend fun failed(root: OfflineRoot, state: OfflineRootState, lastAttempt: Boolean): PassResult = when {
        !library.finish(root, state, manual = root.manual && !lastAttempt, synced = false) -> PassResult.STALE
        lastAttempt -> PassResult.DONE
        else -> PassResult.RETRY
    }

    private suspend fun download(root: OfflineRoot, lastAttempt: Boolean, onDownload: suspend () -> Unit): PassResult {
        val files = library.filesOf(root.id).distinctBy { it.fileId }
        var failures = 0
        var failuresInRow = 0
        var pendingMarked = false
        files.forEachIndexed { index, file ->
            library.setProgress(root.id, OfflineProgress(index, files.size))
            for (part in parts(root, file)) {
                if (isSaved(part.key)) continue
                if (!library.isCurrent(root)) return PassResult.STALE
                if (part.isOriginal && !pendingMarked) {
                    library.setState(root, OfflineRootState.PENDING)
                    pendingMarked = true
                }
                if (usableSpaceBytes() - part.sizeBytes < RESERVED_BYTES) {
                    val finished = library.finish(root, OfflineRootState.NO_SPACE, manual = false, synced = false)
                    return if (finished) PassResult.DONE else PassResult.STALE
                }
                if (part.isOriginal) onDownload()
                try {
                    library.files.load(part.key, part.fileName, sourceUrl = part.url)
                    failuresInRow = 0
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    // Картинки нет на сервере: файл открывается и без неё.
                    if (!part.isOriginal && error is DownloadHttpException && error.code in MISSING_CODES) continue
                    failures++
                    // Подряд не скачивается ничего: связи нет, остальные файлы ждут следующей попытки.
                    if (++failuresInRow >= MAX_FAILURES_IN_ROW) return failed(root, OfflineRootState.INCOMPLETE, lastAttempt)
                    if (part.isOriginal) return@forEachIndexed
                }
            }
        }
        if (failures > 0) return failed(root, OfflineRootState.INCOMPLETE, lastAttempt)
        val finished = library.finish(root, OfflineRootState.READY, manual = false, synced = true)
        return if (finished) PassResult.DONE else PassResult.STALE
    }

    /** Что скачивается для файла; [url] пуст у оригинала: ссылку на него выдаёт сервер. */
    private class Part(val key: FileCacheKey, val fileName: String, val url: String? = null, val sizeBytes: Long = 0) {
        val isOriginal get() = url == null
    }

    private fun parts(root: OfflineRoot, file: OfflineFile): List<Part> = listOfNotNull(
        Part(FileCacheKey.original(root.scope, file.fileId), file.fileName, sizeBytes = file.fileSize),
        file.previewUrl?.let { Part(FileCacheKey.preview(root.scope, file.fileId, file.previewFileId, it), "preview.jpg", it) },
        file.jpegViewUrl?.let { Part(FileCacheKey.jpegView(root.scope, file.fileId, file.jpegViewFileId), "jpeg-view.jpg", it) },
    )

    private suspend fun isSaved(key: FileCacheKey): Boolean = try {
        library.files.get(key) != null
    } catch (_: IOException) {
        false
    }

    /**
     * Состав альбома или папки. Если чего-то из сохранённого не хватает, сразу идёт второй обход: файл могли переименовать
     * или переместить между страницами. Остаётся всё, что нашёл хотя бы один из двух.
     */
    private suspend fun collect(root: OfflineRoot): OfflineContent {
        val first = traverse(root)
        val found = first.files.mapTo(HashSet()) { it.entryId }
        if (library.filesOf(root.id).all { it.entryId in found }) return first
        val second = traverse(root)
        val directories = second.directories.mapTo(HashSet()) { it.directoryId }
        val files = second.files.mapTo(HashSet()) { it.entryId }
        return OfflineContent(
            directories = second.directories + first.directories.filterNot { it.directoryId in directories },
            files = second.files + first.files.filterNot { it.entryId in files },
        )
    }

    private suspend fun traverse(root: OfflineRoot): OfflineContent = when (root.kind) {
        OfflineRootKind.ALBUM -> OfflineContent(emptyList(), traverseAlbum(root))
        OfflineRootKind.DIRECTORY -> traverseDirectory(root)
        OfflineRootKind.FILE -> error("Состав отдельного файла не обходится")
    }

    private suspend fun traverseAlbum(root: OfflineRoot): List<OfflineFile> {
        val files = LinkedHashMap<String, OfflineFile>()
        val cursors = HashSet<Pair<Timestamp?, String>>()
        var cursorAddedAt: Timestamp? = null
        var cursorFileId = ""
        do {
            if (!cursors.add(cursorAddedAt to cursorFileId)) throw IOException("Сервер повторил курсор альбома")
            val page = remote.albumPage(root.targetId, cursorAddedAt, cursorFileId)
            page.items.forEach { files[it.id] = OfflineFile.from(root.id, it) }
            cursorAddedAt = page.nextCursorAddedAt
            cursorFileId = page.nextCursorFileId
        } while (page.hasMore)
        return files.values.toList()
    }

    private suspend fun traverseDirectory(root: OfflineRoot): OfflineContent {
        val directories = LinkedHashMap<String, OfflineDirectory>()
        val files = LinkedHashMap<String, OfflineFile>()
        val queue = ArrayDeque(listOf(root.targetId))
        while (queue.isNotEmpty()) {
            val directoryId = queue.removeFirst()
            val cursors = HashSet<Pair<String?, String>>()
            var cursorName: String? = null
            var cursorEntryId = ""
            do {
                if (!cursors.add(cursorName to cursorEntryId)) throw IOException("Сервер повторил курсор папки")
                val page = directoryPage(root, directoryId, cursorName, cursorEntryId)
                page.subdirs.forEach { directory ->
                    if (directory.id != root.targetId && directory.id !in directories) {
                        directories[directory.id] = OfflineDirectory.from(root.id, directory).copy(parentId = directoryId)
                        queue.addLast(directory.id)
                    }
                }
                page.files.forEach { files[it.id] = OfflineFile.from(root.id, directoryId, it) }
                cursorName = page.nextCursorName
                cursorEntryId = page.nextCursorEntryId
            } while (page.hasMore)
        }
        return OfflineContent(directories.values.toList(), files.values.toList())
    }

    private suspend fun directoryPage(
        root: OfflineRoot,
        directoryId: String,
        cursorName: String?,
        cursorEntryId: String,
    ): CloudDirectoryPage = try {
        remote.directoryPage(directoryId, cursorName, cursorEntryId)
    } catch (error: OfflineSourceMissingException) {
        if (directoryId == root.targetId) throw error
        // Вложенную папку удалили во время обхода: обход неполный, сама сохранённая папка на месте.
        throw IOException("Папка изменилась во время обхода", error)
    }

    /**
     * Сверяет то, что могло уйти вместе с удалённым в приложении; false, если на что-то сервер не ответил:
     * оно остаётся до следующего обновления. Только метаданные: ничего не качает и не возобновляет.
     */
    suspend fun checkDeleted(): Boolean {
        val scope = currentScope() ?: return true
        var complete = true
        library.uncheckedFiles(scope).forEach { fileId ->
            val copies = library.copies(fileId)
            val holders = copies.mapNotNull { library.root(it.rootId) }.distinct()
            val live = if (copies.isEmpty()) false else orNull { remote.hasLiveEntry(fileId, copies.first().kind) }
            if (live == null || !library.fileChecked(fileId, holders, live)) complete = false
        }
        library.roots(scope).filter { it.kind == OfflineRootKind.DIRECTORY && it.checkRequired }.forEach { root ->
            val exists = orNull {
                try {
                    remote.directoryPage(root.targetId, null, "")
                    true
                } catch (_: OfflineSourceMissingException) {
                    false
                }
            }
            when (exists) {
                true -> library.markChecked(root)
                false -> library.removeMissing(root)
                null -> complete = false
            }
        }
        return complete
    }

    /** Сверяет отдельно сохранённые файлы с облаком; false, если сверка не удалась и её стоит повторить. */
    private suspend fun checkFiles(roots: List<OfflineRoot>): Boolean {
        val due = roots.filter { root ->
            root.kind == OfflineRootKind.FILE &&
                ((root.manual && root.syncedAtMillis != null) || nowMillis() - root.checkedAtMillis >= CHECK_INTERVAL_MILLIS)
        }
        if (due.isEmpty()) return true
        val trash = orNull { trashedFileIds() } ?: return false
        var complete = true
        due.forEach { root ->
            val file = library.filesOf(root.id).firstOrNull() ?: return@forEach
            val gone = orNull {
                !remote.isFileAvailable(root.targetId) ||
                    (root.targetId in trash && !remote.hasLiveEntry(root.targetId, file.kind))
            }
            when (gone) {
                true -> library.removeMissing(root)
                false -> library.markChecked(root)
                // Ответ неоднозначен: файл остаётся до следующей сверки.
                null -> complete = false
            }
        }
        return complete
    }

    private suspend fun <T : Any> orNull(call: suspend () -> T): T? = try {
        call()
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        null
    }

    private suspend fun trashedFileIds(): Set<String> {
        val fileIds = HashSet<String>()
        val cursors = HashSet<Pair<Timestamp?, String>>()
        var cursorDeletedAt: Timestamp? = null
        var cursorEntryId = ""
        do {
            if (!cursors.add(cursorDeletedAt to cursorEntryId)) throw IOException("Сервер повторил курсор корзины")
            val page = remote.trashPage(cursorDeletedAt, cursorEntryId)
            page.items.mapTo(fileIds) { it.fileId }
            cursorDeletedAt = page.nextCursorDeletedAt
            cursorEntryId = page.nextCursorEntryId
        } while (page.hasMore)
        return fileIds
    }

    companion object {
        /** Скачивание останавливается, если после него осталось бы меньше. */
        const val RESERVED_BYTES = 500L * 1024 * 1024
        private const val CHECK_INTERVAL_MILLIS = 24L * 60 * 60 * 1000
        private const val MAX_FAILURES_IN_ROW = 3
        private val MISSING_CODES = setOf(404, 410)
    }
}
