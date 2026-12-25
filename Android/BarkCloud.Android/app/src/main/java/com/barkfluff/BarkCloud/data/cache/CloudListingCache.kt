package com.barkfluff.BarkCloud.data.cache

import coil3.disk.DiskCache
import com.google.protobuf.MessageLite
import com.barkfluff.BarkCloud.grpc.isServerRejection
import io.grpc.Status
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okio.ByteString.Companion.toByteString
import java.io.File
import java.io.IOException

/** Страница списка; [savedAtMillis] — время сохранения, если показана копия с устройства. */
internal data class ListingPage<T>(val value: T, val savedAtMillis: Long? = null)

/**
 * Last successful pages of personal cloud listings, isolated by server and sign-in session.
 * Изменения в облаке сбрасывают только затронутые страницы, см. [ListingChange].
 */
class CloudListingCache internal constructor(
    private val disk: DiskCache,
    journalFile: File,
    private val currentScope: () -> CacheScope?,
    private val hasNetwork: () -> Boolean,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val cacheLock = Mutex()
    private val journal = ListingJournal(journalFile, now)
    private var journalLoaded = false

    /** [hide] убирает из страницы удалённые записи и файлы с указанными ID. */
    internal suspend fun <T : MessageLite> read(
        group: ListingGroup,
        objectId: String?,
        request: MessageLite,
        parse: (ByteArray) -> T,
        hide: (T, Set<String>) -> T,
        fetch: suspend () -> T,
    ): ListingPage<T> {
        val scope = withContext(Dispatchers.IO) { currentScope() }
            ?: return ListingPage(withContext(Dispatchers.IO) { fetch() })
        val tags = listOfNotNull(group.name, objectId?.let(group::tag))
        val key = FileCacheKey(
            scope, request.javaClass.simpleName, request.toByteArray().toByteString().sha256().hex(),
            CacheCategory.PREVIEW,
        ).storageKey
        val (operation, canSave) = locked { journal.operation to journal.canSave(tags) }
        try {
            if (!hasNetwork()) throw Status.UNAVAILABLE.asRuntimeException()
            val response = withContext(Dispatchers.IO) { fetch() }
            val hidden = locked {
                if (canSave && journal.isCurrent(tags, operation) && currentScope() == scope) {
                    try {
                        save(key, "$operation ${now()}", response)
                    } catch (_: IOException) {
                        // A cache write failure must not drop the live response.
                    }
                }
                journal.hiddenSince(operation)
            }
            return ListingPage(hide(response, hidden))
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (Status.fromThrowable(error).code !in transientStatuses) throw error
            return locked { if (currentScope() == scope) saved(key, tags, parse, hide) else null } ?: throw error
        }
    }

    /**
     * Выполняет изменение в облаке [call] и сбрасывает затронутые им страницы. Списки сохраняются, только
     * если вызов не отправлялся или сервер явно отказал; при неизвестном исходе (обрыв связи, дедлайн,
     * отмена, непредвиденная ошибка сервера) изменение считается выполненным.
     */
    internal suspend fun <T> change(change: ListingChange, call: suspend () -> T): T {
        if (!hasNetwork()) throw Status.UNAVAILABLE.asRuntimeException()
        val id = withContext(NonCancellable) { locked { journal.begin(change) } }
        val result = try {
            call()
        } catch (error: Throwable) {
            finish(id, if (error.isServerRejection()) ListingChangeOutcome.NOT_APPLIED else ListingChangeOutcome.UNKNOWN)
            throw error
        }
        finish(id, ListingChangeOutcome.CONFIRMED)
        return result
    }

    suspend fun clear() = withContext(NonCancellable) {
        locked {
            journal.resetAll()
            clearDisk()
        }
    }

    suspend fun sizeBytes(): Long = locked { disk.size }

    private suspend fun finish(id: Long, outcome: ListingChangeOutcome) =
        withContext(NonCancellable) { locked { journal.finish(id, outcome) } }

    /**
     * Блокировка берётся и освобождается на IO: иначе её освобождение ждало бы поток вызывающего, а он
     * может стоять в runBlocking с [clear] при выходе.
     */
    private suspend fun <T> locked(block: () -> T): T = withContext(Dispatchers.IO) {
        cacheLock.withLock {
            if (!journalLoaded) {
                if (!journal.load()) clearDisk()
                journalLoaded = true
            }
            block()
        }
    }

    private fun clearDisk() = try {
        disk.clear()
    } catch (_: IOException) {
        // Журнал уже сделал оставшиеся страницы недействительными.
    }

    private fun save(key: String, metadata: String, response: MessageLite) {
        val editor = disk.openEditor(key) ?: return
        try {
            disk.fileSystem.write(editor.metadata) { writeUtf8(metadata) }
            disk.fileSystem.write(editor.data) { write(response.toByteArray()) }
            editor.commit()
        } catch (error: IOException) {
            editor.abort()
            throw error
        }
    }

    private fun <T : MessageLite> saved(
        key: String,
        tags: List<String>,
        parse: (ByteArray) -> T,
        hide: (T, Set<String>) -> T,
    ): ListingPage<T>? = try {
        disk.openSnapshot(key)?.use { snapshot ->
            val metadata = disk.fileSystem.read(snapshot.metadata) { readUtf8() }.split(' ').mapNotNull(String::toLongOrNull)
            if (metadata.size != 2) return@use null
            val (operation, savedAt) = metadata
            if (!journal.isCurrent(tags, operation)) return@use null
            val page = disk.fileSystem.read(snapshot.data) { parse(readByteArray()) }
            ListingPage(hide(page, journal.hiddenSince(operation)), savedAt)
        }
    } catch (_: IOException) {
        null
    }

    private companion object {
        val transientStatuses = setOf(Status.Code.UNAVAILABLE, Status.Code.DEADLINE_EXCEEDED)
    }
}

internal suspend fun <T : MessageLite> CloudListingCache?.readPage(
    group: ListingGroup,
    objectId: String?,
    request: MessageLite,
    parse: (ByteArray) -> T,
    hide: (T, Set<String>) -> T = { page, _ -> page },
    fetch: suspend () -> T,
): ListingPage<T> = if (this == null) ListingPage(fetch()) else read(group, objectId, request, parse, hide, fetch)

internal suspend fun <T> CloudListingCache?.applying(change: ListingChange, call: suspend () -> T): T =
    if (this == null) call() else change(change, call)
