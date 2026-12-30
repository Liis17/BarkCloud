using BarkCloud.Files.Domain;
using BarkCloud.Shared.Exceptions.Files;

using Microsoft.EntityFrameworkCore;

namespace BarkCloud.Files.Persistence;

public class UploadedFilesStorage : IUploadedFilesStorage
{

    private readonly FilesContext _context;

    public UploadedFilesStorage(FilesContext context)
    {
        _context = context;
    }

    public async Task<UploadFile> AddToStorage(UploadFile file)
    {
        _context.UploadedFiles.Add(file);

        await _context.SaveChangesAsync();

        return file;
    }

    public async Task UpdateFile(UploadFile file)
    {
        _context.UploadedFiles.Update(file);
        // Владельцев меняют только атомарные операции (FileOwnership): список в устаревшем снимке
        // файла затёр бы параллельно добавленных или снятых владельцев.
        _context.Entry(file).Property(f => f.Uploaders).IsModified = false;
        await _context.SaveChangesAsync();
    }

    public async Task<Dictionary<Guid, FilePlaceholder>> GetPlaceholdersForFiles(
        IEnumerable<Guid> fileIds, CancellationToken cancellationToken = default)
    {
        var ids = fileIds.Distinct().ToArray();
        if (ids.Length == 0)
            return [];

        return await _context.FilePlaceholders.AsNoTracking()
            .Where(x => ids.Contains(x.FileId))
            .ToDictionaryAsync(x => x.FileId, cancellationToken);
    }

    /// <summary>
    /// Adds a user to the uploaders list if not already present (атомарно, см. <see cref="FileOwnership"/>).
    /// </summary>
    public Task AddUploaderToFile(Guid fileId, long userId) =>
        _context.AddUploaderAsync(fileId, userId);

    public async Task<UploadFile?> GetFile(Guid id)
    {
        return await _context.UploadedFiles
            .AsNoTracking()
            .FirstOrDefaultAsync(x => x.Id == id);
    }

    public async Task<List<UploadFile>> GetFiles(List<Guid> ids)
    {
        return await _context.UploadedFiles
            .AsNoTracking()
            .WhereReady()
            .Where(x => ids.Contains(x.Id))
            .ToListAsync();
    }

    /// <summary>
    /// Deletes an UploadFile record by its ID (used for cleanup during deduplication).
    /// </summary>
    public async Task DeleteFile(Guid fileId)
    {
        var file = await _context.UploadedFiles.FirstOrDefaultAsync(x => x.Id == fileId);
        if (file != null)
        {
            _context.UploadedFiles.Remove(file);
            await _context.SaveChangesAsync();
        }
    }

    /// <summary>
    /// Находит оригинал, у которого есть превью с указанным идентификатором.
    /// Используется при отдаче превью по публичной ссылке (/download/{previewId}).
    /// </summary>
    public async Task<UploadFile?> GetOriginalByPreviewFileId(Guid previewFileId, CancellationToken cancellationToken = default)
    {
        var preview = await _context.FilePreviews
            .AsNoTracking()
            .FirstOrDefaultAsync(x => x.PreviewFileId == previewFileId, cancellationToken);

        return preview is null
            ? null
            : await _context.UploadedFiles
                .AsNoTracking()
                .FirstOrDefaultAsync(x => x.Id == preview.OriginalFileId, cancellationToken);
    }

    /// <summary>
    /// Возвращает все превью оригинала.
    /// </summary>
    public async Task<List<FilePreview>> GetPreviewsForFile(Guid originalFileId, CancellationToken cancellationToken = default)
    {
        return await _context.FilePreviews
            .AsNoTracking()
            .Where(x => x.OriginalFileId == originalFileId)
            .OrderBy(x => x.TargetWidth)
            .ToListAsync(cancellationToken);
    }

