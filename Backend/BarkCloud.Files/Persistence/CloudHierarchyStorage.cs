using System.Globalization;

using BarkCloud.Files.Domain;
using BarkCloud.Files.Helpers;
using BarkCloud.Shared.Exceptions.Files;

using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Storage;

using Npgsql;

namespace BarkCloud.Files.Persistence;

/// <summary>
/// Хранилище иерархии облачных папок и файловых записей пользователя.
/// Корневая папка не материализуется — её представляет ParentId == null / DirectoryId == null
/// в запросах, но для CloudFileEntry мы используем выделенный синтетический Guid.Empty
/// в качестве идентификатора корневой папки на уровне хранения.
/// </summary>
public class CloudHierarchyStorage : ICloudHierarchyStorage
{
    // Ограничение числа параметров в одном запросе IN (...) при обходе и суммировании поддеревьев.
    private const int MaxIdsPerQuery = 500;

    /// <summary>
    /// Синтетический идентификатор корневой директории владельца.
    /// Используется только для CloudFileEntry.DirectoryId, чтобы поддерживать
    /// уникальный индекс (OwnerId, DirectoryId, Name). Сама запись CloudDirectory
    /// с таким Id никогда не создаётся.
    /// </summary>
    public static readonly Guid RootDirectoryId = Guid.Empty;

    private readonly FilesContext _context;

    public CloudHierarchyStorage(FilesContext context)
    {
        _context = context;
    }

    // ===== Directories =====

    /// <summary>
    /// Сериализует структурные изменения дерева владельца (перемещение, удаление папок):
    /// транзакция + pg_advisory_xact_lock. Ключ отдельный от блокировки квоты (там ownerId как есть).
    /// Читать данные дерева нужно уже после захвата — иначе проверка пойдёт по устаревшему состоянию.
    /// </summary>
    public async Task<ICloudTreeLock> LockTree(long ownerId, CancellationToken cancellationToken = default)
    {
        var transaction = await _context.Database.BeginTransactionAsync(cancellationToken);
        try
        {
            await _context.LockCloudTreesAsync([ownerId], cancellationToken);
        }
        catch
        {
            await transaction.DisposeAsync();
            throw;
        }

        return new TreeLock(transaction);
    }

    private sealed class TreeLock(IDbContextTransaction transaction) : ICloudTreeLock
    {
        public Task CommitAsync(CancellationToken cancellationToken = default) =>
            transaction.CommitAsync(cancellationToken);

        public ValueTask DisposeAsync() => transaction.DisposeAsync();
    }

    public async Task<CloudDirectory?> GetDirectory(Guid id, CancellationToken cancellationToken = default)
    {
        return await _context.CloudDirectories
            .FirstOrDefaultAsync(x => x.Id == id, cancellationToken);
    }

    public async Task<CloudDirectory?> GetDirectoryAsNoTracking(Guid id, CancellationToken cancellationToken = default)
    {
        return await _context.CloudDirectories
            .AsNoTracking()
            .FirstOrDefaultAsync(x => x.Id == id, cancellationToken);
    }

    public async Task<bool> DirectoryNameExists(long ownerId, Guid? parentId, string name, CancellationToken cancellationToken = default)
    {
        return await _context.CloudDirectories
            .AsNoTracking()
            .AnyAsync(x => x.OwnerId == ownerId && x.ParentId == parentId && x.Name == name, cancellationToken);
    }

    public async Task<CloudDirectory> AddDirectory(CloudDirectory directory, CancellationToken cancellationToken = default)
    {
        _context.CloudDirectories.Add(directory);
        try
        {
            await _context.SaveChangesAsync(cancellationToken);
        }
        catch (DbUpdateException error) when (error.InnerException is PostgresException postgres && IsDirectoryNameConflict(postgres))
        {
            _context.Entry(directory).State = EntityState.Detached;
            throw new DirectoryNameConflictException();
        }
        return directory;
    }

    private static bool IsDirectoryNameConflict(PostgresException error) =>
        error.SqlState == PostgresErrorCodes.UniqueViolation && error.ConstraintName is
            "IX_CloudDirectories_OwnerId_Name" or "IX_CloudDirectories_OwnerId_ParentId_Name";

    private static bool IsSystemDirectoryConflict(PostgresException error) =>
        error.SqlState == PostgresErrorCodes.UniqueViolation && error.ConstraintName is
            "IX_CloudDirectories_OwnerId_Name" or "IX_CloudDirectories_OwnerId_SystemKind";

