using System.Text.Json;

using BarkCloud.Proto.Files;
using BarkCloud.Proto.Torrent;
using BarkCloud.Web.Auth;
using BarkCloud.Web.Infrastructure;
using BarkCloud.Web.Rendering;

using Grpc.Core;
using Google.Protobuf.WellKnownTypes;

namespace BarkCloud.Web.Endpoints;

/// <summary>Объединяет поиск Files и Torrent в один same-origin JSON API для SPA.</summary>
public static class SearchEndpoints
{
    private static readonly JsonSerializerOptions Json = new();
    private static readonly IReadOnlyDictionary<string, SearchSection> Sections = new Dictionary<string, SearchSection>(StringComparer.OrdinalIgnoreCase)
    {
        ["photos"] = SearchSection.Photos,
        ["videos"] = SearchSection.Videos,
        ["files"] = SearchSection.Files,
        ["tracks"] = SearchSection.Tracks,
        ["albums"] = SearchSection.Albums,
        ["playlists"] = SearchSection.Playlists,
        ["folders"] = SearchSection.Folders,
        ["shared"] = SearchSection.Shared,
        ["trash"] = SearchSection.Trash,
    };

    public static void MapSearchEndpoints(this WebApplication app)
    {
        var tagsApi = app.MapGroup("/api/settings/tags");
        tagsApi.MapGet("", async (HttpContext http, AuthGateway auth, SearchApi.SearchApiClient files) =>
        {
            var user = await auth.AuthenticateAsync(http);
            if (user is null) return Results.Unauthorized();
            try
            {
                var result = await files.ListUserTagsAsync(new Empty(), BrowserContext.UserToken(user.AccessToken),
                    deadline: DateTime.UtcNow.AddSeconds(5), cancellationToken: http.RequestAborted);
                return Results.Json(new { items = result.Items.Select(TagJson) }, Json);
            }
            catch (RpcException ex) { return TagError(ex); }
        });
        tagsApi.MapPost("/save", async (HttpContext http, AuthGateway auth, SearchApi.SearchApiClient files, TagBody body) =>
        {
            var user = await auth.AuthenticateAsync(http);
            if (user is null) return Results.Unauthorized();
            try
            {
                var result = await files.SaveUserTagAsync(new SaveUserTagRequest
                    { Id = body.Id ?? "", Name = body.Name ?? "", Color = body.Color ?? "" }, BrowserContext.UserToken(user.AccessToken),
                    deadline: DateTime.UtcNow.AddSeconds(10), cancellationToken: http.RequestAborted);
                return Results.Json(TagJson(result), Json);
            }
            catch (RpcException ex) { return TagError(ex); }
        });
        tagsApi.MapPost("/delete", async (HttpContext http, AuthGateway auth, SearchApi.SearchApiClient files, DeleteTagBody body) =>
        {
            var user = await auth.AuthenticateAsync(http);
            if (user is null) return Results.Unauthorized();
            try
            {
                await files.DeleteUserTagAsync(new DeleteUserTagRequest { Id = body.Id ?? "" }, BrowserContext.UserToken(user.AccessToken),
                    deadline: DateTime.UtcNow.AddSeconds(10), cancellationToken: http.RequestAborted);
                return Results.Ok();
            }
            catch (RpcException ex) { return TagError(ex); }
        });
        var api = app.MapGroup("/api/search");

        api.MapGet("/filters", async (HttpContext http, AuthGateway auth, SearchApi.SearchApiClient files) =>
        {
            var user = await auth.AuthenticateAsync(http);
            if (user is null)
                return Results.Json(new { error = "Не авторизован" }, Json, statusCode: 401);
            try
            {
                var result = await files.GetSearchFilterOptionsAsync(new Empty(), BrowserContext.UserToken(user.AccessToken),
                    deadline: DateTime.UtcNow.AddSeconds(5), cancellationToken: http.RequestAborted);
                return Results.Json(new
                {
                    tags = result.Tags.Select(tag => new { id = tag.Id, name = tag.Name, color = tag.Color, fileCount = tag.FileCount })
                }, Json);
            }
            catch (RpcException ex) when (ex.StatusCode == StatusCode.Unauthenticated)
            {
                return Results.Unauthorized();
            }
            catch (RpcException ex)
            {
                return Results.Json(new { error = "Фильтры поиска временно недоступны" }, Json,
                    statusCode: ex.StatusCode == StatusCode.Unimplemented ? 503 : 502);
            }
        });

        api.MapGet("/suggest", async (HttpContext http, AuthGateway auth, SearchApi.SearchApiClient files, TorrentApi.TorrentApiClient torrents,
            FeatureConfigurationGateway features, string? q) =>
            await Search(http, auth, files, torrents, features, q, null, null, null, null, suggestion: true));

        api.MapGet("", async (HttpContext http, AuthGateway auth, SearchApi.SearchApiClient files, TorrentApi.TorrentApiClient torrents,
            FeatureConfigurationGateway features, string? q, string? section, string? cursor, string[]? tag, int? rating) =>
            await Search(http, auth, files, torrents, features, q, section, cursor, tag, rating, suggestion: false));

        api.MapGet("/hit", async (HttpContext http, AuthGateway auth, SearchApi.SearchApiClient files, TorrentApi.TorrentApiClient torrents,
            FeatureConfigurationGateway features, string? kind, string? id) =>
        {
            var user = await auth.AuthenticateAsync(http);
            if (user is null)
                return Results.Json(new { error = "Не авторизован" }, Json, statusCode: 401);
            if (string.IsNullOrWhiteSpace(kind) || string.IsNullOrWhiteSpace(id))
                return Results.Json(new { error = "Не указан результат" }, Json, statusCode: 400);

            try
            {
                var token = BrowserContext.UserToken(user.AccessToken);
                if (kind.Equals("torrent", StringComparison.OrdinalIgnoreCase))
                {
                    if (!await features.TorrentEnabledAsync(http.RequestAborted))
                        return Results.Json(new { error = "Результат больше недоступен" }, Json, statusCode: 404);
                    var torrent = await torrents.GetTorrentAsync(new TorrentIdRequest { Id = id }, token,
                        deadline: DateTime.UtcNow.AddSeconds(5), cancellationToken: http.RequestAborted);
                    return Results.Json(ToTorrentJson(torrent), Json);
                }

                if (!TryParseKind(kind, out var hitKind))
                    return Results.Json(new { error = "Неизвестный тип результата" }, Json, statusCode: 400);
                var hit = await files.ResolveHitAsync(new SearchHitReference { Kind = hitKind, Id = id }, token,
                    deadline: DateTime.UtcNow.AddSeconds(5), cancellationToken: http.RequestAborted);
                return Results.Json(ToJson(hit), Json);
            }
            catch (RpcException ex) when (ex.StatusCode is StatusCode.NotFound or StatusCode.PermissionDenied)
            {
                return Results.Json(new { error = "Результат больше недоступен" }, Json, statusCode: 404);
            }
            catch (RpcException ex)
            {
                return Results.Json(new { error = ex.Status.Detail }, Json, statusCode: 502);
            }
        });

        var filesApi = app.MapGroup("/api/files");
        filesApi.MapGet("/{fileId}/search-metadata", async (HttpContext http, AuthGateway auth, SearchApi.SearchApiClient files, string fileId) =>
        {
            var user = await auth.AuthenticateAsync(http);
            if (user is null)
                return Results.Json(new { error = "Не авторизован" }, Json, statusCode: 401);
            if (!Guid.TryParse(fileId, out _))
                return Results.Json(new { error = "Некорректный id файла" }, Json, statusCode: 400);
            try
            {
                var result = await files.GetFileSearchMetadataAsync(new GetFileSearchMetadataRequest { FileId = fileId },
                    BrowserContext.UserToken(user.AccessToken), deadline: DateTime.UtcNow.AddSeconds(5), cancellationToken: http.RequestAborted);
                return Results.Json(new { alias = result.Alias, tags = result.Tags.ToArray(), rating = result.Rating }, Json);
            }
            catch (RpcException ex) when (ex.StatusCode is StatusCode.NotFound or StatusCode.PermissionDenied)
            {
                return Results.NotFound();
            }
            catch (RpcException ex) when (ex.StatusCode == StatusCode.InvalidArgument)
            {
                return Results.BadRequest(new { error = ex.Status.Detail });
            }
            catch (RpcException ex)
            {
                return Results.Json(new { error = ex.Status.Detail }, Json, statusCode: 502);
            }
        });
        filesApi.MapPut("/{fileId}/search-metadata", async (HttpContext http, AuthGateway auth, SearchApi.SearchApiClient files,
            string fileId, SearchMetadataBody body) =>
        {
            var user = await auth.AuthenticateAsync(http);
            if (user is null)
                return Results.Json(new { error = "Не авторизован" }, Json, statusCode: 401);
            if (!Guid.TryParse(fileId, out _))
                return Results.Json(new { error = "Некорректный id файла" }, Json, statusCode: 400);

            try
            {
                var req = new ReplaceFileSearchMetadataRequest { FileId = fileId, Alias = body.Alias ?? string.Empty };
                req.Tags.AddRange(body.Tags ?? Array.Empty<string>());
                if (body.Rating.HasValue)
                    req.Rating = body.Rating.Value;
                var result = await files.ReplaceFileSearchMetadataAsync(req, BrowserContext.UserToken(user.AccessToken),
                    deadline: DateTime.UtcNow.AddSeconds(5), cancellationToken: http.RequestAborted);
                return Results.Json(new { alias = result.Alias, tags = result.Tags.ToArray(), rating = result.Rating }, Json);
            }
            catch (RpcException ex) when (ex.StatusCode is StatusCode.InvalidArgument or StatusCode.FailedPrecondition)
            {
                return Results.Json(new { error = ex.Status.Detail }, Json, statusCode: 400);
            }
            catch (RpcException ex) when (ex.StatusCode is StatusCode.NotFound or StatusCode.PermissionDenied)
            {
                return Results.Json(new { error = "Файл не найден" }, Json, statusCode: 404);
            }
            catch (RpcException ex)
            {
                return Results.Json(new { error = ex.Status.Detail }, Json, statusCode: 502);
            }
        });
    }

