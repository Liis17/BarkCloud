using BarkCloud.Files.Domain;

namespace BarkCloud.Files.Persistence;

public interface ICloudHierarchyStorage
{
    Task<ICloudTreeLock> LockTree(long ownerId, CancellationToken cancellationToken = default);
    Task<CloudDirectory?> GetDirectory(Guid id, CancellationToken cancellationToken = default);
    Task<CloudDirectory?> GetDirectoryAsNoTracking(Guid id, CancellationToken cancellationToken = default);
    Task<bool> DirectoryNameExists(long ownerId, Guid? parentId, string name, CancellationToken cancellationToken = default);
    Task<CloudDirectory> AddDirectory(CloudDirectory directory, CancellationToken cancellationToken = default);
    Task<Guid> EnsureSystemDirectory(long ownerId, CloudDirectorySystemKind kind, string canonicalName, CancellationToken cancellationToken = default);
    Task UpdateDirectory(CloudDirectory directory, CancellationToken cancellationToken = default);
    Task<List<CloudDirectory>> ListSubdirectories(long ownerId, Guid? parentId, CancellationToken cancellationToken = default);
    Task<List<CloudDirectory>> GetSubtree(long ownerId, Guid rootDirectoryId, CancellationToken cancellationToken = default);
    Task<(long FileCount, long TotalSizeBytes)> GetLiveFileStatsInDirectories(
        long ownerId, IReadOnlyCollection<Guid> directoryIds, CancellationToken cancellationToken = default);
    /// <summary>
    /// Размеры поддеревьев папок: из кеша, устаревшие пересчитываются. Версии кеша в папках — прочитанные до вызова.
    /// </summary>
    Task<Dictionary<Guid, long>> GetSubtreeSizes(
        long ownerId, IReadOnlyCollection<CloudDirectory> directories, CancellationToken cancellationToken = default);
    void RemoveDirectories(IEnumerable<CloudDirectory> directories);
    Task<CloudFileEntry?> GetFileEntry(Guid id, CancellationToken cancellationToken = default);
    Task<List<CloudFileEntry>> GetLiveFileEntriesByIds(long ownerId, IReadOnlyCollection<Guid> entryIds, CancellationToken cancellationToken = default);
    Task<bool> FileEntryNameExists(long ownerId, Guid directoryId, string name, CancellationToken cancellationToken = default);
    Task<HashSet<string>> GetLiveFileEntryNames(long ownerId, Guid directoryId, IReadOnlyCollection<string> names, CancellationToken cancellationToken = default);
    Task<bool> FileEntryExistsForFile(long ownerId, Guid fileId, CancellationToken cancellationToken = default);
    Task<CloudFileEntry> AddFileEntry(CloudFileEntry entry, CancellationToken cancellationToken = default);
    /// <summary>
    /// Сохраняет изменённые поля записи, отслеживаемой тем же контекстом после GetFileEntry.
    /// </summary>
    Task UpdateFileEntry(CloudFileEntry entry, CancellationToken cancellationToken = default);
    Task RemoveFileEntry(CloudFileEntry entry, CancellationToken cancellationToken = default);
    Task<List<CloudFileEntry>> ListFilesInDirectory(long ownerId, Guid directoryId, CancellationToken cancellationToken = default);
    Task<List<CloudFileEntry>> ListFilesInDirectoryPage(
        long ownerId, Guid directoryId, string? cursorName, Guid? cursorEntryId, int limit,
        CancellationToken cancellationToken = default);
    /// <summary>
    /// Страница живых записей папки в выбранном порядке. TakenAt заполняется только для <see cref="FileSort.TakenAt"/>.
    /// </summary>
    Task<SortedPage<SortedFileEntry>> ListFilesInDirectorySorted(
        long ownerId, Guid directoryId, FileSort sort, bool descending, FileSortCursor? cursor, int limit,
        CancellationToken cancellationToken = default);
    /// <summary>Настройки вида папки; для корня — <see cref="CloudHierarchyStorage.RootDirectoryId"/>. null — не настроены.</summary>
    Task<DirectoryViewSettings?> GetDirectoryView(long ownerId, Guid directoryId, CancellationToken cancellationToken = default);
    Task SaveDirectoryView(DirectoryViewSettings settings, CancellationToken cancellationToken = default);
    Task RemoveDirectoryViews(long ownerId, IReadOnlyCollection<Guid> directoryIds, CancellationToken cancellationToken = default);
    Task<List<CloudFileEntry>> SearchFileEntriesPage(long ownerId, string query, DateTime? cursorCreatedAt, Guid? cursorEntryId, int limit, IReadOnlyCollection<MediaKind>? kinds = null, CancellationToken cancellationToken = default, bool excludeHiddenFromGallery = false);
    Task<List<CloudFileEntry>> GetFileEntriesInDirectories(long ownerId, IReadOnlyCollection<Guid> directoryIds, CancellationToken cancellationToken = default);
    Task<List<CloudFileEntry>> GetLiveEntriesForFile(long ownerId, Guid fileId, CancellationToken cancellationToken = default);
    Task<List<CloudFileEntry>> GetLiveEntriesForFiles(long ownerId, IReadOnlyCollection<Guid> fileIds, CancellationToken cancellationToken = default);
    /// <summary>
    /// Пути папок владельца от корня: "/" для корня, иначе "/A/B". Предки читаются пакетно по уровням дерева.
    /// </summary>
    Task<Dictionary<Guid, string>> GetDirectoryPaths(long ownerId, IReadOnlyCollection<Guid> directoryIds, CancellationToken cancellationToken = default);
    Task<List<CloudFileEntry>> GetEntriesForFiles(long ownerId, IReadOnlyCollection<Guid> fileIds, CancellationToken cancellationToken = default);
    void RemoveFileEntries(IEnumerable<CloudFileEntry> entries);
    Task<CloudFileEntry?> GetTrashedEntry(Guid id, CancellationToken cancellationToken = default);
    Task<List<CloudFileEntry>> ListTrashedPage(long ownerId, DateTime? cursorDeletedAt, Guid? cursorEntryId, int limit, CancellationToken cancellationToken = default);
    Task<(int Count, DateTime? OldestPurgeAt)> GetTrashSummary(long ownerId, CancellationToken cancellationToken = default);
    Task<List<CloudFileEntry>> GetAllTrashedEntries(long ownerId, CancellationToken cancellationToken = default);
    Task<List<CloudFileEntry>> GetExpiredTrashedEntries(DateTime now, int batchSize, CancellationToken cancellationToken = default);
    Task<HashSet<Guid>> GetEffectivelyTrashedFileIds(long ownerId, IReadOnlyCollection<Guid> fileIds, CancellationToken cancellationToken = default);
    Task SaveChangesAsync(CancellationToken cancellationToken = default);
}

/// <summary>Запись папки и дата создания содержимого, если она известна.</summary>
public sealed record SortedFileEntry(CloudFileEntry Entry, DateTime? TakenAt);