    /// <summary>
    /// Возвращает id системной папки владельца указанного типа, создавая её при отсутствии.
    /// Поиск идёт по флагу SystemKind (устойчив к переименованию). Если у владельца уже есть
    /// обычная папка с каноническим именем в корне — она «повышается» до системной.
    /// </summary>
    public async Task<Guid> EnsureSystemDirectory(long ownerId, CloudDirectorySystemKind kind, string canonicalName, CancellationToken cancellationToken = default)
    {
        while (true)
        {
            cancellationToken.ThrowIfCancellationRequested();
            var existing = await _context.CloudDirectories
                .AsNoTracking()
                .FirstOrDefaultAsync(x => x.OwnerId == ownerId && x.SystemKind == kind, cancellationToken);
            if (existing is not null)
                return existing.Id;

            var byName = await _context.CloudDirectories
                .AsNoTracking()
                .FirstOrDefaultAsync(x => x.OwnerId == ownerId && x.ParentId == null && x.Name == canonicalName, cancellationToken);
            if (byName?.SystemKind == CloudDirectorySystemKind.None)
            {
                try
                {
                    if (await PromoteSystemDirectory(byName.Id, ownerId, kind, canonicalName, cancellationToken) == 1)
                        return byName.Id;
                }
                catch (PostgresException error) when (IsSystemDirectoryConflict(error))
                {
                    // Другой запрос уже создал папку этого типа — перечитаем победителя.
                }
                continue;
            }

            // Если имени ещё не было, пробуем именно его: конкурентное обычное создание
            // должно привести к повторному чтению и повышению папки, а не к лишнему суффиксу.
            var name = byName is null ? canonicalName : await UniqueNameResolver.ResolveAsync(canonicalName,
                (candidate, ct) => DirectoryNameExists(ownerId, null, candidate, ct), cancellationToken);
            var now = DateTime.UtcNow;
            var directory = new CloudDirectory
            {
                Id = Guid.NewGuid(),
                OwnerId = ownerId,
                ParentId = null,
                Name = name,
                SystemKind = kind,
                CreatedAt = now,
                UpdatedAt = now
            };
            _context.CloudDirectories.Add(directory);
            try
            {
                await _context.SaveChangesAsync(cancellationToken);
                return directory.Id;
            }
            catch (DbUpdateException error) when (error.InnerException is PostgresException postgres && IsSystemDirectoryConflict(postgres))
            {
                // SaveChanges откатывает запись (и savepoint внешней транзакции), но EF всё ещё
                // считает проигравшую сущность Added. Убираем только её перед повторным чтением.
                _context.Entry(directory).State = EntityState.Detached;
            }
        }
    }

    private async Task<int> PromoteSystemDirectory(Guid id, long ownerId, CloudDirectorySystemKind kind,
        string canonicalName, CancellationToken cancellationToken)
    {
        var transaction = _context.Database.CurrentTransaction;
        var savepoint = $"ensure_system_directory_{Guid.NewGuid():N}";
        if (transaction is not null)
            await transaction.CreateSavepointAsync(savepoint, cancellationToken);

        try
        {
            // ExecuteUpdate не создаёт savepoint сам. Условие не даёт перезаписать тип
            // или повысить папку, которую между чтением и записью переименовали/переместили.
            return await _context.CloudDirectories
                .Where(x => x.Id == id && x.OwnerId == ownerId && x.ParentId == null &&
                    x.Name == canonicalName && x.SystemKind == CloudDirectorySystemKind.None)
                .ExecuteUpdateAsync(setters => setters
                    .SetProperty(x => x.SystemKind, kind)
                    .SetProperty(x => x.UpdatedAt, DateTime.UtcNow), cancellationToken);
        }
        catch
        {
            if (transaction is not null)
                await transaction.RollbackToSavepointAsync(savepoint, CancellationToken.None);
            throw;
        }
        finally
        {
            if (transaction is not null)
                await transaction.ReleaseSavepointAsync(savepoint, CancellationToken.None);
        }
    }

    public async Task UpdateDirectory(CloudDirectory directory, CancellationToken cancellationToken = default)
    {
        try
        {
            await _context.SaveChangesAsync(cancellationToken);
        }
        catch (DbUpdateException error) when (error.InnerException is PostgresException postgres && IsDirectoryNameConflict(postgres))
        {
            _context.Entry(directory).State = EntityState.Detached;
            throw new DirectoryNameConflictException();
        }
    }

    public async Task<List<CloudDirectory>> ListSubdirectories(long ownerId, Guid? parentId, CancellationToken cancellationToken = default)
    {
        return await _context.CloudDirectories
            .AsNoTracking()
            .Where(x => x.OwnerId == ownerId && x.ParentId == parentId)
            .OrderBy(x => x.Name)
            .ToListAsync(cancellationToken);
    }

    /// <summary>
    /// Возвращает все папки в поддереве, включая саму root-папку.
    /// Реализовано итеративным обходом, без рекурсивных SQL CTE — это работает
    /// одинаково на любом провайдере и не требует raw-SQL. Уже посещённые папки пропускаются:
    /// на повреждённых данных с циклом обход конечен и отдаёт каждую папку один раз.
    /// </summary>
    public async Task<List<CloudDirectory>> GetSubtree(long ownerId, Guid rootDirectoryId, CancellationToken cancellationToken = default)
    {
        var result = new List<CloudDirectory>();
        var frontier = new Queue<Guid>();
        var visited = new HashSet<Guid>();

        var root = await _context.CloudDirectories
            .FirstOrDefaultAsync(x => x.Id == rootDirectoryId && x.OwnerId == ownerId, cancellationToken);
        if (root is null)
            return result;

        result.Add(root);
        visited.Add(root.Id);
        frontier.Enqueue(root.Id);

        while (frontier.Count > 0)
        {
            var batch = new List<Guid>();
            while (frontier.Count > 0 && batch.Count < 256)
                batch.Add(frontier.Dequeue());

            var children = await _context.CloudDirectories
                .Where(x => x.OwnerId == ownerId && x.ParentId != null && batch.Contains(x.ParentId!.Value))
                .ToListAsync(cancellationToken);

            foreach (var child in children)
            {
                if (!visited.Add(child.Id))
                    continue;

                result.Add(child);
                frontier.Enqueue(child.Id);
            }
        }

        return result;
    }