    private sealed record TagBody(string? Id, string? Name, string? Color);
    private sealed record DeleteTagBody(string? Id);
    private static object TagJson(UserTagData tag) => new { id = tag.Id, name = tag.Name, color = tag.Color };
    private static IResult TagError(RpcException ex) => Results.Json(new { error = ex.Status.Detail }, Json,
        statusCode: ex.StatusCode switch
        {
            StatusCode.InvalidArgument => 400,
            StatusCode.NotFound or StatusCode.PermissionDenied => 404,
            StatusCode.AlreadyExists => 409,
            _ => 502
        });

    private static async Task<IResult> Search(
        HttpContext http,
        AuthGateway auth,
        SearchApi.SearchApiClient files,
        TorrentApi.TorrentApiClient torrents,
        FeatureConfigurationGateway features,
        string? rawQuery,
        string? rawSection,
        string? cursor,
        string[]? rawTags,
        int? rating,
        bool suggestion)
    {
        var user = await auth.AuthenticateAsync(http);
        if (user is null)
            return Results.Json(new { error = "Не авторизован" }, Json, statusCode: 401);

        var query = (rawQuery ?? string.Empty).Trim();
        if (query.Length > 200)
            return Results.Json(new { error = "Поисковый запрос не длиннее 200 символов" }, Json, statusCode: 400);
        var filterActive = !suggestion && (rawTags is { Length: > 0 } || rating.HasValue);
        if (query.Length < 2 && !(filterActive && query.Length == 0))
            return Results.Json(new { query, sections = Array.Empty<object>() }, Json);

        var token = BrowserContext.UserToken(user.AccessToken);
        var onlyTorrents = string.Equals(rawSection, "torrents", StringComparison.OrdinalIgnoreCase);
        SearchSection? section = null;
        if (!string.IsNullOrWhiteSpace(rawSection) && !onlyTorrents)
        {
            if (!Sections.TryGetValue(rawSection, out var parsed))
                return Results.Json(new { error = "Неизвестная группа поиска" }, Json, statusCode: 400);
            section = parsed;
        }

        if (filterActive && (onlyTorrents || section.HasValue && !IsFileFilterSection(section.Value)))
            return Results.Json(new { query, sections = Array.Empty<object>() }, Json);

        var filesRequest = new SearchRequest { Query = query };
        if (filterActive)
        {
            filesRequest.TagIds.AddRange(rawTags ?? Array.Empty<string>());
            if (rating.HasValue)
                filesRequest.Rating = rating.Value;
        }
        if (!onlyTorrents)
        {
            if (section.HasValue)
            {
                filesRequest.Pages.Add(new SearchSectionPage
                {
                    Section = section.Value,
                    Limit = suggestion ? 3 : IsGrid(section.Value) ? 12 : 20,
                    Cursor = cursor ?? string.Empty
                });
            }
            else
            {
                foreach (var pair in Sections.Where(pair => !filterActive || IsFileFilterSection(pair.Value)))
                    filesRequest.Pages.Add(new SearchSectionPage
                    {
                        Section = pair.Value,
                        Limit = suggestion ? 3 : IsGrid(pair.Value) ? 12 : 20
                    });
            }
        }

        // Выключенные торренты не попадают в выдачу: раздела нет, а не «недоступен».
        // Флаг читаем параллельно с поиском Files.
        var torrentEnabledTask = !filterActive && (section is null || onlyTorrents)
            ? features.TorrentEnabledAsync(http.RequestAborted)
            : Task.FromResult(false);
        var deadline = DateTime.UtcNow.AddSeconds(suggestion ? 2 : 5);
        var filesTask = onlyTorrents
            ? Task.FromResult(new SearchResponse())
            : files.SearchAsync(filesRequest, token, deadline: deadline, cancellationToken: http.RequestAborted).ResponseAsync;
        var includeTorrents = await torrentEnabledTask;
        var torrentTask = includeTorrents
            ? torrents.SearchTorrentsAsync(new SearchTorrentsRequest
            {
                Query = query,
                Limit = suggestion ? 3 : 20,
                Cursor = onlyTorrents ? cursor ?? string.Empty : string.Empty
            }, token, deadline: deadline, cancellationToken: http.RequestAborted).ResponseAsync
            : Task.FromResult<SearchTorrentsResponse?>(null);

        SearchResponse filesResponse;
        try
        {
            filesResponse = await filesTask;
        }
        catch (RpcException ex) when (ex.StatusCode == StatusCode.InvalidArgument)
        {
            return Results.Json(new { error = ex.Status.Detail }, Json, statusCode: 400);
        }
        catch (RpcException ex)
        {
            return Results.Json(new { error = ex.Status.Detail }, Json, statusCode: 502);
        }

        if (filterActive && !filesResponse.FiltersApplied)
            return Results.Json(new { error = "Фильтры поиска не поддерживаются текущей версией Files" }, Json, statusCode: 503);

        SearchTorrentsResponse? torrentsResponse = null;
        var torrentUnavailable = false;
        if (includeTorrents)
        {
            try
            {
                torrentsResponse = await torrentTask;
            }
            catch (RpcException)
            {
                torrentUnavailable = true;
            }
        }

        var sections = filesResponse.Sections.Select(s => new
        {
            key = ToKey(s.Section),
            items = s.Hits.Select(ToJson).ToArray(),
            nextCursor = s.NextCursor,
            hasMore = s.HasMore,
            unavailable = false
        }).Cast<object>().ToList();
        if (includeTorrents)
        {
            sections.Add(new
            {
                key = "torrents",
                items = torrentsResponse?.Torrents.Select(ToTorrentJson).ToArray() ?? Array.Empty<object>(),
                nextCursor = torrentsResponse?.NextCursor ?? string.Empty,
                hasMore = torrentsResponse?.HasMore ?? false,
                unavailable = torrentUnavailable
            });
        }
        return Results.Json(new { query, sections }, Json);
    }