    /// <summary>
    /// Возвращает превью пачкой по списку оригиналов: ключ — OriginalFileId, значение — отсортированные превью.
    /// Оригиналы без превью в результате отсутствуют.
    /// </summary>
    public async Task<Dictionary<Guid, List<FilePreview>>> GetPreviewsForFiles(IEnumerable<Guid> originalFileIds, CancellationToken cancellationToken = default)
    {
        var ids = originalFileIds as IReadOnlyCollection<Guid> ?? originalFileIds.ToList();
        if (ids.Count == 0)
            return new Dictionary<Guid, List<FilePreview>>();

        var previews = await _context.FilePreviews
            .AsNoTracking()
            .Where(x => ids.Contains(x.OriginalFileId))
            .ToListAsync(cancellationToken);

        return previews
            .GroupBy(x => x.OriginalFileId)
            .ToDictionary(
                g => g.Key,
                g => g.OrderBy(p => p.TargetWidth).ToList());
    }

    public async Task<Dictionary<Guid, List<VideoVariantDownloadInfo>>> GetVideoVariantsForFiles(
        IEnumerable<Guid> originalFileIds,
        CancellationToken cancellationToken = default)
    {
        var ids = originalFileIds.Distinct().ToArray();
        if (ids.Length == 0)
            return [];

        var variants = await (
            from variant in _context.VideoVariants.AsNoTracking()
            join file in _context.UploadedFiles.AsNoTracking().WhereReady()
                on variant.VariantFileId equals file.Id
            where ids.Contains(variant.OriginalFileId) && file.Type == UploadFileType.VideoVariant
            select new
            {
                variant.OriginalFileId,
                FileId = variant.VariantFileId,
                variant.Height,
                variant.Width,
                variant.ActualHeight,
                file.Size
            }).ToListAsync(cancellationToken);

        return variants
            .GroupBy(variant => variant.OriginalFileId)
            .ToDictionary(
                group => group.Key,
                group => group
                    .OrderBy(variant => variant.Height)
                    .Select(variant => new VideoVariantDownloadInfo(
                        variant.FileId,
                        variant.Height,
                        variant.Width,
                        variant.ActualHeight,
                        variant.Size))
                    .ToList());
    }

    /// <summary>
    /// Снимает <paramref name="userId"/> из Uploaders файла (для декремента квоты).
    /// </summary>
    public Task RemoveUploaderFromFile(Guid fileId, long userId, CancellationToken cancellationToken = default) =>
        _context.RemoveUploaderAsync(fileId, userId, cancellationToken);

    /// <summary>
    /// Gets the total storage used by a specific user in bytes.
    /// </summary>
    public async Task<long> GetUserStorageUsed(long userId)
    {
        return await _context.UploadedFiles
            .AsNoTracking()
            .WhereReady()
            .Where(x => x.Uploaders.Contains(userId))
            .SumAsync(x => x.Size);
    }

    /// <summary>
    /// Gets storage usage by file type for a specific user.
    /// </summary>
    public async Task<Dictionary<UploadFileType, long>> GetUserStorageByType(long userId)
    {
        return await _context.UploadedFiles
            .AsNoTracking()
            .WhereReady()
            .Where(x => x.Uploaders.Contains(userId))
            .Where(x => x.Type != UploadFileType.VideoVariant)
            .GroupBy(x => x.Type)
            .Select(g => new { Type = g.Key, Size = g.Sum(x => x.Size) })
            .ToDictionaryAsync(x => x.Type, x => x.Size);
    }

    public async Task<bool> IsPreviewFile(Guid fileId, CancellationToken cancellationToken = default)
    {
        return await _context.FilePreviews
            .AsNoTracking()
            .AnyAsync(p => p.PreviewFileId == fileId, cancellationToken);
    }

