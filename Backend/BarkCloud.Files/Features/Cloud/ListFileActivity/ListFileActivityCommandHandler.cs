using System.Text.Json.Nodes;

using BarkCloud.Files.Domain;
using BarkCloud.Files.Persistence;
using BarkCloud.GrpcServer.XAuth;
using BarkCloud.Proto.Files;
using BarkCloud.Shared.Exceptions.Files;

using Google.Protobuf.WellKnownTypes;

using MediatR;

namespace BarkCloud.Files.Features.Cloud.ListFileActivity;

/// <summary>
/// История файла. Рядом с id папок в details_json отдаются их текущие пути:
/// directoryId → directoryPath, oldDirectoryId → oldDirectoryPath, newDirectoryId → newDirectoryPath.
/// Корень — "/", удалённая папка — null.
/// </summary>
public class ListFileActivityCommandHandler : IRequestHandler<ListFileActivityCommand, ListFileActivityResponse>
{
    private static readonly (string IdKey, string PathKey)[] DirectoryKeys =
    [
        ("directoryId", "directoryPath"),
        ("oldDirectoryId", "oldDirectoryPath"),
        ("newDirectoryId", "newDirectoryPath"),
    ];

    private readonly IFileActivityStorage _activityStorage;
    private readonly IUploadedFilesStorage _filesStorage;
    private readonly ICloudHierarchyStorage _hierarchy;
    private readonly UserContext _userContext;

    public ListFileActivityCommandHandler(
        IFileActivityStorage activityStorage,
        IUploadedFilesStorage filesStorage,
        ICloudHierarchyStorage hierarchy,
        UserContext userContext)
    {
        _activityStorage = activityStorage;
        _filesStorage = filesStorage;
        _hierarchy = hierarchy;
        _userContext = userContext;
    }

    public async Task<ListFileActivityResponse> Handle(ListFileActivityCommand request, CancellationToken cancellationToken)
    {
        var ownerId = _userContext.UserId;

        var file = await _filesStorage.GetFile(request.FileId);
        if (file is null)
            throw new BarkCloud.Shared.Exceptions.Files.FileNotFoundException();
        if (!file.Uploaders.Contains(ownerId))
            throw new CloudAccessDeniedException();
        if (!file.IsReady())
            throw new FileNotReadyException();

        var limit = request.Limit is > 0 and <= 100 ? request.Limit : 30;
        var events = await _activityStorage.ListPage(
            ownerId,
            request.FileId,
            request.CursorCreatedAt,
            request.CursorEventId,
            limit,
            cancellationToken);

        var page = events.Take(limit).ToList();
        var response = new ListFileActivityResponse();
        var details = await GetDetailsWithPaths(ownerId, page, cancellationToken);
        response.Items.AddRange(page.Select((activity, index) => ToGrpc(activity, details[index])));

        if (events.Count > limit)
        {
            var last = page[^1];
            response.NextCursorCreatedAt = Timestamp.FromDateTime(DateTime.SpecifyKind(last.CreatedAt, DateTimeKind.Utc));
            response.NextCursorEventId = last.Id.ToString();
        }

        return response;
    }

    private async Task<List<string>> GetDetailsWithPaths(
        long ownerId, List<FileActivityEvent> page, CancellationToken cancellationToken)
    {
        var details = page.Select(activity => JsonNode.Parse(activity.DetailsJson)!.AsObject()).ToList();
        var directories = (
            from item in details
            from key in DirectoryKeys
            where item.ContainsKey(key.IdKey)
            select (Details: item, key.PathKey, Id: item[key.IdKey]!.GetValue<Guid>())).ToList();
        if (directories.Count == 0)
            return page.Select(activity => activity.DetailsJson).ToList();

        var paths = await _hierarchy.GetDirectoryPaths(
            ownerId, directories.Select(directory => directory.Id).Distinct().ToList(), cancellationToken);
        foreach (var (item, pathKey, id) in directories)
        {
            // Для ненайденной папки хранилище тоже возвращает "/" — без проверки она выглядела бы корнем.
            var deleted = id != CloudHierarchyStorage.RootDirectoryId && paths[id] == "/";
            item[pathKey] = deleted ? null : paths[id];
        }

        return details.Select(item => item.ToJsonString()).ToList();
    }

    private static FileActivityInfo ToGrpc(FileActivityEvent activity, string detailsJson)
    {
        return new FileActivityInfo
        {
            Id = activity.Id.ToString(),
            FileId = activity.FileId.ToString(),
            EntryId = activity.EntryId?.ToString() ?? string.Empty,
            ActorUserId = activity.ActorUserId,
            Kind = activity.Kind,
            Summary = activity.Summary,
            DetailsJson = detailsJson,
            CreatedAt = Timestamp.FromDateTime(DateTime.SpecifyKind(activity.CreatedAt, DateTimeKind.Utc))
        };
    }
}
