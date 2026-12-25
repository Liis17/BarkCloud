package com.barkfluff.BarkCloud.data.offline

import com.barkfluff.BarkCloud.data.cache.FileCacheEntry
import com.barkfluff.BarkCloud.data.cache.FileCacheIndex

/**
 * Индекс офлайн-файлов с копией в памяти. Каждое чтение превью сначала спрашивает офлайн-хранилище,
 * и промах не должен стоить запроса к базе.
 */
class OfflineFileIndex(private val stored: FileCacheIndex) : FileCacheIndex {
    @Volatile private var entries: LinkedHashMap<String, FileCacheEntry>? = null

    private suspend fun entries(): LinkedHashMap<String, FileCacheEntry> =
        entries ?: stored.all().associateByTo(LinkedHashMap()) { it.key.storageKey }.also { entries = it }

    override suspend fun get(storageKey: String): FileCacheEntry? = entries()[storageKey]

    override suspend fun all(): List<FileCacheEntry> = entries().values.toList()

    override suspend fun upsert(entry: FileCacheEntry) {
        val loaded = entries()
        // Лимита и срока у хранилища нет: время чтения не нужно, а его запись перезапускала бы потоки Room.
        if (loaded[entry.key.storageKey]?.copy(lastUsedAt = entry.lastUsedAt) == entry) return
        stored.upsert(entry)
        loaded[entry.key.storageKey] = entry
    }

    override suspend fun delete(storageKey: String) {
        val loaded = entries()
        stored.delete(storageKey)
        loaded.remove(storageKey)
    }

    override suspend fun clear() {
        stored.clear()
        entries = null
    }

    // Лимита у хранилища нет: вытеснять нечего, и считать общий размер при каждом чтении не нужно.
    override suspend fun totalSizeBytes(): Long = 0L
}
