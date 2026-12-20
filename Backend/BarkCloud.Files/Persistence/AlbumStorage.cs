using BarkCloud.Files.Domain;

using Microsoft.EntityFrameworkCore;

namespace BarkCloud.Files.Persistence;

/// <summary>
/// Хранилище альбомов пользователя и их элементов.
/// </summary>
public class AlbumStorage : IAlbumStorage
{
    private readonly FilesContext _context;

    public AlbumStorage(FilesContext context)
    {
        _context = context;
    }

    public async Task<List<AlbumMembershipKey>> ListMemberships(long owner, Guid[] ids, AlbumMembershipKey? after, int limit, CancellationToken ct)
    {
        var q = from item in _context.AlbumItems.AsNoTracking()
                join album in _context.Albums on item.AlbumId equals album.Id
                join blob in _context.UploadedFiles.WhereReady() on item.FileId equals blob.Id
                where item.OwnerId == owner && album.OwnerId == owner && ids.Contains(item.FileId)
                   && blob.Uploaders.Contains(owner) && blob.Type == UploadFileType.CloudFile
                   && (blob.MediaKind == MediaKind.Photo || blob.MediaKind == MediaKind.Video)
                   && (!_context.CloudFileEntries.Any(e => e.OwnerId == owner && e.FileId == item.FileId && e.IsDeleted)
                    || _context.CloudFileEntries.Any(e => e.OwnerId == owner && e.FileId == item.FileId && !e.IsDeleted))
                select new { item.FileId, item.AlbumId };
        if (after != null)
        {
            var file = after.FileId; var album = after.AlbumId;
            q = q.Where(x => x.FileId.CompareTo(file) > 0 || (x.FileId == file && x.AlbumId.CompareTo(album) > 0));
        }
        return await q.OrderBy(x => x.FileId).ThenBy(x => x.AlbumId).Take(limit + 1)
            .Select(x => new AlbumMembershipKey(x.FileId, x.AlbumId)).ToListAsync(ct);
    }

    // ===== Albums =====

    public async Task<Album?> GetAlbum(Guid id, CancellationToken cancellationToken = default)
    {
        return await _context.Albums
            .FirstOrDefaultAsync(x => x.Id == id, cancellationToken);
    }

    public async Task<bool> AlbumNameExists(long ownerId, string name, CancellationToken cancellationToken = default)
    {
        return await _context.Albums
            .AsNoTracking()
            .AnyAsync(x => x.OwnerId == ownerId && x.Name == name, cancellationToken);
    }

    public async Task<Album> AddAlbum(Album album, CancellationToken cancellationToken = default)
    {
        _context.Albums.Add(album);
        await _context.SaveChangesAsync(cancellationToken);
        return album;
    }

    public async Task UpdateAlbum(Album album, CancellationToken cancellationToken = default)
    {
        _context.Albums.Update(album);
        await _context.SaveChangesAsync(cancellationToken);
    }

    public async Task RemoveAlbum(Album album, CancellationToken cancellationToken = default)
    {
        var items = await _context.AlbumItems
            .Where(x => x.AlbumId == album.Id)
            .ToListAsync(cancellationToken);

        _context.AlbumItems.RemoveRange(items);
        _context.Albums.Remove(album);
        await _context.SaveChangesAsync(cancellationToken);
    }

    /// <summary>
    /// Страница альбомов владельца, отсортированных по (UpdatedAt desc, Id desc), с cursor-пагинацией.
    /// Возвращает limit+1 элемент для определения наличия следующей страницы.
    /// </summary>
    public async Task<List<Album>> ListAlbumsPage(
        long ownerId, DateTime? cursorUpdatedAt, Guid? cursorAlbumId, int limit, CancellationToken cancellationToken = default)
    {
        var query = _context.Albums
            .AsNoTracking()
            .Where(x => x.OwnerId == ownerId);

        if (cursorUpdatedAt.HasValue && cursorAlbumId.HasValue)
        {
            var cursorAt = DateTime.SpecifyKind(cursorUpdatedAt.Value, DateTimeKind.Utc);
            var cursorId = cursorAlbumId.Value;
            query = query.Where(x =>
                x.UpdatedAt < cursorAt
                || (x.UpdatedAt == cursorAt && x.Id.ToString().CompareTo(cursorId.ToString()) < 0));
        }

        return await query
            .OrderByDescending(x => x.UpdatedAt)
            .ThenByDescending(x => x.Id)
            .Take(limit + 1)
            .ToListAsync(cancellationToken);
    }

    // ===== Album items =====

    /// <summary>
    /// Количество элементов в каждом из указанных альбомов.
    /// </summary>
    public async Task<Dictionary<Guid, int>> GetItemCounts(IEnumerable<Guid> albumIds, CancellationToken cancellationToken = default)
    {
        var ids = albumIds as IReadOnlyCollection<Guid> ?? albumIds.ToList();
        if (ids.Count == 0)
            return new Dictionary<Guid, int>();

        var counts = await _context.AlbumItems
            .AsNoTracking()
            .Where(x => ids.Contains(x.AlbumId))
            .GroupBy(x => x.AlbumId)
            .Select(g => new { AlbumId = g.Key, Count = g.Count() })
            .ToListAsync(cancellationToken);

        return counts.ToDictionary(x => x.AlbumId, x => x.Count);
    }

