using BarkCloud.Files.Helpers;
using BarkCloud.Files.Mapping;
using BarkCloud.Files.Persistence;
using BarkCloud.GrpcServer.Settings;
using BarkCloud.GrpcServer.XAuth;
using BarkCloud.Proto.Files;
using BarkCloud.Shared.Exceptions.Files;

using Google.Protobuf.WellKnownTypes;

using MediatR;

using FileSort = BarkCloud.Files.Domain.FileSort;
using DirectoryInfo = BarkCloud.Proto.Files.DirectoryInfo;
using DirectoryNotFoundException = BarkCloud.Shared.Exceptions.Files.DirectoryNotFoundException;

namespace BarkCloud.Files.Features.Cloud.ListDirectoryDetailed;

public class ListDirectoryDetailedCommandHandler : IRequestHandler<ListDirectoryDetailedCommand, DirectoryListingDetailed>
{
    private const int DefaultLimit = 50;
    private const int MaxLimit = 200;
    private const int CompactMaxLimit = 1000;

    private readonly ICloudHierarchyStorage _storage;
    private readonly IUploadedFilesStorage _uploadedFiles;
    private readonly IFileMetadataStorage _metadataStorage;
    private readonly UserContext _userContext;
    private readonly RunSettings _runSettings;
    private readonly IConfiguration _configuration;
    private readonly ILogger<ListDirectoryDetailedCommandHandler> _logger;

    public ListDirectoryDetailedCommandHandler(
        ICloudHierarchyStorage storage,
        IUploadedFilesStorage uploadedFiles,
        IFileMetadataStorage metadataStorage,
        UserContext userContext,
        RunSettings runSettings,
        IConfiguration configuration,
        ILogger<ListDirectoryDetailedCommandHandler> logger)
    {
        _storage = storage;
        _uploadedFiles = uploadedFiles;
        _metadataStorage = metadataStorage;
        _userContext = userContext;
        _runSettings = runSettings;
        _configuration = configuration;
        _logger = logger;
    }