    private static bool IsFileFilterSection(SearchSection section) =>
        section is SearchSection.Photos or SearchSection.Videos or SearchSection.Files or SearchSection.Tracks;

    private static bool IsGrid(SearchSection section) => section is SearchSection.Photos or SearchSection.Videos or SearchSection.Albums or SearchSection.Playlists;

    private static string ToKey(SearchSection section) => section switch
    {
        SearchSection.Photos => "photos",
        SearchSection.Videos => "videos",
        SearchSection.Files => "files",
        SearchSection.Tracks => "tracks",
        SearchSection.Albums => "albums",
        SearchSection.Playlists => "playlists",
        SearchSection.Folders => "folders",
        SearchSection.Shared => "shared",
        SearchSection.Trash => "trash",
        _ => "unknown"
    };

    private static bool TryParseKind(string value, out SearchHitKind kind)
    {
        kind = value.ToLowerInvariant() switch
        {
            "photo" => SearchHitKind.Photo,
            "video" => SearchHitKind.Video,
            "file" => SearchHitKind.File,
            "track" => SearchHitKind.Track,
            "album" => SearchHitKind.Album,
            "playlist" => SearchHitKind.Playlist,
            "folder" => SearchHitKind.Folder,
            "dynamicfolder" => SearchHitKind.DynamicFolder,
            "sharedfile" => SearchHitKind.SharedFile,
            "sharedfolder" => SearchHitKind.SharedFolder,
            "sharedplaylist" => SearchHitKind.SharedPlaylist,
            "trash" => SearchHitKind.Trash,
            _ => SearchHitKind.Unspecified
        };
        return kind != SearchHitKind.Unspecified;
    }