    /// <summary>
    /// Существующие FileId в альбоме из заданного набора (для пропуска дублей при добавлении).
    /// </summary>
    public async Task<HashSet<Guid>> GetExistingItemFileIds(Guid albumId, IReadOnlyCollection<Guid> fileIds, CancellationToken cancellationToken = default)
    {
        if (fileIds.Count == 0)
            return new HashSet<Guid>();

        var existing = await _context.AlbumItems
            .AsNoTracking()
            .Where(x => x.AlbumId == albumId && fileIds.Contains(x.FileId))
            .Select(x => x.FileId)
            .ToListAsync(cancellationToken);

        return existing.ToHashSet();
    }

    public async Task AddItems(IEnumerable<AlbumItem> items, CancellationToken cancellationToken = default)
    {
        _context.AlbumItems.AddRange(items);
        await _context.SaveChangesAsync(cancellationToken);
    }

    public async Task<int> RemoveItems(Guid albumId, IReadOnlyCollection<Guid> fileIds, CancellationToken cancellationToken = default)
    {
        if (fileIds.Count == 0)
            return 0;

        var items = await _context.AlbumItems
            .Where(x => x.AlbumId == albumId && fileIds.Contains(x.FileId))
            .ToListAsync(cancellationToken);

        if (items.Count == 0)
            return 0;

        _context.AlbumItems.RemoveRange(items);
        await _context.SaveChangesAsync(cancellationToken);
        return items.Count;
    }

    /// <summary>
    /// Убирает файл из ВСЕХ альбомов владельца и переустанавливает обложки тех альбомов,
    /// где он был обложкой (на первый оставшийся элемент или null). Вызывается при
    /// безвозвратном удалении файла, чтобы не осталось осиротевших записей альбома.
    /// </summary>
    public async Task<int> RemoveFileFromAllAlbums(long ownerId, Guid fileId, CancellationToken cancellationToken = default)
    {
        var albumsWithCover = await _context.Albums
            .Where(a => a.OwnerId == ownerId && a.CoverFileId == fileId)
            .ToListAsync(cancellationToken);

        var removed = await _context.AlbumItems
            .Where(x => x.OwnerId == ownerId && x.FileId == fileId)
            .ExecuteDeleteAsync(cancellationToken);

        if (albumsWithCover.Count > 0)
        {
            var now = DateTime.UtcNow;
            foreach (var album in albumsWithCover)
            {
                var first = await _context.AlbumItems
                    .AsNoTracking()
                    .Where(x => x.AlbumId == album.Id)
                    .OrderBy(x => x.AddedAt)
                    .ThenBy(x => x.FileId)
                    .FirstOrDefaultAsync(cancellationToken);
                album.CoverFileId = first?.FileId;
                album.UpdatedAt = now;
            }
            await _context.SaveChangesAsync(cancellationToken);
        }

        return removed;
    }

    /// <summary>
    /// Страница элементов альбома, отсортированных по (AddedAt desc, FileId desc), с cursor-пагинацией.
    /// Возвращает limit+1 элемент для определения наличия следующей страницы.
    /// </summary>
    public async Task<List<AlbumItem>> ListItemsPage(
        Guid albumId, DateTime? cursorAddedAt, Guid? cursorFileId, int limit, CancellationToken cancellationToken = default)
    {
        var query = _context.AlbumItems
            .AsNoTracking()
            .Where(x => x.AlbumId == albumId);

        if (cursorAddedAt.HasValue && cursorFileId.HasValue)
        {
            var cursorAt = DateTime.SpecifyKind(cursorAddedAt.Value, DateTimeKind.Utc);
            var cursorId = cursorFileId.Value;
            query = query.Where(x =>
                x.AddedAt < cursorAt
                || (x.AddedAt == cursorAt && x.FileId.ToString().CompareTo(cursorId.ToString()) < 0));
        }

        return await query
            .OrderByDescending(x => x.AddedAt)
            .ThenByDescending(x => x.FileId)
            .Take(limit + 1)
            .ToListAsync(cancellationToken);
    }

    /// <summary>
    /// Первый (самый ранний) элемент альбома — кандидат на авто-обложку.
    /// </summary>
    public async Task<AlbumItem?> GetFirstItem(Guid albumId, CancellationToken cancellationToken = default)
    {
        return await _context.AlbumItems
            .AsNoTracking()
            .Where(x => x.AlbumId == albumId)
            .OrderBy(x => x.AddedAt)
            .ThenBy(x => x.FileId)
            .FirstOrDefaultAsync(cancellationToken);
    }
}