    public async Task<(long FileCount, long TotalSizeBytes)> GetLiveFileStatsInDirectories(
        long ownerId, IReadOnlyCollection<Guid> directoryIds, CancellationToken cancellationToken = default)
    {
        if (directoryIds.Count == 0)
            return (0, 0);

        var aggregate = await _context.CloudFileEntries
            .AsNoTracking()
            .Where(entry => entry.OwnerId == ownerId && !entry.IsDeleted && directoryIds.Contains(entry.DirectoryId))
            .Join(_context.UploadedFiles.AsNoTracking(), entry => entry.FileId, file => file.Id, (_, file) => file.Size)
            .GroupBy(_ => 1)
            .Select(group => new
            {
                FileCount = group.LongCount(),
                TotalSizeBytes = group.Sum(size => (long?)size)
            })
            .SingleOrDefaultAsync(cancellationToken);

        return (aggregate?.FileCount ?? 0, aggregate?.TotalSizeBytes ?? 0);
    }

    /// <summary>
    /// Размеры поддеревьев папок из кеша. Устаревшие пересчитываются и сохраняются в кеш, если за время пересчёта
    /// папка не менялась. Версии в переданных папках должны быть прочитаны до этого вызова: тогда параллельная
    /// инвалидация приводит к отказу записи, а не к устаревшему значению в кеше.
    /// </summary>
    public async Task<Dictionary<Guid, long>> GetSubtreeSizes(
        long ownerId, IReadOnlyCollection<CloudDirectory> directories, CancellationToken cancellationToken = default)
    {
        var sizes = new Dictionary<Guid, long>();
        var stale = new List<CloudDirectory>();
        foreach (var directory in directories)
        {
            if (directory.SubtreeSizeBytes is { } cached)
                sizes[directory.Id] = cached;
            else
                stale.Add(directory);
        }

        if (stale.Count == 0)
            return sizes;

        // Один обход в ширину от всех устаревших папок. Запоминаем родителя каждой найденной папки:
        // живой размер папки прибавляем ко всем устаревшим предкам, включая вложенные друг в друга.
        var staleIds = stale.Select(x => x.Id).ToHashSet();
        var visited = new HashSet<Guid>(staleIds);
        var parentOf = new Dictionary<Guid, Guid>();
        var frontier = staleIds.ToList();
        while (frontier.Count > 0)
        {
            var children = new List<(Guid Id, Guid ParentId)>();
            foreach (var batch in frontier.Chunk(MaxIdsPerQuery))
            {
                var rows = await _context.CloudDirectories
                    .AsNoTracking()
                    .Where(x => x.OwnerId == ownerId && x.ParentId != null && batch.Contains(x.ParentId!.Value))
                    .Select(x => new { x.Id, ParentId = x.ParentId!.Value })
                    .ToListAsync(cancellationToken);
                children.AddRange(rows.Select(x => (x.Id, x.ParentId)));
            }

            frontier = [];
            foreach (var (id, parentId) in children)
            {
                parentOf[id] = parentId;
                if (visited.Add(id))
                    frontier.Add(id);
            }
        }

        var liveSizes = await GetLiveSizesByDirectory(ownerId, visited.ToList(), cancellationToken);
        var totals = stale.ToDictionary(x => x.Id, _ => 0L);
        foreach (var (directoryId, size) in liveSizes)
        {
            // Идём вверх по родителям; ограничение по числу посещённых папок защищает от цикла в повреждённых данных.
            var current = directoryId;
            for (var steps = 0; steps <= visited.Count; steps++)
            {
                if (staleIds.Contains(current))
                    totals[current] += size;
                if (!parentOf.TryGetValue(current, out var parent))
                    break;
                current = parent;
            }
        }

        foreach (var directory in stale)
        {
            var total = totals[directory.Id];
            sizes[directory.Id] = total;
            await _context.CloudDirectories
                .Where(x => x.Id == directory.Id && x.SizeVersion == directory.SizeVersion)
                .ExecuteUpdateAsync(s => s.SetProperty(x => x.SubtreeSizeBytes, (long?)total), cancellationToken);
        }

        return sizes;
    }