    /// <summary>
    /// Страница медиа владельца указанного <paramref name="kind"/> с cursor-пагинацией.
    /// Исключает превью-блобы и «эффективно удалённые» файлы (все записи владельца — в корзине).
    /// Возвращает limit+1 элемент для определения наличия следующей страницы.
    /// </summary>
    public async Task<List<UploadFile>> ListUserMediaPage(long ownerId, MediaKind kind, DateTime? cursorCreatedAt, Guid? cursorFileId, int limit, CancellationToken cancellationToken = default)
    {
        var query = UserMediaQuery(ownerId, kind);

        if (cursorCreatedAt.HasValue && cursorFileId.HasValue)
        {
            var cursorAt = DateTime.SpecifyKind(cursorCreatedAt.Value, DateTimeKind.Utc);
            var cursorId = cursorFileId.Value;
            query = query.Where(f =>
                f.CreatedAt < cursorAt
                || (f.CreatedAt == cursorAt && f.Id.ToString().CompareTo(cursorId.ToString()) < 0));
        }

        return await query
            .OrderByDescending(f => f.CreatedAt)
            .ThenByDescending(f => f.Id)
            .Take(limit + 1)
            .ToListAsync(cancellationToken);
    }

    public async Task<SortedPage<SortedMediaItem>> ListUserMediaSorted(long ownerId, MediaKind kind, FileSort sort, bool descending, FileSortCursor? cursor, int limit, CancellationToken cancellationToken = default)
    {
        var files = UserMediaQuery(ownerId, kind);
        var rows = sort switch
        {
            FileSort.UploadedAt => files.Select(file => new MediaRow { File = file, SortAt = file.CreatedAt }),
            FileSort.TakenAt =>
                from file in files
                join metadata in _context.FileMetadata on file.Id equals metadata.FileId into found
                from metadata in found.DefaultIfEmpty()
                select new MediaRow
                {
                    File = file,
                    TakenAt = metadata!.TakenAt,
                    SortAt = metadata!.TakenAt ?? file.CreatedAt
                },
            _ => throw new FileSortInvalidException()
        };

        if (cursor is not null)
        {
            var at = cursor.DateKey();
            var id = cursor.Id.ToString();
            rows = descending
                ? rows.Where(x => x.SortAt < at || (x.SortAt == at && x.File.Id.ToString().CompareTo(id) < 0))
                : rows.Where(x => x.SortAt > at || (x.SortAt == at && x.File.Id.ToString().CompareTo(id) > 0));
        }

        rows = descending
            ? rows.OrderByDescending(x => x.SortAt).ThenByDescending(x => x.File.Id)
            : rows.OrderBy(x => x.SortAt).ThenBy(x => x.File.Id);

        var page = await rows.Take(limit + 1).ToListAsync(cancellationToken);
        FileSortCursor? next = null;
        if (page.Count > limit)
        {
            page.RemoveAt(page.Count - 1);
            next = FileSortCursor.ForDate(sort, descending, page[^1].SortAt, page[^1].File.Id);
        }

        return new SortedPage<SortedMediaItem>(page.Select(x => new SortedMediaItem(x.File, x.TakenAt)).ToList(), next);
    }

    private sealed class MediaRow
    {
        public required UploadFile File { get; init; }
        public DateTime? TakenAt { get; init; }
        public DateTime SortAt { get; init; }
    }

    /// <summary>
    /// Считает все готовые оригиналы медиа, которые доступны владельцу в галерее.
    /// Использует те же фильтры, что и страница <see cref="ListUserMediaPage"/>.
    /// </summary>
    public async Task<UserMediaStats> GetUserMediaStats(long ownerId, MediaKind kind, CancellationToken cancellationToken = default)
    {
        var aggregate = await UserMediaQuery(ownerId, kind)
            .GroupBy(_ => 1)
            .Select(group => new
            {
                TotalCount = group.LongCount(),
                TotalSizeBytes = group.Sum(file => file.Size)
            })
            .SingleOrDefaultAsync(cancellationToken);

        return new UserMediaStats(aggregate?.TotalCount ?? 0, aggregate?.TotalSizeBytes ?? 0);
    }

