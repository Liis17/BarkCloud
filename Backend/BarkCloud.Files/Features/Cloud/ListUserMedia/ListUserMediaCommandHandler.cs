using BarkCloud.Files.Helpers;
using BarkCloud.Files.Mapping;
using BarkCloud.Files.Persistence;
using BarkCloud.GrpcServer.Settings;
using BarkCloud.GrpcServer.XAuth;
using BarkCloud.Proto.Files;

using Google.Protobuf.WellKnownTypes;

using MediatR;

using FileSort = BarkCloud.Files.Domain.FileSort;
using DomainMediaKind = BarkCloud.Files.Domain.MediaKind;

namespace BarkCloud.Files.Features.Cloud.ListUserMedia;

/// <summary>
/// Листинг медиа пользователя (фото / видео) с cursor-пагинацией и превью.
/// В отличие от устаревшего ListUserImages фильтрует по явному <see cref="DomainMediaKind"/>
/// и исключает превью-блобы (PreviewFileId из FilePreviews), чтобы они не протекали в галерею.
/// </summary>
public class ListUserMediaCommandHandler : IRequestHandler<ListUserMediaCommand, ListUserMediaResponse>
{
    private const int DefaultLimit = 50;
    private const int MaxLimit = 200;
    private const int MaxEntryNames = 5;

    private readonly IUploadedFilesStorage _uploadedFiles;
    private readonly ICloudHierarchyStorage _cloudHierarchy;
    private readonly IFileMetadataStorage _metadataStorage;
    private readonly UserContext _userContext;
    private readonly RunSettings _runSettings;
    private readonly IConfiguration _configuration;
    private readonly ILogger<ListUserMediaCommandHandler> _logger;

    public ListUserMediaCommandHandler(
        IUploadedFilesStorage uploadedFiles,
        ICloudHierarchyStorage cloudHierarchy,
        IFileMetadataStorage metadataStorage,
        UserContext userContext,
        RunSettings runSettings,
        IConfiguration configuration,
        ILogger<ListUserMediaCommandHandler> logger)
    {
        _uploadedFiles = uploadedFiles;
        _cloudHierarchy = cloudHierarchy;
        _metadataStorage = metadataStorage;
        _userContext = userContext;
        _runSettings = runSettings;
        _configuration = configuration;
        _logger = logger;
    }

    public async Task<ListUserMediaResponse> Handle(ListUserMediaCommand request, CancellationToken cancellationToken)
    {
        var ownerId = _userContext.UserId;
        var limit = request.Limit <= 0 ? DefaultLimit : Math.Min(request.Limit, MaxLimit);
        var kind = request.Kind;

        List<BarkCloud.Files.Domain.UploadFile> page;
        var hasMore = false;
        string? nextCursor = null;
        Dictionary<Guid, DateTime?>? takenAtByFile = null;
        if (request.Sort == FileSort.Default && string.IsNullOrEmpty(request.Cursor))
        {
            page = await _uploadedFiles.ListUserMediaPage(
                ownerId, kind, request.CursorCreatedAt, request.CursorFileId, limit, cancellationToken);
            hasMore = page.Count > limit;
            if (hasMore)
                page.RemoveAt(page.Count - 1);
        }
        else
        {
            var cursor = string.IsNullOrEmpty(request.Cursor)
                ? null
                : FileSortCursor.Decode(request.Cursor, FileSort.UploadedAt, FileSort.TakenAt);
            var sorted = await _uploadedFiles.ListUserMediaSorted(
                ownerId, kind, cursor?.Sort ?? request.Sort, cursor?.Descending ?? request.SortDescending,
                cursor, limit, cancellationToken);
            page = sorted.Items.Select(x => x.File).ToList();
            nextCursor = sorted.Next?.Encode();
            takenAtByFile = sorted.Items.ToDictionary(x => x.File.Id, x => x.TakenAt);
        }

        var response = new ListUserMediaResponse { NextCursor = nextCursor ?? string.Empty };
        if (page.Count == 0)
            return response;

        var pageFileIds = page.Select(f => f.Id).ToList();

        var previewsByOriginal = await _uploadedFiles.GetPreviewsForFiles(pageFileIds, cancellationToken);
        var placeholders = await _uploadedFiles.GetPlaceholdersForFiles(pageFileIds, cancellationToken);
        var baseUrl = FileUrlHelper.GetPublicBaseUrl(_configuration, _runSettings);

        // Тех-метаданные видео (длительность/кодеки/битрейт/HDR) — для тайлов галереи видео.
        var metaByFileId = kind == DomainMediaKind.Video
            ? await _metadataStorage.GetForFiles(pageFileIds, cancellationToken)
            : null;

        var entries = await _cloudHierarchy.GetLiveEntriesForFiles(ownerId, pageFileIds, cancellationToken);

        var entriesByFileId = entries
            .GroupBy(e => e.FileId)
            .ToDictionary(
                g => g.Key,
                g => new
                {
                    Count = g.Count(),
                    Names = g.OrderByDescending(x => x.CreatedAt)
                            .Take(MaxEntryNames)
                            .Select(x => x.Name)
                            .ToList(),
                    Ids = g.OrderByDescending(x => x.CreatedAt)
                            .Select(x => x.Id.ToString())
                            .ToList()
                });

        foreach (var file in page)
        {
            previewsByOriginal.TryGetValue(file.Id, out var previews);
            BarkCloud.Files.Domain.FileMetadata? videoMeta = null;
            metaByFileId?.TryGetValue(file.Id, out videoMeta);
            var item = new UserImageItem
            {
                File = file.ToGrpc(baseUrl, previews, videoMeta, placeholders.GetValueOrDefault(file.Id))
            };

            if (takenAtByFile?.GetValueOrDefault(file.Id) is { } takenAt)
                item.TakenAt = Timestamp.FromDateTime(DateTime.SpecifyKind(takenAt, DateTimeKind.Utc));

            if (entriesByFileId.TryGetValue(file.Id, out var meta))
            {
                item.EntriesCount = meta.Count;
                item.EntryNames.AddRange(meta.Names);
                item.EntryIds.AddRange(meta.Ids);
            }

            response.Items.Add(item);
        }

        if (hasMore)
        {
            var last = page[^1];
            response.NextCursorCreatedAt = Timestamp.FromDateTime(DateTime.SpecifyKind(last.CreatedAt, DateTimeKind.Utc));
            response.NextCursorFileId = last.Id.ToString();
        }

        _logger.LogDebug(
            "ListUserMedia: owner={Owner} kind={Kind} returned={Count} hasMore={HasMore}",
            ownerId, kind, page.Count, hasMore || nextCursor is not null);

        return response;
    }
}