    private async Task<Dictionary<Guid, long>> GetLiveSizesByDirectory(
        long ownerId, IReadOnlyCollection<Guid> directoryIds, CancellationToken cancellationToken)
    {
        var sizes = new Dictionary<Guid, long>();
        foreach (var batch in directoryIds.Chunk(MaxIdsPerQuery))
        {
            var rows = await _context.CloudFileEntries
                .AsNoTracking()
                .Where(entry => entry.OwnerId == ownerId && !entry.IsDeleted && batch.Contains(entry.DirectoryId))
                .Join(_context.UploadedFiles.AsNoTracking(), entry => entry.FileId, file => file.Id,
                    (entry, file) => new { entry.DirectoryId, file.Size })
                .GroupBy(x => x.DirectoryId)
                .Select(group => new { DirectoryId = group.Key, TotalSizeBytes = group.Sum(x => x.Size) })
                .ToListAsync(cancellationToken);
            foreach (var row in rows)
                sizes[row.DirectoryId] = row.TotalSizeBytes;
        }

        return sizes;
    }

    public void RemoveDirectories(IEnumerable<CloudDirectory> directories)
    {
        _context.CloudDirectories.RemoveRange(directories);
    }

    // ===== File entries =====

    public async Task<CloudFileEntry?> GetFileEntry(Guid id, CancellationToken cancellationToken = default)
    {
        return await _context.CloudFileEntries
            .FirstOrDefaultAsync(x => x.Id == id, cancellationToken);
    }

    /// <summary>
    /// Живые (не в корзине) записи владельца по набору id записей — отслеживаемые,
    /// для массового мягкого удаления (мутация IsDeleted/DeletedAt/PurgeAt). Чужие,
    /// несуществующие и уже удалённые id просто не попадают в выборку.
    /// </summary>
    public async Task<List<CloudFileEntry>> GetLiveFileEntriesByIds(long ownerId, IReadOnlyCollection<Guid> entryIds, CancellationToken cancellationToken = default)
    {
        if (entryIds.Count == 0)
            return new List<CloudFileEntry>();

        return await _context.CloudFileEntries
            .Where(e => e.OwnerId == ownerId && entryIds.Contains(e.Id) && !e.IsDeleted)
            .ToListAsync(cancellationToken);
    }

    public async Task<bool> FileEntryNameExists(long ownerId, Guid directoryId, string name, CancellationToken cancellationToken = default)
    {
        return await _context.CloudFileEntries
            .AsNoTracking()
            .AnyAsync(x => x.OwnerId == ownerId && x.DirectoryId == directoryId && x.Name == name && !x.IsDeleted, cancellationToken);
    }

    /// <summary>Какие из имён уже заняты живыми записями в папке (то же сравнение, что FileEntryNameExists).</summary>
    public async Task<HashSet<string>> GetLiveFileEntryNames(long ownerId, Guid directoryId,
        IReadOnlyCollection<string> names, CancellationToken cancellationToken = default)
    {
        if (names.Count == 0)
            return new HashSet<string>(StringComparer.Ordinal);

        var taken = await _context.CloudFileEntries
            .AsNoTracking()
            .Where(x => x.OwnerId == ownerId && x.DirectoryId == directoryId && !x.IsDeleted && names.Contains(x.Name))
            .Select(x => x.Name)
            .ToListAsync(cancellationToken);
        return taken.ToHashSet(StringComparer.Ordinal);
    }

    /// <summary>
    /// Проверяет, есть ли у владельца уже живая запись для данного файла в любой директории.
    /// Гарантирует инвариант «один блоб владельца — максимум одна запись в иерархии».
    /// Записи в корзине игнорируются: их можно вытеснить повторной загрузкой того же файла.
    /// </summary>
    public async Task<bool> FileEntryExistsForFile(long ownerId, Guid fileId, CancellationToken cancellationToken = default)
    {
        return await _context.CloudFileEntries
            .AsNoTracking()
            .AnyAsync(x => x.OwnerId == ownerId && x.FileId == fileId && !x.IsDeleted, cancellationToken);
    }

    public async Task<CloudFileEntry> AddFileEntry(CloudFileEntry entry, CancellationToken cancellationToken = default)
    {
        _context.CloudFileEntries.Add(entry);
        await _context.SaveChangesAsync(cancellationToken);
        return entry;
    }

    public async Task UpdateFileEntry(CloudFileEntry entry, CancellationToken cancellationToken = default)
    {
        await _context.SaveChangesAsync(cancellationToken);
    }

    public async Task RemoveFileEntry(CloudFileEntry entry, CancellationToken cancellationToken = default)
    {
        _context.CloudFileEntries.Remove(entry);
        await _context.SaveChangesAsync(cancellationToken);
    }

    public async Task<List<CloudFileEntry>> ListFilesInDirectory(long ownerId, Guid directoryId, CancellationToken cancellationToken = default)
    {
        return await _context.CloudFileEntries
            .AsNoTracking()
            .Where(x => x.OwnerId == ownerId && x.DirectoryId == directoryId && !x.IsDeleted)
            .OrderBy(x => x.Name)
            .ToListAsync(cancellationToken);
    }