    private IQueryable<UploadFile> UserMediaQuery(long ownerId, MediaKind kind) => _context.UploadedFiles
        .AsNoTracking()
        .WhereReady()
        .WhereNotHiddenFromGallery(_context, ownerId)
        .Where(f => f.Uploaders.Contains(ownerId)
                    && f.Type == UploadFileType.CloudFile
                    && f.MediaKind == kind
                    && !_context.FilePreviews.Any(p => p.PreviewFileId == f.Id)
                    && !(_context.CloudFileEntries.Any(e => e.OwnerId == ownerId && e.FileId == f.Id && e.IsDeleted)
                         && !_context.CloudFileEntries.Any(e => e.OwnerId == ownerId && e.FileId == f.Id && !e.IsDeleted)));

    /// <summary>
    /// Страница «изображений» владельца с cursor-пагинацией (устаревший фильтр по расширению/ImageWidth,
    /// без явного MediaKind). Исключает превью-блобы и «эффективно удалённые» файлы.
    /// Возвращает limit+1 элемент для определения наличия следующей страницы.
    /// </summary>
    public async Task<List<UploadFile>> ListUserImagesPage(long ownerId, DateTime? cursorCreatedAt, Guid? cursorFileId, int limit, CancellationToken cancellationToken = default)
    {
        var query = _context.UploadedFiles
            .AsNoTracking()
            .WhereReady()
            .Where(f => f.Uploaders.Contains(ownerId)
                        && f.Type == UploadFileType.CloudFile
                        && !_context.FilePreviews.Any(p => p.PreviewFileId == f.Id)
                        && !(_context.CloudFileEntries.Any(e => e.OwnerId == ownerId && e.FileId == f.Id && e.IsDeleted)
                             && !_context.CloudFileEntries.Any(e => e.OwnerId == ownerId && e.FileId == f.Id && !e.IsDeleted))
                        && (
                            (f.ImageWidth != null && f.ImageWidth > 0)
                            || (f.Filename != null && (
                                    f.Filename.ToLower().EndsWith(".jpg")
                                 || f.Filename.ToLower().EndsWith(".jpeg")
                                 || f.Filename.ToLower().EndsWith(".png")
                                 || f.Filename.ToLower().EndsWith(".gif")
                                 || f.Filename.ToLower().EndsWith(".webp")
                                 || f.Filename.ToLower().EndsWith(".heic")
                                 || f.Filename.ToLower().EndsWith(".heif")
                                 || f.Filename.ToLower().EndsWith(".bmp")
                                 || f.Filename.ToLower().EndsWith(".tiff")
                                 || f.Filename.ToLower().EndsWith(".tif")))
                        ));
        query = query.WhereNotHiddenFromGallery(_context, ownerId);

        if (cursorCreatedAt.HasValue && cursorFileId.HasValue)
        {
            var cursorAt = DateTime.SpecifyKind(cursorCreatedAt.Value, DateTimeKind.Utc);
            var cursorId = cursorFileId.Value;
            query = query.Where(f =>
                f.CreatedAt < cursorAt
                || (f.CreatedAt == cursorAt && f.Id.ToString().CompareTo(cursorId.ToString()) < 0));
        }

        return await query
            .OrderByDescending(f => f.CreatedAt)
            .ThenByDescending(f => f.Id)
            .Take(limit + 1)
            .ToListAsync(cancellationToken);
    }

    public async Task<List<MemoryMediaItem>> ListMemoriesForDay(long ownerId, int month, int day, int maxTotal, CancellationToken cancellationToken = default)
    {
        // Базовый фильтр «живых» медиа владельца (как ListUserMediaPage), плюс join к метаданным
        // по дате съёмки. Сравнение по месяцу/дню Npgsql транслирует в date_part('month'/'day').
        var query =
            from f in _context.UploadedFiles.AsNoTracking().WhereReady().WhereNotHiddenFromGallery(_context, ownerId)
            join m in _context.FileMetadata on f.Id equals m.FileId
            where f.Uploaders.Contains(ownerId)
                  && f.Type == UploadFileType.CloudFile
                  && (f.MediaKind == MediaKind.Photo || f.MediaKind == MediaKind.Video)
                  && m.TakenAt != null
                  && m.TakenAt.Value.Month == month
                  && m.TakenAt.Value.Day == day
                  && !_context.FilePreviews.Any(p => p.PreviewFileId == f.Id)
                  && !(_context.CloudFileEntries.Any(e => e.OwnerId == ownerId && e.FileId == f.Id && e.IsDeleted)
                       && !_context.CloudFileEntries.Any(e => e.OwnerId == ownerId && e.FileId == f.Id && !e.IsDeleted))
            orderby m.TakenAt descending
            select new { File = f, m.TakenAt };

        var rows = await query.Take(maxTotal).ToListAsync(cancellationToken);

        return rows
            .Select(x => new MemoryMediaItem(x.File, x.TakenAt!.Value))
            .ToList();
    }