    public async Task<DirectoryListingDetailed> Handle(ListDirectoryDetailedCommand request, CancellationToken cancellationToken)
    {
        var ownerId = _userContext.UserId;

        Guid fileDirectoryId;
        if (request.DirectoryId.HasValue)
        {
            var dir = await _storage.GetDirectoryAsNoTracking(request.DirectoryId.Value, cancellationToken);
            if (dir is null)
                throw new DirectoryNotFoundException();
            if (dir.OwnerId != ownerId)
                throw new CloudAccessDeniedException();

            fileDirectoryId = dir.Id;
        }
        else
        {
            fileDirectoryId = CloudHierarchyStorage.RootDirectoryId;
        }

        var limit = request.Limit <= 0
            ? DefaultLimit
            : Math.Min(request.Limit, request.Compact ? CompactMaxLimit : MaxLimit);
        var savedView = request is { UseSavedView: true, Compact: false }
            ? await _storage.GetDirectoryView(ownerId, fileDirectoryId, cancellationToken)
                ?? new Domain.DirectoryViewSettings()
            : null;
        var cursor = !request.Compact && !string.IsNullOrEmpty(request.Cursor)
            ? FileSortCursor.Decode(request.Cursor, FileSort.Name, FileSort.UploadedAt, FileSort.TakenAt, FileSort.Type)
            : null;
        var (sort, descending) = request.Compact ? (FileSort.Default, false)
            : cursor is not null ? (cursor.Sort, cursor.Descending)
            : savedView is not null ? (savedView.Sort, savedView.SortDescending)
            : (request.Sort, request.SortDescending);

        // Порядок по имени от А до Я — прежний контракт с курсором (имя, id); остальные — с непрозрачным курсором.
        var isNameAscending = cursor is null && (sort == FileSort.Default || (sort == FileSort.Name && !descending));
        List<Domain.CloudFileEntry> page;
        var hasMore = false;
        string? nextCursor = null;
        Dictionary<Guid, DateTime?>? takenAtByEntry = null;
        if (isNameAscending)
        {
            var entries = await _storage.ListFilesInDirectoryPage(
                ownerId, fileDirectoryId, request.CursorName, request.CursorEntryId, limit, cancellationToken);
            hasMore = entries.Count > limit;
            page = hasMore ? entries.Take(limit).ToList() : entries;
        }
        else
        {
            var sorted = await _storage.ListFilesInDirectorySorted(
                ownerId, fileDirectoryId, sort, descending, cursor, limit, cancellationToken);
            page = sorted.Items.Select(x => x.Entry).ToList();
            nextCursor = sorted.Next?.Encode();
            takenAtByEntry = sorted.Items.ToDictionary(x => x.Entry.Id, x => x.TakenAt);
        }

        // Компактный обход берёт подпапки с первой страницы, поэтому на страницах с курсором их не читаем.
        var isContinuation = !string.IsNullOrEmpty(request.CursorName) && request.CursorEntryId.HasValue;
        var subdirs = request.Compact && isContinuation
            ? []
            : OrderSubdirectories(
                await _storage.ListSubdirectories(ownerId, request.DirectoryId, cancellationToken), sort, descending);

        var fileIds = page.Select(e => e.FileId).Distinct().ToList();
        var files = fileIds.Count == 0
            ? new List<Domain.UploadFile>()
            : await _uploadedFiles.GetFiles(fileIds);
        var filesById = files.ToDictionary(f => f.Id);

        var previewsByOriginal = request.Compact
            ? new Dictionary<Guid, List<Domain.FilePreview>>()
            : await _uploadedFiles.GetPreviewsForFiles(filesById.Keys, cancellationToken);
        var baseUrl = request.Compact ? null : FileUrlHelper.GetPublicBaseUrl(_configuration, _runSettings);
        // Длительность и кодеки видео — для плашек сетки файлов; компактному обходу дисковых клиентов не нужны.
        var videoIds = request.Compact
            ? []
            : files.Where(f => f.MediaKind == Domain.MediaKind.Video).Select(f => f.Id).ToList();
        var videoMetaByFileId = videoIds.Count > 0
            ? await _metadataStorage.GetForFiles(videoIds, cancellationToken)
            : null;

        var response = new DirectoryListingDetailed { NextCursor = nextCursor ?? string.Empty };
        if (savedView is not null)
            response.View = savedView.ToGrpc();
        foreach (var d in subdirs)
        {
            response.Subdirs.Add(new DirectoryInfo
            {
                Id = d.Id.ToString(),
                ParentId = d.ParentId?.ToString() ?? string.Empty,
                Name = d.Name,
                CreatedAt = Timestamp.FromDateTime(DateTime.SpecifyKind(d.CreatedAt, DateTimeKind.Utc)),
                UpdatedAt = Timestamp.FromDateTime(DateTime.SpecifyKind(d.UpdatedAt, DateTimeKind.Utc)),
                IconKey = d.IconKey ?? string.Empty,
                IconColor = d.IconColor ?? string.Empty
            });
        }

        foreach (var e in page)
        {
            if (!filesById.TryGetValue(e.FileId, out var file))
                continue;

            var entryInfo = new FileEntryInfo
            {
                Id = e.Id.ToString(),
                DirectoryId = e.DirectoryId == CloudHierarchyStorage.RootDirectoryId ? string.Empty : e.DirectoryId.ToString(),
                FileId = e.FileId.ToString(),
                Name = e.Name,
                CreatedAt = Timestamp.FromDateTime(DateTime.SpecifyKind(e.CreatedAt, DateTimeKind.Utc))
            };

            previewsByOriginal.TryGetValue(file.Id, out var previews);
            Domain.FileMetadata? videoMeta = null;
            videoMetaByFileId?.TryGetValue(file.Id, out videoMeta);

            var detailed = new FileEntryDetailed
            {
                Entry = entryInfo,
                File = file.ToGrpc(baseUrl, previews, videoMeta)
            };
            if (takenAtByEntry?.GetValueOrDefault(e.Id) is { } takenAt)
                detailed.TakenAt = Timestamp.FromDateTime(DateTime.SpecifyKind(takenAt, DateTimeKind.Utc));
            response.Files.Add(detailed);
        }

        if (hasMore && page.Count > 0)
        {
            var last = page[^1];
            response.NextCursorName = last.Name;
            response.NextCursorEntryId = last.Id.ToString();
        }

        _logger.LogDebug(
            "ListDirectoryDetailed: owner={Owner} dir={Dir} subdirs={Subdirs} files={Files}",
            ownerId, fileDirectoryId, subdirs.Count, response.Files.Count);

        return response;
    }

    /// <summary>
    /// Папки идут перед файлами в том же порядке; даты содержимого и типа у папок нет, поэтому
    /// для обеих дат берётся дата создания папки, а для типа — имя от А до Я. На входе — по имени.
    /// </summary>
    private static List<Domain.CloudDirectory> OrderSubdirectories(
        List<Domain.CloudDirectory> subdirs, FileSort sort, bool descending) => (sort, descending) switch
        {
            (FileSort.Name, true) => subdirs.AsEnumerable().Reverse().ToList(),
            (FileSort.UploadedAt or FileSort.TakenAt, true) => subdirs.OrderByDescending(x => x.CreatedAt).ToList(),
            (FileSort.UploadedAt or FileSort.TakenAt, false) => subdirs.OrderBy(x => x.CreatedAt).ToList(),
            _ => subdirs
        };
}