    /// <summary>
    /// Возвращает страницу живых записей каталога в стабильном порядке (Name, Id).
    /// Возвращается limit+1 элементов, чтобы вызывающий код мог определить наличие
    /// следующей страницы, не выполняя отдельный COUNT-запрос.
    /// </summary>
    public async Task<List<CloudFileEntry>> ListFilesInDirectoryPage(
        long ownerId, Guid directoryId, string? cursorName, Guid? cursorEntryId, int limit,
        CancellationToken cancellationToken = default)
    {
        var query = _context.CloudFileEntries
            .AsNoTracking()
            .Where(x => x.OwnerId == ownerId && x.DirectoryId == directoryId && !x.IsDeleted);

        if (!string.IsNullOrEmpty(cursorName) && cursorEntryId.HasValue)
        {
            var cursorId = cursorEntryId.Value;
            var cursorIdText = cursorId.ToString();
            query = query.Where(x =>
                x.Name.CompareTo(cursorName) > 0
                || (x.Name == cursorName && x.Id.ToString().CompareTo(cursorIdText) > 0));
        }

        return await query
            .OrderBy(x => x.Name)
            .ThenBy(x => x.Id)
            .Take(limit + 1)
            .ToListAsync(cancellationToken);
    }

    public async Task<SortedPage<SortedFileEntry>> ListFilesInDirectorySorted(
        long ownerId, Guid directoryId, FileSort sort, bool descending, FileSortCursor? cursor, int limit,
        CancellationToken cancellationToken = default)
    {
        var entries = _context.CloudFileEntries
            .AsNoTracking()
            .Where(x => x.OwnerId == ownerId && x.DirectoryId == directoryId && !x.IsDeleted);

        var rows = sort switch
        {
            FileSort.Name => ByName(entries, descending, cursor),
            FileSort.UploadedAt => ByDate(
                entries.Select(x => new EntryRow { Entry = x, SortAt = x.CreatedAt }), descending, cursor),
            FileSort.TakenAt => ByDate(
                from entry in entries
                join metadata in _context.FileMetadata on entry.FileId equals metadata.FileId into found
                from metadata in found.DefaultIfEmpty()
                select new EntryRow
                {
                    Entry = entry,
                    TakenAt = metadata!.TakenAt,
                    SortAt = metadata!.TakenAt ?? entry.CreatedAt
                }, descending, cursor),
            FileSort.Type => ByType(entries, descending, cursor),
            _ => throw new FileSortInvalidException()
        };

        var page = await rows.Take(limit + 1).ToListAsync(cancellationToken);
        FileSortCursor? next = null;
        if (page.Count > limit)
        {
            page.RemoveAt(page.Count - 1);
            var last = page[^1];
            next = sort switch
            {
                FileSort.Name => new FileSortCursor(sort, descending, [last.Entry.Name], last.Entry.Id),
                FileSort.Type => new FileSortCursor(
                    sort, descending, [last.TypeRank.ToString(CultureInfo.InvariantCulture), last.Extension, last.Entry.Name], last.Entry.Id),
                _ => FileSortCursor.ForDate(sort, descending, last.SortAt, last.Entry.Id)
            };
        }

        return new SortedPage<SortedFileEntry>(
            page.Select(x => new SortedFileEntry(x.Entry, x.TakenAt)).ToList(), next);
    }

    private static IQueryable<EntryRow> ByName(IQueryable<CloudFileEntry> entries, bool descending, FileSortCursor? cursor)
    {
        var rows = entries.Select(x => new EntryRow { Entry = x });
        if (cursor is not null)
        {
            var name = cursor.Keys[0];
            var id = cursor.Id.ToString();
            rows = descending
                ? rows.Where(x => x.Entry.Name.CompareTo(name) < 0
                    || (x.Entry.Name == name && x.Entry.Id.ToString().CompareTo(id) < 0))
                : rows.Where(x => x.Entry.Name.CompareTo(name) > 0
                    || (x.Entry.Name == name && x.Entry.Id.ToString().CompareTo(id) > 0));
        }

        return descending
            ? rows.OrderByDescending(x => x.Entry.Name).ThenByDescending(x => x.Entry.Id)
            : rows.OrderBy(x => x.Entry.Name).ThenBy(x => x.Entry.Id);
    }

    private static IQueryable<EntryRow> ByDate(IQueryable<EntryRow> rows, bool descending, FileSortCursor? cursor)
    {
        if (cursor is not null)
        {
            var at = cursor.DateKey();
            var id = cursor.Id.ToString();
            rows = descending
                ? rows.Where(x => x.SortAt < at || (x.SortAt == at && x.Entry.Id.ToString().CompareTo(id) < 0))
                : rows.Where(x => x.SortAt > at || (x.SortAt == at && x.Entry.Id.ToString().CompareTo(id) > 0));
        }

        return descending
            ? rows.OrderByDescending(x => x.SortAt).ThenByDescending(x => x.Entry.Id)
            : rows.OrderBy(x => x.SortAt).ThenBy(x => x.Entry.Id);
    }