    public async Task<List<LocatedMediaItem>> ListMediaWithLocationPage(long ownerId, DateTime? cursorCreatedAt, Guid? cursorFileId, int limit, CancellationToken cancellationToken = default)
    {
        var query =
            from f in _context.UploadedFiles.AsNoTracking().WhereReady().WhereNotHiddenFromGallery(_context, ownerId)
            join m in _context.FileMetadata on f.Id equals m.FileId
            where f.Uploaders.Contains(ownerId)
                  && f.Type == UploadFileType.CloudFile
                  && (f.MediaKind == MediaKind.Photo || f.MediaKind == MediaKind.Video)
                  && m.Latitude != null
                  && m.Longitude != null
                  && !_context.FilePreviews.Any(p => p.PreviewFileId == f.Id)
                  && !(_context.CloudFileEntries.Any(e => e.OwnerId == ownerId && e.FileId == f.Id && e.IsDeleted)
                       && !_context.CloudFileEntries.Any(e => e.OwnerId == ownerId && e.FileId == f.Id && !e.IsDeleted))
            select new { File = f, m.Latitude, m.Longitude, m.TakenAt };

        if (cursorCreatedAt.HasValue && cursorFileId.HasValue)
        {
            var cursorAt = DateTime.SpecifyKind(cursorCreatedAt.Value, DateTimeKind.Utc);
            var cursorId = cursorFileId.Value;
            query = query.Where(x =>
                x.File.CreatedAt < cursorAt
                || (x.File.CreatedAt == cursorAt && x.File.Id.ToString().CompareTo(cursorId.ToString()) < 0));
        }

        var rows = await query
            .OrderByDescending(x => x.File.CreatedAt)
            .ThenByDescending(x => x.File.Id)
            .Take(limit + 1)
            .ToListAsync(cancellationToken);

        return rows
            .Select(x => new LocatedMediaItem(x.File, x.Latitude!.Value, x.Longitude!.Value, x.TakenAt))
            .ToList();
    }

    /// <summary>
    /// Снимает все превью оригинала: убирает владельца из Uploaders превью-блобов и удаляет
    /// записи FilePreview. Используется при ручной смене превью видео.
    /// </summary>
    public async Task RemovePreviewsForOriginal(Guid originalFileId, long ownerId, CancellationToken cancellationToken = default)
    {
        await using var transaction = await _context.Database.BeginTransactionAsync(cancellationToken);

        var oldPreviews = await _context.FilePreviews
            .Where(p => p.OriginalFileId == originalFileId)
            .ToListAsync(cancellationToken);

        if (oldPreviews.Count == 0)
            return;

        // Превью дедуплицируются по SHA256 — один блоб может быть привязан к нескольким оригиналам.
        // Снимаем владельца только если у него не осталось другого оригинала на этот же превью-блоб,
        // иначе тот файл лишился бы превью (пустой Uploaders → блоб добьёт OrphanBlobCleanupService).
        await _context.ReleasePreviewOwnerAsync(
            oldPreviews.Select(p => p.PreviewFileId).ToList(), ownerId, [originalFileId], cancellationToken);

        _context.FilePreviews.RemoveRange(oldPreviews);
        await _context.SaveChangesAsync(cancellationToken);
        await transaction.CommitAsync(cancellationToken);
    }
}
