package com.barkfluff.BarkCloud.data.offline

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface OfflineDao {
    @Query("SELECT * FROM offline_roots WHERE serverKey = :serverKey AND accountId = :accountId ORDER BY savedAtMillis DESC, id")
    fun observeRoots(serverKey: String, accountId: String): Flow<List<OfflineRoot>>

    @Query("SELECT * FROM offline_roots WHERE serverKey = :serverKey AND accountId = :accountId ORDER BY savedAtMillis DESC, id")
    suspend fun roots(serverKey: String, accountId: String): List<OfflineRoot>

    @Query("SELECT * FROM offline_roots WHERE id = :rootId")
    suspend fun root(rootId: String): OfflineRoot?

    @Query("SELECT * FROM offline_directories WHERE rootId = :rootId ORDER BY name COLLATE NOCASE, directoryId")
    suspend fun directories(rootId: String): List<OfflineDirectory>

    @Query("SELECT * FROM offline_files WHERE rootId = :rootId ORDER BY position")
    suspend fun files(rootId: String): List<OfflineFile>

    @Query("SELECT * FROM offline_directories WHERE rootId = :rootId ORDER BY name COLLATE NOCASE, directoryId")
    fun observeDirectories(rootId: String): Flow<List<OfflineDirectory>>

    @Query("SELECT * FROM offline_files WHERE rootId = :rootId ORDER BY position")
    fun observeFiles(rootId: String): Flow<List<OfflineFile>>

    @Query(
        "SELECT DISTINCT r.serverKey AS serverKey, r.accountId AS accountId, f.fileId AS fileId " +
            "FROM offline_files f JOIN offline_roots r ON r.id = f.rootId",
    )
    suspend fun references(): List<OfflineFileReference>

    /** Файлы, оригинал которых уже лежит на устройстве. */
    @Query(
        "SELECT DISTINCT fileId FROM file_cache_entries " +
            "WHERE scopeServer = :serverKey AND accountId = :accountId AND category = 'ORIGINAL'",
    )
    fun observeSavedFileIds(serverKey: String, accountId: String): Flow<List<String>>

    @Query("SELECT COALESCE(SUM(sizeBytes), 0) FROM file_cache_entries WHERE scopeServer = :serverKey AND accountId = :accountId")
    fun observeSizeBytes(serverKey: String, accountId: String): Flow<Long>

    @Query(
        "SELECT r.id AS rootId, COUNT(DISTINCT f.fileId) AS totalFiles, " +
            "COUNT(DISTINCT CASE WHEN c.category = 'ORIGINAL' THEN f.fileId END) AS savedFiles, " +
            "COALESCE(SUM(c.sizeBytes), 0) AS savedBytes " +
            "FROM offline_roots r " +
            "LEFT JOIN (SELECT DISTINCT rootId, fileId FROM offline_files) f ON f.rootId = r.id " +
            "LEFT JOIN file_cache_entries c " +
            "ON c.fileId = f.fileId AND c.scopeServer = r.serverKey AND c.accountId = r.accountId " +
            "WHERE r.serverKey = :serverKey AND r.accountId = :accountId GROUP BY r.id",
    )
    fun observeUsage(serverKey: String, accountId: String): Flow<List<OfflineRootUsage>>

    @Insert
    suspend fun insertRoot(root: OfflineRoot)

    @Insert
    suspend fun insertDirectories(directories: List<OfflineDirectory>)

    @Insert
    suspend fun insertFiles(files: List<OfflineFile>)

    @Query("UPDATE offline_roots SET name = :name, revision = :revision, manual = 1, state = 'PENDING' WHERE id = :rootId")
    suspend fun requestRoot(rootId: String, name: String, revision: String)

    @Query("UPDATE offline_roots SET state = :state WHERE id = :rootId AND revision = :revision")
    suspend fun setState(rootId: String, revision: String, state: OfflineRootState): Int

    @Query(
        "UPDATE offline_roots SET state = :state, manual = :manual, syncedAtMillis = COALESCE(:syncedAtMillis, syncedAtMillis) " +
            "WHERE id = :rootId AND revision = :revision",
    )
    suspend fun finishRoot(rootId: String, revision: String, state: OfflineRootState, manual: Boolean, syncedAtMillis: Long?): Int

    @Query("UPDATE offline_roots SET checkedAtMillis = :checkedAtMillis WHERE id = :rootId AND revision = :revision")
    suspend fun setChecked(rootId: String, revision: String, checkedAtMillis: Long)

    @Query("UPDATE offline_roots SET checkedAtMillis = 0 WHERE kind = 'FILE'")
    suspend fun requireFileChecks()

    /** Обходы, скачивания и сверки, начатые раньше, свой результат не запишут. */
    @Query("UPDATE offline_roots SET revision = :revision")
    suspend fun changeRevisions(revision: String)

    @Query("SELECT * FROM offline_directories")
    suspend fun allDirectories(): List<OfflineDirectory>

    @Query("SELECT DISTINCT fileId FROM offline_files WHERE entryId = :entryId")
    suspend fun fileIdsOfEntry(entryId: String): List<String>

    @Query("SELECT DISTINCT fileId FROM offline_files WHERE directoryId = :directoryId")
    suspend fun fileIdsInDirectory(directoryId: String): List<String>

    @Query("DELETE FROM offline_roots WHERE kind = :kind AND targetId = :targetId")
    suspend fun deleteTarget(kind: OfflineRootKind, targetId: String)

    @Query("DELETE FROM offline_files WHERE fileId = :fileId")
    suspend fun deleteFileEverywhere(fileId: String)

    @Query("DELETE FROM offline_directories WHERE directoryId = :directoryId")
    suspend fun deleteDirectoryEverywhere(directoryId: String)

    @Query("UPDATE offline_roots SET state = 'PAUSED' WHERE state = 'PENDING' AND serverKey = :serverKey AND accountId = :accountId")
    suspend fun pausePending(serverKey: String, accountId: String)

    @Query(
        "UPDATE offline_roots SET state = 'STOPPED', manual = 0 " +
            "WHERE (state = 'PENDING' OR manual = 1) AND serverKey = :serverKey AND accountId = :accountId",
    )
    suspend fun stopPending(serverKey: String, accountId: String)

    @Query("DELETE FROM offline_directories WHERE rootId = :rootId")
    suspend fun deleteDirectories(rootId: String)

    @Query("DELETE FROM offline_files WHERE rootId = :rootId")
    suspend fun deleteFiles(rootId: String)

    @Query("DELETE FROM offline_roots WHERE id = :rootId")
    suspend fun deleteRoot(rootId: String)

    @Query("DELETE FROM offline_roots WHERE serverKey != :serverKey OR accountId != :accountId")
    suspend fun deleteOtherScopes(serverKey: String, accountId: String)

    @Query("DELETE FROM offline_roots")
    suspend fun deleteAllRoots()

    @Transaction
    suspend fun insert(root: OfflineRoot, content: OfflineContent) {
        insertRoot(root)
        insertDirectories(content.directories)
        insertFiles(content.files.mapIndexed { index, file -> file.copy(position = index) })
    }

    /** Убирает удалённые из облака файлы отовсюду: отдельно сохранённые — вместе с записью, остальные — из состава. */
    @Transaction
    suspend fun removeDeletedFiles(fileIds: Collection<String>, revision: String) {
        changeRevisions(revision)
        fileIds.forEach { fileId ->
            deleteTarget(OfflineRootKind.FILE, fileId)
            deleteFileEverywhere(fileId)
        }
    }

    /** Убирает удалённую из облака папку со всеми известными вложенными и их файлами. */
    @Transaction
    suspend fun removeDeletedDirectory(directoryId: String, revision: String) {
        val children = allDirectories().groupBy({ it.parentId }, { it.directoryId })
        val subtree = linkedSetOf(directoryId)
        val queue = ArrayDeque(subtree)
        while (queue.isNotEmpty()) children[queue.removeFirst()]?.forEach { if (subtree.add(it)) queue.addLast(it) }
        removeDeletedFiles(subtree.flatMap { fileIdsInDirectory(it) }.distinct(), revision)
        subtree.forEach { id ->
            deleteTarget(OfflineRootKind.DIRECTORY, id)
            deleteDirectoryEverywhere(id)
        }
        // Отдельно сохранённый файл мог лежать в папке, которой нет на устройстве: его сверит ближайшее обновление.
        requireFileChecks()
    }

    /** Заменяет состав целиком; false, если сохранённый объект удалён или его ревизия сменилась. */
    @Transaction
    suspend fun publish(rootId: String, revision: String, content: OfflineContent): Boolean {
        if (root(rootId)?.revision != revision) return false
        deleteDirectories(rootId)
        deleteFiles(rootId)
        insertDirectories(content.directories)
        insertFiles(content.files.mapIndexed { index, file -> file.copy(position = index) })
        return true
    }
}