    /// <summary>
    /// Категория в алфавитном порядке подписей (аудио, видео, документ, файл, фото), затем расширение и имя.
    /// </summary>
    private IQueryable<EntryRow> ByType(IQueryable<CloudFileEntry> entries, bool descending, FileSortCursor? cursor)
    {
        var rows = entries.Join(_context.UploadedFiles, entry => entry.FileId, file => file.Id, (entry, file) => new EntryRow
        {
            Entry = entry,
            TypeRank = file.MediaKind == MediaKind.Audio ? 0
                : file.MediaKind == MediaKind.Video ? 1
                : file.MediaKind == MediaKind.Document ? 2
                : file.MediaKind == MediaKind.Photo ? 4
                : 3,
            Extension = (FilesContext.RegexSubstring(entry.Name, ExtensionPattern) ?? "").ToLower()
        });
        if (cursor is not null)
        {
            var rank = cursor.IntKey();
            var extension = cursor.Keys[1];
            var name = cursor.Keys[2];
            var id = cursor.Id.ToString();
            rows = descending
                ? rows.Where(x => x.TypeRank < rank || (x.TypeRank == rank
                    && (x.Extension.CompareTo(extension) < 0 || (x.Extension == extension
                        && (x.Entry.Name.CompareTo(name) < 0
                            || (x.Entry.Name == name && x.Entry.Id.ToString().CompareTo(id) < 0))))))
                : rows.Where(x => x.TypeRank > rank || (x.TypeRank == rank
                    && (x.Extension.CompareTo(extension) > 0 || (x.Extension == extension
                        && (x.Entry.Name.CompareTo(name) > 0
                            || (x.Entry.Name == name && x.Entry.Id.ToString().CompareTo(id) > 0))))));
        }

        return descending
            ? rows.OrderByDescending(x => x.TypeRank).ThenByDescending(x => x.Extension)
                .ThenByDescending(x => x.Entry.Name).ThenByDescending(x => x.Entry.Id)
            : rows.OrderBy(x => x.TypeRank).ThenBy(x => x.Extension)
                .ThenBy(x => x.Entry.Name).ThenBy(x => x.Entry.Id);
    }

    private const string ExtensionPattern = @"\.([^.]+)$";

    private sealed class EntryRow
    {
        public required CloudFileEntry Entry { get; init; }
        public DateTime? TakenAt { get; init; }
        public DateTime SortAt { get; init; }
        public int TypeRank { get; init; }
        public string Extension { get; init; } = "";
    }

    public async Task<DirectoryViewSettings?> GetDirectoryView(
        long ownerId, Guid directoryId, CancellationToken cancellationToken = default)
    {
        return await _context.DirectoryViewSettings
            .AsNoTracking()
            .FirstOrDefaultAsync(x => x.OwnerId == ownerId && x.DirectoryId == directoryId, cancellationToken);
    }

    /// <summary>Атомарная вставка или замена: первые сохранения из двух вкладок не конфликтуют по ключу.</summary>
    public async Task SaveDirectoryView(DirectoryViewSettings settings, CancellationToken cancellationToken = default)
    {
        await _context.Database.ExecuteSqlInterpolatedAsync($"""
            INSERT INTO "DirectoryViewSettings" ("OwnerId", "DirectoryId", "Mode", "Sort", "SortDescending")
            VALUES ({settings.OwnerId}, {settings.DirectoryId}, {(int)settings.Mode}, {(int)settings.Sort}, {settings.SortDescending})
            ON CONFLICT ("OwnerId", "DirectoryId") DO UPDATE SET
                "Mode" = excluded."Mode", "Sort" = excluded."Sort", "SortDescending" = excluded."SortDescending"
            """, cancellationToken);
    }

    public async Task RemoveDirectoryViews(
        long ownerId, IReadOnlyCollection<Guid> directoryIds, CancellationToken cancellationToken = default)
    {
        await _context.DirectoryViewSettings
            .Where(x => x.OwnerId == ownerId && directoryIds.Contains(x.DirectoryId))
            .ExecuteDeleteAsync(cancellationToken);
    }