    private static object ToJson(SearchHit hit) => new
    {
        kind = ToKind(hit.Kind),
        id = hit.Id,
        fileId = hit.FileId,
        entryId = hit.EntryId,
        title = hit.Title,
        subtitle = hit.Subtitle,
        previewUrl = hit.PreviewUrl,
        jpegViewUrl = hit.JpegViewUrl,
        placeholder = CloudJson.Placeholder(hit.Placeholder),
        mediaKind = hit.MediaKind.ToString().Replace("MediaKind", "", StringComparison.Ordinal).ToLowerInvariant(),
        favorite = hit.Favorite,
        matchField = hit.MatchField,
        matchValue = hit.MatchValue,
        createdAt = hit.CreatedAt?.ToDateTimeOffset(),
        size = hit.Size,
    };

    private static string ToKind(SearchHitKind kind) => kind switch
    {
        SearchHitKind.Photo => "photo",
        SearchHitKind.Video => "video",
        SearchHitKind.File => "file",
        SearchHitKind.Track => "track",
        SearchHitKind.Album => "album",
        SearchHitKind.Playlist => "playlist",
        SearchHitKind.Folder => "folder",
        SearchHitKind.DynamicFolder => "dynamicFolder",
        SearchHitKind.SharedFile => "sharedFile",
        SearchHitKind.SharedFolder => "sharedFolder",
        SearchHitKind.SharedPlaylist => "sharedPlaylist",
        SearchHitKind.Trash => "trash",
        _ => "unknown"
    };

    private static object ToTorrentJson(TorrentInfo torrent) => new
    {
        kind = "torrent",
        id = torrent.Id,
        fileId = "",
        entryId = "",
        title = torrent.Name,
        subtitle = torrent.InfoHash,
        previewUrl = "",
        mediaKind = "other",
        favorite = false,
        matchField = "name",
        matchValue = torrent.Name,
        createdAt = torrent.AddedAt?.ToDateTimeOffset(),
        size = torrent.TotalSize,
        status = torrent.Status.ToString().Replace("TorrentStatus", "", StringComparison.Ordinal).ToLowerInvariant(),
        progress = torrent.Progress,
    };

    private sealed record SearchMetadataBody(string? Alias, string[]? Tags, int? Rating);
}