    /// <summary>
    /// Поиск живых записей файлов владельца по подстроке имени (регистронезависимо), по всему облаку.
    /// Сортировка (CreatedAt desc, Id desc), cursor-пагинация; возвращает limit+1 для определения след. страницы.
    /// <paramref name="kinds"/> — необязательный фильтр по типу медиа файла (пусто/null = все типы).
    /// </summary>
    public async Task<List<CloudFileEntry>> SearchFileEntriesPage(
        long ownerId, string query, DateTime? cursorCreatedAt, Guid? cursorEntryId, int limit,
        IReadOnlyCollection<MediaKind>? kinds = null, CancellationToken cancellationToken = default,
        bool excludeHiddenFromGallery = false)
    {
        var pattern = query.Trim().ToLower();

        var q = _context.CloudFileEntries
            .AsNoTracking()
            .Where(x => x.OwnerId == ownerId && !x.IsDeleted && x.Name.ToLower().Contains(pattern));

        // Фильтр по типу медиа — в SQL до Take(limit+1), чтобы limit/cursor оставались честными.
        if (kinds is { Count: > 0 })
            q = q.Where(x => _context.UploadedFiles.Any(f => f.Id == x.FileId && kinds.Contains(f.MediaKind)));

        if (excludeHiddenFromGallery)
            q = q.Where(x => !_context.CloudDirectories.Any(directory =>
                directory.OwnerId == ownerId && directory.Id == x.DirectoryId && directory.EffectiveHideFromGallery));

        if (cursorCreatedAt.HasValue && cursorEntryId.HasValue)
        {
            var cursorAt = DateTime.SpecifyKind(cursorCreatedAt.Value, DateTimeKind.Utc);
            var cid = cursorEntryId.Value;
            q = q.Where(x =>
                x.CreatedAt < cursorAt
                || (x.CreatedAt == cursorAt && x.Id.ToString().CompareTo(cid.ToString()) < 0));
        }

        return await q
            .OrderByDescending(x => x.CreatedAt)
            .ThenByDescending(x => x.Id)
            .Take(limit + 1)
            .ToListAsync(cancellationToken);
    }

    /// <summary>
    /// Возвращает все живые CloudFileEntry, лежащие в любой из указанных директорий
    /// (записи в корзине исключаются — их не нужно перемещать в корзину повторно).
    /// </summary>
    public async Task<List<CloudFileEntry>> GetFileEntriesInDirectories(long ownerId, IReadOnlyCollection<Guid> directoryIds, CancellationToken cancellationToken = default)
    {
        if (directoryIds.Count == 0)
            return new List<CloudFileEntry>();

        return await _context.CloudFileEntries
            .Where(x => x.OwnerId == ownerId && directoryIds.Contains(x.DirectoryId) && !x.IsDeleted)
            .ToListAsync(cancellationToken);
    }

    /// <summary>
    /// Живые (не в корзине) записи владельца для одного файла. Отслеживаемые —
    /// используются для мягкого удаления (мутация IsDeleted/DeletedAt/PurgeAt).
    /// </summary>
    public async Task<List<CloudFileEntry>> GetLiveEntriesForFile(long ownerId, Guid fileId, CancellationToken cancellationToken = default)
    {
        return await _context.CloudFileEntries
            .Where(e => e.OwnerId == ownerId && e.FileId == fileId && !e.IsDeleted)
            .ToListAsync(cancellationToken);
    }

    /// <summary>
    /// Живые (не в корзине) записи владельца для набора файлов — для подсчёта копий в галерее.
    /// </summary>
    public async Task<List<CloudFileEntry>> GetLiveEntriesForFiles(long ownerId, IReadOnlyCollection<Guid> fileIds, CancellationToken cancellationToken = default)
    {
        if (fileIds.Count == 0)
            return new List<CloudFileEntry>();

        return await _context.CloudFileEntries
            .AsNoTracking()
            .Where(e => e.OwnerId == ownerId && fileIds.Contains(e.FileId) && !e.IsDeleted)
            .ToListAsync(cancellationToken);
    }

    public async Task<Dictionary<Guid, string>> GetDirectoryPaths(long ownerId, IReadOnlyCollection<Guid> directoryIds, CancellationToken cancellationToken = default)
    {
        var known = new Dictionary<Guid, (Guid? ParentId, string Name)>();
        var pending = directoryIds.Where(id => id != RootDirectoryId).Distinct().ToList();
        // Один запрос на уровень дерева: загруженные папки дают следующий набор ещё неизвестных родителей.
        while (pending.Count > 0)
        {
            var batch = pending;
            var loaded = await _context.CloudDirectories
                .AsNoTracking()
                .Where(d => d.OwnerId == ownerId && batch.Contains(d.Id))
                .Select(d => new { d.Id, d.ParentId, d.Name })
                .ToListAsync(cancellationToken);
            foreach (var d in loaded)
                known[d.Id] = (d.ParentId, d.Name);
            pending = loaded
                .Where(d => d.ParentId.HasValue && !known.ContainsKey(d.ParentId.Value))
                .Select(d => d.ParentId!.Value)
                .Distinct()
                .ToList();
        }

        var result = new Dictionary<Guid, string>();
        foreach (var id in directoryIds.Distinct())
        {
            var names = new List<string>();
            var visited = new HashSet<Guid>();
            Guid? cursor = id == RootDirectoryId ? null : id;
            while (cursor.HasValue && visited.Add(cursor.Value) && known.TryGetValue(cursor.Value, out var dir))
            {
                names.Add(dir.Name);
                cursor = dir.ParentId;
            }
            names.Reverse();
            result[id] = "/" + string.Join('/', names);
        }
        return result;
    }

    /// <summary>
    /// Все записи владельца (включая корзину) для набора файлов — для устаревшего листинга изображений.
    /// </summary>
    public async Task<List<CloudFileEntry>> GetEntriesForFiles(long ownerId, IReadOnlyCollection<Guid> fileIds, CancellationToken cancellationToken = default)
    {
        if (fileIds.Count == 0)
            return new List<CloudFileEntry>();

        return await _context.CloudFileEntries
            .AsNoTracking()
            .Where(e => e.OwnerId == ownerId && fileIds.Contains(e.FileId))
            .ToListAsync(cancellationToken);
    }

    public void RemoveFileEntries(IEnumerable<CloudFileEntry> entries)
    {
        _context.CloudFileEntries.RemoveRange(entries);
    }

    // ===== Корзина =====

    /// <summary>
    /// Трэш-запись (в корзине или нет) по идентификатору — для restore / purge.
    /// </summary>
    public async Task<CloudFileEntry?> GetTrashedEntry(Guid id, CancellationToken cancellationToken = default)
    {
        return await _context.CloudFileEntries
            .FirstOrDefaultAsync(x => x.Id == id && x.IsDeleted, cancellationToken);
    }

    /// <summary>
    /// Страница записей в корзине владельца, отсортированных по (DeletedAt desc, Id desc),
    /// с cursor-пагинацией. Возвращает limit+1 элемент для определения наличия следующей страницы.
    /// </summary>
    public async Task<List<CloudFileEntry>> ListTrashedPage(
        long ownerId, DateTime? cursorDeletedAt, Guid? cursorEntryId, int limit, CancellationToken cancellationToken = default)
    {
        var query = _context.CloudFileEntries
            .AsNoTracking()
            .Where(x => x.OwnerId == ownerId && x.IsDeleted);

        if (cursorDeletedAt.HasValue && cursorEntryId.HasValue)
        {
            var cursorAt = DateTime.SpecifyKind(cursorDeletedAt.Value, DateTimeKind.Utc);
            var cursorId = cursorEntryId.Value;
            query = query.Where(x =>
                x.DeletedAt < cursorAt
                || (x.DeletedAt == cursorAt && x.Id.ToString().CompareTo(cursorId.ToString()) < 0));
        }

        return await query
            .OrderByDescending(x => x.DeletedAt)
            .ThenByDescending(x => x.Id)
            .Take(limit + 1)
            .ToListAsync(cancellationToken);
    }

    /// <summary>
    /// Сводка по корзине владельца: число записей и ближайшая дата авто-удаления
    /// (минимальный PurgeAt). Дёшево — два агрегата, без выгрузки страниц.
    /// </summary>
    public async Task<(int Count, DateTime? OldestPurgeAt)> GetTrashSummary(long ownerId, CancellationToken cancellationToken = default)
    {
        var query = _context.CloudFileEntries
            .AsNoTracking()
            .Where(x => x.OwnerId == ownerId && x.IsDeleted);

        var count = await query.CountAsync(cancellationToken);
        DateTime? oldestPurgeAt = count == 0
            ? null
            : await query.MinAsync(x => x.PurgeAt, cancellationToken);
        return (count, oldestPurgeAt);
    }

    /// <summary>
    /// Все записи владельца в корзине (для «Очистить корзину»).
    /// </summary>
    public async Task<List<CloudFileEntry>> GetAllTrashedEntries(long ownerId, CancellationToken cancellationToken = default)
    {
        return await _context.CloudFileEntries
            .Where(x => x.OwnerId == ownerId && x.IsDeleted)
            .ToListAsync(cancellationToken);
    }

    /// <summary>
    /// Пачка просроченных записей корзины (PurgeAt в прошлом) — для фонового воркера.
    /// </summary>
    public async Task<List<CloudFileEntry>> GetExpiredTrashedEntries(DateTime now, int batchSize, CancellationToken cancellationToken = default)
    {
        return await _context.CloudFileEntries
            .Where(x => x.IsDeleted && x.PurgeAt != null && x.PurgeAt <= now)
            .OrderBy(x => x.PurgeAt)
            .Take(batchSize)
            .ToListAsync(cancellationToken);
    }

    /// <summary>
    /// Из набора <paramref name="fileIds"/> возвращает те, что для владельца «эффективно в корзине»:
    /// есть запись в корзине и нет ни одной живой записи. Используется для скрытия таких файлов
    /// из галереи и альбомов.
    /// </summary>
    public async Task<HashSet<Guid>> GetEffectivelyTrashedFileIds(long ownerId, IReadOnlyCollection<Guid> fileIds, CancellationToken cancellationToken = default)
    {
        if (fileIds.Count == 0)
            return new HashSet<Guid>();

        var states = await _context.CloudFileEntries
            .AsNoTracking()
            .Where(x => x.OwnerId == ownerId && fileIds.Contains(x.FileId))
            .Select(x => new { x.FileId, x.IsDeleted })
            .ToListAsync(cancellationToken);

        return states
            .GroupBy(x => x.FileId)
            .Where(g => g.Any(x => x.IsDeleted) && g.All(x => x.IsDeleted))
            .Select(g => g.Key)
            .ToHashSet();
    }

    /// <summary>
    /// Сохраняет все накопленные изменения в контексте.
    /// </summary>
    public Task SaveChangesAsync(CancellationToken cancellationToken = default)
    {
        return _context.SaveChangesAsync(cancellationToken);
    }
}
