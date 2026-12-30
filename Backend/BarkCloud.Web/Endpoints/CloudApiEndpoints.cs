using System.Globalization;
using System.Text.Json;

using BarkCloud.Proto.Files;
using BarkCloud.Proto.Users;
using BarkCloud.Web.Auth;
using BarkCloud.Web.Infrastructure;
using BarkCloud.Web.Rendering;

using Google.Protobuf.WellKnownTypes;

using Grpc.Core;

namespace BarkCloud.Web.Endpoints;

/// <summary>
/// Same-origin JSON-API для React-страниц (Фото / Видео / Файлы). Проксирует вызовы
/// в Files-сервис (CloudApi / AlbumApi / FilesApi) с пользовательским токеном из cookie.
/// Управление Upload 2.0 идёт через Web; части передаются прямо в Files.
/// </summary>
public static class CloudApiEndpoints
{
    // дефолтный энкодер экранирует < > & — безопасно; имена свойств уже в нужном регистре
    private static readonly JsonSerializerOptions Json = new();

    // x-error-code из трейлеров gRPC (см. CloudAccessDeniedException в Shared.Exceptions)
    private const string ErrCloudAccessDenied = "D4F1E2A8-9C5B-4A77-83BB-5E6F7A8B9C01";

    /// <summary>
    /// Размеры подпапок — вспомогательные данные листинга: при сбое Files-сервиса папки показываются без размеров.
    /// Unauthenticated не глотаем, его обрабатывает Guarded (обновление токена).
    /// </summary>
    private static async Task<Dictionary<string, long>> FetchSubdirectorySizesAsync(
        DirectorySizeApi.DirectorySizeApiClient client, ILoggerFactory loggerFactory, string? parentId, Metadata headers, CancellationToken cancellationToken)
    {
        try
        {
            var response = await client.GetSubdirectorySizesAsync(
                new GetSubdirectorySizesRequest { ParentId = parentId ?? string.Empty },
                new CallOptions(headers: headers, deadline: DateTime.UtcNow.AddSeconds(15), cancellationToken: cancellationToken)).ResponseAsync;
            return response.Sizes.ToDictionary(s => s.DirectoryId, s => s.SizeBytes);
        }
        catch (RpcException ex) when (ex.StatusCode != StatusCode.Unauthenticated)
        {
            loggerFactory.CreateLogger(nameof(CloudApiEndpoints)).LogWarning(ex, "Не удалось получить размеры подпапок папки {ParentId}", parentId);
            return new Dictionary<string, long>();
        }
    }

    internal static SearchFilesRequest BuildSearchFilesRequest(
        string query,
        string? kind,
        int? limit,
        string? cursorAt,
        string? cursorId)
    {
        var request = new SearchFilesRequest { Query = query, Limit = limit is > 0 and <= 200 ? limit.Value : 50 };
        if (kind is "media" or "photo" or "video") request.ExcludeHiddenFromGallery = true;
        switch (kind)
        {
            case "media": request.KindFilter.Add(MediaKind.Photo); request.KindFilter.Add(MediaKind.Video); break;
            case "photo": request.KindFilter.Add(MediaKind.Photo); break;
            case "video": request.KindFilter.Add(MediaKind.Video); break;
        }
        if (DateTimeOffset.TryParse(cursorAt, out var dt))
            request.CursorCreatedAt = Timestamp.FromDateTimeOffset(dt.ToUniversalTime());
        if (!string.IsNullOrEmpty(cursorId))
            request.CursorEntryId = cursorId;
        return request;
    }

    public static void MapCloudApiEndpoints(this WebApplication app)
    {
        var api = app.MapGroup("/api");

        // ───────────────────────── Каркас (профиль/хранилище/версия) ─────────────────────────

        // Данные общего каркаса SPA (Sidebar/Topbar/Footbar). Раньше инлайнились в shared.jsx
        // через плейсхолдеры {{ }}; теперь SPA грузит их через /api/me при монтировании AppShell.
        api.MapGet("/me", async (HttpContext http, AuthGateway auth, PageDataBuilder data) =>
        {
            var user = await auth.AuthenticateAsync(http);
            if (user is null)
                return Results.Json(new { error = "Не авторизован" }, Json, statusCode: 401);

            var includeStorage = !string.Equals(http.Request.Query["includeStorage"], "false", StringComparison.OrdinalIgnoreCase);
            var v = await data.BuildShellAsync(user, http, includeStorage);
            int.TryParse(v.GetValueOrDefault("storage.percent"), out var percent);
            double.TryParse(v.GetValueOrDefault("storage.other_pct"), NumberStyles.Float, CultureInfo.InvariantCulture, out var otherPct);
            double.TryParse(v.GetValueOrDefault("storage.s3_pct"), NumberStyles.Float, CultureInfo.InvariantCulture, out var s3Pct);
            bool.TryParse(v.GetValueOrDefault("storage.all_s3_stats_available"), out var allS3StatsAvailable);
            var torrentEnabled = !bool.TryParse(v.GetValueOrDefault("features.torrent_enabled"), out var parsedTorrent) || parsedTorrent;

            return Results.Json(new
            {
                user = new
                {
                    id = user.UserId.ToString(CultureInfo.InvariantCulture),
                    initials = v.GetValueOrDefault("user.initials"),
                    displayName = v.GetValueOrDefault("user.display_name"),
                    role = v.GetValueOrDefault("user.role"),
                    avatarUrl = v.GetValueOrDefault("user.avatar_url")
                },
                storage = includeStorage ? new
                {
                    usedLabel = v.GetValueOrDefault("storage.used_label"),
                    totalLabel = v.GetValueOrDefault("storage.total_label"),
                    percent,
                    otherPct,
                    s3Pct,
                    allS3StatsAvailable
                } : null,
                app = new
                {
                    version = v.GetValueOrDefault("app.version"),
                    edition = v.GetValueOrDefault("app.edition")
                },
                server = new { host = v.GetValueOrDefault("server.host") },
                features = new { torrentEnabled },
                sync = new
                {
                    status = v.GetValueOrDefault("sync.status"),
                    lastAt = v.GetValueOrDefault("sync.last_at")
                }
            }, Json);
        });

        // Лёгкий рефетч блока хранилища (Sidebar) при переключении вкладок SPA.
        api.MapGet("/storage", async (HttpContext http, AuthGateway auth, PageDataBuilder data) =>
        {
            var user = await auth.AuthenticateAsync(http);
            if (user is null)
                return Results.Json(new { error = "Не авторизован" }, Json, statusCode: 401);

            return Results.Json(await data.BuildStorageAsync(user, http.RequestAborted), Json);
        });

        // ───────────────────────── Каталоги ─────────────────────────

        api.MapGet("/cloud/list", async (HttpContext http, AuthGateway auth, CloudApi.CloudApiClient cloud,
            DirectorySizeApi.DirectorySizeApiClient directorySizes, ILoggerFactory loggerFactory,
            string? dir, int? limit, string? cursorName, string? cursorId, string? cursor, bool? savedView) =>
            await Guarded(http, auth, async token =>
            {
                var req = new ListDirectoryRequest
                {
                    Limit = limit is > 0 ? Math.Min(limit.Value, 200) : 50,
                    // Сортировку папки хранит Files; без savedView порядок прежний, по имени.
                    UseSavedView = savedView == true,
                    Cursor = cursor ?? ""
                };
                if (!string.IsNullOrEmpty(dir)) req.DirectoryId = dir;
                if (!string.IsNullOrWhiteSpace(cursorName)) req.CursorName = cursorName;
                if (!string.IsNullOrWhiteSpace(cursorId)) req.CursorEntryId = cursorId;

                // Листинг и размеры подпапок — параллельно; размеры берутся из кеша Files-сервиса.
                var listingTask = cloud.ListDirectoryDetailedAsync(req, token, cancellationToken: http.RequestAborted).ResponseAsync;
                var sizesTask = FetchSubdirectorySizesAsync(directorySizes, loggerFactory, dir, token, http.RequestAborted);
                await Task.WhenAll(listingTask, sizesTask);
                var listing = listingTask.Result;
                var sizeById = sizesTask.Result;

                return Results.Json(new
                {
                    dirs = listing.Subdirs
                        .Select(d => CloudJson.Dir(d, sizeById.TryGetValue(d.Id, out var size) ? size : (long?)null))
                        .ToArray(),
                    files = listing.Files.Select(CloudJson.Entry).ToArray(),
                    nextCursorName = listing.NextCursorName,
                    nextCursorId = listing.NextCursorEntryId,
                    nextCursor = listing.NextCursor,
                    view = CloudJson.DirView(listing.View)
                }, Json);
            }));

        // Поиск файлов пользователя по имени (по всему облаку), cursor-пагинация.
        // kind: media (фото+видео) | photo | video; эти варианты исключают скрытые из галереи папки.
        // Не задан — все типы без фильтра видимости.
        api.MapGet("/cloud/search", async (HttpContext http, AuthGateway auth, CloudApi.CloudApiClient cloud,
            string? q, string? kind, int? limit, string? cursorAt, string? cursorId) =>
            await Guarded(http, auth, async token =>
            {
                var query = (q ?? "").Trim();
                if (query.Length == 0)
                    return Results.Json(new { files = Array.Empty<object>(), nextCursorAt = (DateTimeOffset?)null, nextCursorId = "" }, Json);

                var req = BuildSearchFilesRequest(query, kind, limit, cursorAt, cursorId);

                var resp = await cloud.SearchFilesAsync(req, token);
                return Results.Json(new
                {
                    files = resp.Files.Select(CloudJson.Entry).ToArray(),
                    nextCursorAt = resp.NextCursorCreatedAt?.ToDateTimeOffset(),
                    nextCursorId = resp.NextCursorEntryId
                }, Json);
            }));

        api.MapGet("/cloud/dir/properties", async (HttpContext http, AuthGateway auth, CloudApi.CloudApiClient cloud,
            string id) =>
            await Guarded(http, auth, async token =>
            {
                var properties = await cloud.GetDirectoryPropertiesAsync(
                    new GetDirectoryPropertiesRequest { DirectoryId = id }, token);
                return Results.Json(CloudJson.DirProperties(properties), Json);
            }));

        api.MapPost("/cloud/dir", async (HttpContext http, AuthGateway auth, CloudApi.CloudApiClient cloud, DirCreate body) =>
            await Guarded(http, auth, async token =>
            {
                var info = await cloud.CreateDirectoryAsync(
                    new CreateDirectoryRequest { ParentId = body.ParentId ?? "", Name = body.Name }, token);
                // Только что созданная папка пуста.
                return Results.Json(CloudJson.Dir(info, 0), Json);
            }));

        api.MapPost("/cloud/dir/visibility", async (HttpContext http, AuthGateway auth, CloudApi.CloudApiClient cloud, VisibilityReq body) =>
            await Guarded(http, auth, async token =>
            {
                var properties = await cloud.SetDirectoryVisibilityAsync(new SetDirectoryVisibilityRequest
                {
                    DirectoryId = body.Id,
                    Inherit = body.Inherit,
                    HideFromGallery = body.HideFromGallery,
                    HideFromSearch = body.HideFromSearch
                }, token);
                return Results.Json(CloudJson.DirProperties(properties), Json);
            }));

        api.MapPost("/cloud/dir/appearance", async (HttpContext http, AuthGateway auth, CloudApi.CloudApiClient cloud, AppearanceReq body) =>
            await Guarded(http, auth, async token =>
            {
                var info = await cloud.SetDirectoryAppearanceAsync(new SetDirectoryAppearanceRequest
                {
                    DirectoryId = body.Id,
                    IconKey = body.IconKey ?? "",
                    IconColor = body.IconColor ?? ""
                }, token);
                return Results.Json(CloudJson.Dir(info), Json);
            }));

        // Вид (list|grid) и сортировка одной папки; пустой id — корень.
        api.MapPost("/cloud/dir/view", async (HttpContext http, AuthGateway auth, CloudApi.CloudApiClient cloud, DirViewReq body) =>
            await Guarded(http, auth, async token =>
            {
                var view = await cloud.SetDirectoryViewAsync(new SetDirectoryViewRequest
                {
                    DirectoryId = body.Id ?? "",
                    View = new DirectoryView
                    {
                        Mode = body.Mode switch
                        {
                            "list" => DirectoryViewMode.DirectoryViewList,
                            "grid" => DirectoryViewMode.DirectoryViewGrid,
                            _ => DirectoryViewMode.DirectoryViewDefault
                        },
                        Sort = CloudJson.ParseSort(body.Sort),
                        SortDescending = body.Desc
                    }
                }, token);
                return Results.Json(CloudJson.DirView(view), Json);
            }));

        api.MapPost("/cloud/dir/rename", async (HttpContext http, AuthGateway auth, CloudApi.CloudApiClient cloud, RenameReq body) =>
            await Guarded(http, auth, async token =>
            {
                await cloud.RenameDirectoryAsync(new RenameDirectoryRequest { DirectoryId = body.Id, NewName = body.Name }, token);
                return Results.Json(new { ok = true }, Json);
            }));

        api.MapPost("/cloud/dir/move", async (HttpContext http, AuthGateway auth, CloudApi.CloudApiClient cloud, MoveReq body) =>
            await Guarded(http, auth, async token =>
            {
                await cloud.MoveDirectoryAsync(new MoveDirectoryRequest { DirectoryId = body.Id, NewParentId = body.ParentId ?? "" }, token);
                return Results.Json(new { ok = true }, Json);
            }));

        api.MapPost("/cloud/dir/delete", async (HttpContext http, AuthGateway auth, CloudApi.CloudApiClient cloud, IdReq body) =>
            await Guarded(http, auth, async token =>
            {
                await cloud.DeleteDirectoryAsync(new DeleteDirectoryRequest { DirectoryId = body.Id }, token);
                return Results.Json(new { ok = true }, Json);
            }));

        // Путь до объекта в иерархии (для «Показать в папке» из галереи): segments — папки от корня до файла.
        api.MapGet("/cloud/path", async (HttpContext http, AuthGateway auth, CloudApi.CloudApiClient cloud, string? entry, string? dir) =>
            await Guarded(http, auth, async token =>
            {
                var req = new GetPathRequest();
                if (!string.IsNullOrEmpty(entry)) req.EntryId = entry;
                else if (!string.IsNullOrEmpty(dir)) req.DirectoryId = dir;
                else return Results.Json(new { error = "Не указан entry или dir" }, Json, statusCode: 400);

                var resp = await cloud.GetPathAsync(req, token);
                return Results.Json(new
                {
                    segments = resp.Segments.Select(s => new { id = s.Id, name = s.Name }).ToArray(),
                    fullPath = resp.FullPath
                }, Json);
            }));

        // ───────────────────────── Записи файлов в каталоге ─────────────────────────

        api.MapPost("/cloud/attach", async (HttpContext http, AuthGateway auth, CloudApi.CloudApiClient cloud, AttachReq body) =>
            await Guarded(http, auth, async token =>
            {
                await cloud.AttachFileAsync(
                    new AttachFileRequest
                    {
                        DirectoryId = body.Dir ?? "",
                        FileId = body.FileId,
                        Name = body.Name,
                        RouteByMediaKind = body.RouteByMediaKind,
                        UploadSessionId = body.UploadSessionId ?? "",
                        IsUploadRetry = body.IsUploadRetry
                    }, token);
                return Results.Json(new { ok = true }, Json);
            }));

        api.MapPost("/cloud/entry/rename", async (HttpContext http, AuthGateway auth, CloudApi.CloudApiClient cloud, EntryRenameReq body) =>
            await Guarded(http, auth, async token =>
            {
                await cloud.RenameFileEntryAsync(new RenameFileEntryRequest { EntryId = body.EntryId, NewName = body.Name }, token);
                return Results.Json(new { ok = true }, Json);
            }));

        api.MapPost("/cloud/entry/move", async (HttpContext http, AuthGateway auth, CloudApi.CloudApiClient cloud, EntryMoveReq body) =>
            await Guarded(http, auth, async token =>
            {
                await cloud.MoveFileEntryAsync(new MoveFileEntryRequest { EntryId = body.EntryId, NewDirectoryId = body.Dir ?? "" }, token);
                return Results.Json(new { ok = true }, Json);
            }));

        api.MapPost("/cloud/entry/delete", async (HttpContext http, AuthGateway auth, CloudApi.CloudApiClient cloud, EntryIdReq body) =>
            await Guarded(http, auth, async token =>
            {
                await cloud.DeleteFileEntryAsync(new DeleteFileEntryRequest { EntryId = body.EntryId }, token);
                return Results.Json(new { ok = true }, Json);
            }));

        api.MapPost("/cloud/entries/delete", async (HttpContext http, AuthGateway auth, CloudApi.CloudApiClient cloud, EntryIdsReq body) =>
            await Guarded(http, auth, async token =>
            {
                var rawIds = body.EntryIds ?? Array.Empty<string>();
                var invalid = new List<string>();
                var ids = new List<string>();
                var seen = new HashSet<string>(StringComparer.OrdinalIgnoreCase);

                foreach (var raw in rawIds)
                {
                    if (!Guid.TryParse(raw, out var id))
                    {
                        invalid.Add(raw);
                        continue;
                    }

                    var normalized = id.ToString();
                    if (seen.Add(normalized))
                        ids.Add(normalized);
                }

                var deleted = 0;
                foreach (var chunk in ids.Chunk(100))
                {
                    var req = new DeleteFileEntriesRequest();
                    req.EntryIds.AddRange(chunk);
                    var resp = await cloud.DeleteFileEntriesAsync(req, token);
                    deleted += resp.DeletedCount;
                }

                var total = ids.Count + invalid.Count;
                return Results.Json(new
                {
                    total,
                    succeeded = deleted,
                    failed = total - deleted,
                    invalidIds = invalid.ToArray()
                }, Json);
            }));

        // Собрать выбранное / папку / альбом в ZIP. Архив кладётся в корзину (3 дня)
        // и возвращается временная ссылка на немедленное скачивание.
        api.MapPost("/cloud/archive", async (HttpContext http, AuthGateway auth, CloudApi.CloudApiClient cloud, ArchiveReq body) =>
            await Guarded(http, auth, async token =>
            {
                var req = new CreateArchiveRequest();
                if (body.EntryIds is { Length: > 0 })
                    req.EntryIds.AddRange(body.EntryIds);
                if (body.FileIds is { Length: > 0 })
                    req.FileIds.AddRange(body.FileIds);
                if (!string.IsNullOrWhiteSpace(body.DirectoryId))
                    req.DirectoryId = body.DirectoryId;
                if (!string.IsNullOrWhiteSpace(body.AlbumId))
                    req.AlbumId = body.AlbumId;
                if (!string.IsNullOrWhiteSpace(body.Name))
                    req.ArchiveName = body.Name;

                var resp = await cloud.CreateArchiveAsync(req, token);
                return Results.Json(new { url = resp.Url, fileName = resp.FileName, fileId = resp.FileId }, Json);
            }));

        // ───────────────────────── Корзина ─────────────────────────

        api.MapGet("/cloud/trash", async (HttpContext http, AuthGateway auth, CloudApi.CloudApiClient cloud,
            int? limit, string? cursorAt, string? cursorId) =>
            await Guarded(http, auth, async token =>
            {
                var req = new ListTrashRequest { Limit = limit is > 0 and <= 200 ? limit.Value : 60 };
                if (DateTimeOffset.TryParse(cursorAt, out var dt))
                    req.CursorDeletedAt = Timestamp.FromDateTimeOffset(dt.ToUniversalTime());
                if (!string.IsNullOrEmpty(cursorId))
                    req.CursorEntryId = cursorId;

                var resp = await cloud.ListTrashAsync(req, token);
                return Results.Json(new
                {
                    items = resp.Items.Select(CloudJson.Trash).ToArray(),
                    nextCursorAt = resp.NextCursorDeletedAt?.ToDateTimeOffset(),
                    nextCursorId = resp.NextCursorEntryId
                }, Json);
            }));

        api.MapPost("/cloud/trash/restore", async (HttpContext http, AuthGateway auth, CloudApi.CloudApiClient cloud, EntryIdReq body) =>
            await Guarded(http, auth, async token =>
            {
                await cloud.RestoreFromTrashAsync(new RestoreFromTrashRequest { EntryId = body.EntryId }, token);
                return Results.Json(new { ok = true }, Json);
            }));

        api.MapPost("/cloud/trash/restore-batch", async (HttpContext http, AuthGateway auth, CloudApi.CloudApiClient cloud, EntryIdsReq body) =>
            await Guarded(http, auth, async token =>
            {
                var result = await RunIdBatch(body.EntryIds, async entryId =>
                    await cloud.RestoreFromTrashAsync(new RestoreFromTrashRequest { EntryId = entryId }, token));
                return Results.Json(result, Json);
            }));

        api.MapPost("/cloud/trash/purge", async (HttpContext http, AuthGateway auth, CloudApi.CloudApiClient cloud, EntryIdReq body) =>
            await Guarded(http, auth, async token =>
            {
                await cloud.DeleteFromTrashAsync(new DeleteFromTrashRequest { EntryId = body.EntryId }, token);
                return Results.Json(new { ok = true }, Json);
            }));

        api.MapPost("/cloud/trash/purge-batch", async (HttpContext http, AuthGateway auth, CloudApi.CloudApiClient cloud, EntryIdsReq body) =>
            await Guarded(http, auth, async token =>
            {
                var result = await RunIdBatch(body.EntryIds, async entryId =>
                    await cloud.DeleteFromTrashAsync(new DeleteFromTrashRequest { EntryId = entryId }, token));
                return Results.Json(result, Json);
            }));

        api.MapPost("/cloud/trash/empty", async (HttpContext http, AuthGateway auth, CloudApi.CloudApiClient cloud) =>
            await Guarded(http, auth, async token =>
            {
                await cloud.EmptyTrashAsync(new EmptyTrashRequest(), token);
                return Results.Json(new { ok = true }, Json);
            }));

        // ───────────────────────── Галерея (фото / видео) ─────────────────────────

        api.MapGet("/cloud/media", async (HttpContext http, AuthGateway auth, CloudApi.CloudApiClient cloud,
            string? kind, int? limit, string? cursorAt, string? cursorId, string? sort, bool? desc, string? cursor) =>
            await Guarded(http, auth, async token =>
            {
                var req = new ListUserMediaRequest
                {
                    Kind = kind == "video" ? MediaKind.Video : MediaKind.Photo,
                    Limit = limit is > 0 and <= 200 ? limit.Value : 60,
                    Sort = CloudJson.ParseSort(sort),
                    SortDescending = desc == true,
                    Cursor = cursor ?? ""
                };
                if (DateTimeOffset.TryParse(cursorAt, out var dt))
                    req.CursorCreatedAt = Timestamp.FromDateTimeOffset(dt.ToUniversalTime());
                if (!string.IsNullOrEmpty(cursorId))
                    req.CursorFileId = cursorId;

                var resp = await cloud.ListUserMediaAsync(req, token, cancellationToken: http.RequestAborted);
                return Results.Json(new
                {
                    items = resp.Items.Where(i => i.File is not null).Select(CloudJson.MediaItem).ToArray(),
                    nextCursorAt = resp.NextCursorCreatedAt?.ToDateTimeOffset(),
                    nextCursorId = resp.NextCursorFileId,
                    nextCursor = resp.NextCursor
                }, Json);
            }));

        api.MapGet("/cloud/media/stats", async (HttpContext http, AuthGateway auth, CloudApi.CloudApiClient cloud,
            string? kind) =>
            await Guarded(http, auth, async token =>
            {
                var req = new GetUserMediaStatsRequest
                {
                    Kind = kind == "video" ? MediaKind.Video : MediaKind.Photo
                };
                var resp = await cloud.GetUserMediaStatsAsync(req, token);
                return Results.Json(new
                {
                    totalCount = resp.TotalCount,
                    totalSizeBytes = resp.TotalSizeBytes
                }, Json);
            }));

        api.MapPost("/cloud/media/delete", async (HttpContext http, AuthGateway auth, CloudApi.CloudApiClient cloud, FileIdReq body) =>
            await Guarded(http, auth, async token =>
            {
                await cloud.DeleteUserMediaAsync(new DeleteUserMediaRequest { FileId = body.FileId }, token);
                return Results.Json(new { ok = true }, Json);
            }));

        api.MapPost("/cloud/media/delete-batch", async (HttpContext http, AuthGateway auth, CloudApi.CloudApiClient cloud, FileIdsReq body) =>
            await Guarded(http, auth, async token =>
            {
                var result = await RunIdBatch(body.FileIds, async fileId =>
                    await cloud.DeleteUserMediaAsync(new DeleteUserMediaRequest { FileId = fileId }, token));
                return Results.Json(result, Json);
            }));

        // ───────────────────────── Музыка ─────────────────────────

        api.MapGet("/music/tracks", async (HttpContext http, AuthGateway auth, MusicApi.MusicApiClient music,
            string? q, int? limit, string? cursorAt, string? cursorId, string? sort, bool? desc, string? cursor) =>
            await Guarded(http, auth, async token =>
            {
                var req = new ListMusicTracksRequest
                {
                    Query = q ?? "",
                    Limit = limit is > 0 and <= 200 ? limit.Value : 60,
                    Sort = CloudJson.ParseSort(sort),
                    SortDescending = desc == true,
                    Cursor = cursor ?? ""
                };
                if (DateTimeOffset.TryParse(cursorAt, out var dt))
                    req.CursorCreatedAt = Timestamp.FromDateTimeOffset(dt.ToUniversalTime());
                if (!string.IsNullOrWhiteSpace(cursorId))
                    req.CursorFileId = cursorId;

                var resp = await music.ListTracksAsync(req, token);
                return Results.Json(new
                {
                    items = resp.Items.Select(i => MusicTrackJson(i, includeEntries: true)).ToArray(),
                    nextCursorAt = resp.NextCursorCreatedAt?.ToDateTimeOffset(),
                    nextCursorId = resp.NextCursorFileId,
                    nextCursor = resp.NextCursor
                }, Json);
            }));

        api.MapPost("/music/track/url", async (HttpContext http, AuthGateway auth, MusicApi.MusicApiClient music, FileIdReq body) =>
            await Guarded(http, auth, async token =>
            {
                var resp = await music.GetTrackDownloadUrlAsync(new GetTrackDownloadUrlRequest { FileId = body.FileId }, token);
                return Results.Json(new { url = resp.DownloadUrl }, Json);
            }));

        api.MapGet("/music/track/stream/{fileId}", async (HttpContext http, AuthGateway auth, MusicApi.MusicApiClient music,
            IHttpClientFactory httpFactory, IConfiguration config, string fileId) =>
            await Guarded(http, auth, async token =>
            {
                if (!Guid.TryParse(fileId, out _))
                    return Results.Json(new { error = "Некорректный id файла" }, Json, statusCode: 400);

                var resp = await music.GetTrackDownloadUrlAsync(new GetTrackDownloadUrlRequest { FileId = fileId }, token);
                if (!Uri.TryCreate(resp.DownloadUrl, UriKind.Absolute, out var uri)
                    || !uri.AbsolutePath.Contains("/download/", StringComparison.OrdinalIgnoreCase))
                    return Results.StatusCode(StatusCodes.Status502BadGateway);

                var tempId = uri.Segments[^1].Trim('/');
                if (!Guid.TryParse(tempId, out _))
                    return Results.StatusCode(StatusCodes.Status502BadGateway);

                var http1Base = config["FilesService:Http1Base"];
                var fetchUrl = string.IsNullOrEmpty(http1Base) ? resp.DownloadUrl : $"{http1Base}/download/{tempId}";

                var client = httpFactory.CreateClient("files-upload");
                using var request = new HttpRequestMessage(HttpMethod.Get, fetchUrl);
                if (http.Request.Headers.TryGetValue("Range", out var range))
                    request.Headers.TryAddWithoutValidation("Range", range.ToArray());

                using var upstream = await client.SendAsync(request, HttpCompletionOption.ResponseHeadersRead, http.RequestAborted);
                if (!upstream.IsSuccessStatusCode)
                    return Results.StatusCode((int)upstream.StatusCode);

                http.Response.StatusCode = (int)upstream.StatusCode;
                http.Response.ContentType = upstream.Content.Headers.ContentType?.ToString() ?? "audio/mpeg";
                http.Response.Headers.CacheControl = "private, max-age=300";
                http.Response.Headers["Accept-Ranges"] = upstream.Headers.AcceptRanges.Any()
                    ? string.Join(", ", upstream.Headers.AcceptRanges)
                    : "bytes";

                if (upstream.Content.Headers.ContentRange is not null)
                    http.Response.Headers["Content-Range"] = upstream.Content.Headers.ContentRange.ToString();
                if (upstream.Content.Headers.ContentLength is long length)
                    http.Response.ContentLength = length;

                await upstream.Content.CopyToAsync(http.Response.Body, http.RequestAborted);
                return Results.Empty;
            }));

        api.MapGet("/music/playlists", async (HttpContext http, AuthGateway auth, MusicApi.MusicApiClient music,
            int? limit, string? cursorAt, string? cursorId) =>
            await Guarded(http, auth, async token =>
            {
                var req = new ListMusicPlaylistsRequest { Limit = limit is > 0 and <= 200 ? limit.Value : 60 };
                if (DateTimeOffset.TryParse(cursorAt, out var dt))
                    req.CursorUpdatedAt = Timestamp.FromDateTimeOffset(dt.ToUniversalTime());
                if (!string.IsNullOrWhiteSpace(cursorId))
                    req.CursorPlaylistId = cursorId;
                var resp = await music.ListPlaylistsAsync(req, token);
                return Results.Json(new
                {
                    items = resp.Items.Select(MusicPlaylistJson).ToArray(),
                    nextCursorAt = resp.NextCursorUpdatedAt?.ToDateTimeOffset(),
                    nextCursorId = resp.NextCursorPlaylistId
                }, Json);
            }));

        api.MapPost("/music/playlists", async (HttpContext http, AuthGateway auth, MusicApi.MusicApiClient music, MusicPlaylistCreate body) =>
            await Guarded(http, auth, async token =>
            {
                var resp = await music.CreatePlaylistAsync(new CreateMusicPlaylistRequest { Name = body.Name, Description = body.Description ?? "" }, token);
                return Results.Json(MusicPlaylistJson(resp), Json);
            }));

        api.MapPost("/music/playlists/update", async (HttpContext http, AuthGateway auth, MusicApi.MusicApiClient music, MusicPlaylistUpdate body) =>
            await Guarded(http, auth, async token =>
            {
                var req = new UpdateMusicPlaylistRequest { PlaylistId = body.PlaylistId };
                if (body.Name is not null) req.Name = body.Name;
                if (body.Description is not null) req.Description = body.Description;
                if (body.CoverFileId is not null) req.CoverFileId = body.CoverFileId;
                var resp = await music.UpdatePlaylistAsync(req, token);
                return Results.Json(MusicPlaylistJson(resp), Json);
            }));

        api.MapPost("/music/playlists/delete", async (HttpContext http, AuthGateway auth, MusicApi.MusicApiClient music, MusicPlaylistIdReq body) =>
            await Guarded(http, auth, async token =>
            {
                await music.DeletePlaylistAsync(new DeleteMusicPlaylistRequest { PlaylistId = body.PlaylistId }, token);
                return Results.Json(new { ok = true }, Json);
            }));

        api.MapGet("/music/playlists/tracks", async (HttpContext http, AuthGateway auth, MusicApi.MusicApiClient music, string playlistId) =>
            await Guarded(http, auth, async token =>
            {
                var resp = await music.ListPlaylistTracksAsync(new ListMusicPlaylistTracksRequest { PlaylistId = playlistId }, token);
                return Results.Json(new
                {
                    playlist = MusicPlaylistJson(resp.Playlist),
                    items = resp.Items.Select(i => new
                    {
                        track = MusicTrackJson(i.Track, resp.Playlist.CanReorder),
                        position = i.Position,
                        addedAt = i.AddedAt?.ToDateTimeOffset()
                    }).ToArray()
                }, Json);
            }));

        api.MapPost("/music/playlists/tracks/add", async (HttpContext http, AuthGateway auth, MusicApi.MusicApiClient music, MusicPlaylistItemsReq body) =>
            await Guarded(http, auth, async token =>
            {
                var req = new AddMusicPlaylistTracksRequest { PlaylistId = body.PlaylistId };
                req.FileIds.AddRange(body.FileIds ?? Array.Empty<string>());
                await music.AddPlaylistTracksAsync(req, token);
                return Results.Json(new { ok = true }, Json);
            }));

        api.MapPost("/music/playlists/tracks/remove", async (HttpContext http, AuthGateway auth, MusicApi.MusicApiClient music, MusicPlaylistItemsReq body) =>
            await Guarded(http, auth, async token =>
            {
                var req = new RemoveMusicPlaylistTracksRequest { PlaylistId = body.PlaylistId };
                req.FileIds.AddRange(body.FileIds ?? Array.Empty<string>());
                await music.RemovePlaylistTracksAsync(req, token);
                return Results.Json(new { ok = true }, Json);
            }));

        api.MapPost("/music/playlists/tracks/reorder", async (HttpContext http, AuthGateway auth, MusicApi.MusicApiClient music, MusicPlaylistItemsReq body) =>
            await Guarded(http, auth, async token =>
            {
                var req = new ReorderMusicPlaylistTracksRequest { PlaylistId = body.PlaylistId };
                req.FileIds.AddRange(body.FileIds ?? Array.Empty<string>());
                await music.ReorderPlaylistTracksAsync(req, token);
                return Results.Json(new { ok = true }, Json);
            }));

        api.MapGet("/music/playlist-shares", async (HttpContext http, AuthGateway auth, MusicApi.MusicApiClient music,
            int? limit, string? cursorAt, string? cursorId) =>
            await Guarded(http, auth, async token =>
            {
                var req = new ListMyMusicPlaylistSharesRequest { Limit = limit is > 0 and <= 200 ? limit.Value : 60 };
                if (DateTimeOffset.TryParse(cursorAt, out var dt))
                    req.CursorCreatedAt = Timestamp.FromDateTimeOffset(dt.ToUniversalTime());
                if (!string.IsNullOrEmpty(cursorId))
                    req.CursorShareId = cursorId;

                var resp = await music.ListMyPlaylistSharesAsync(req, token);
                return Results.Json(new
                {
                    items = resp.Shares.Select(s => MusicPlaylistShareJson(http, s)).ToArray(),
                    nextCursorAt = resp.NextCursorCreatedAt?.ToDateTimeOffset(),
                    nextCursorId = resp.NextCursorShareId
                }, Json);
            }));

        api.MapPost("/music/playlist-shares", async (HttpContext http, AuthGateway auth, MusicApi.MusicApiClient music, MusicPlaylistShareCreate body) =>
            await Guarded(http, auth, async token =>
            {
                var info = await music.CreatePlaylistShareAsync(
                    new CreateMusicPlaylistShareRequest
                    {
                        PlaylistId = body.PlaylistId,
                        Name = body.Name ?? "",
                        ExpiresAt = ExpiryTimestamp(body.ExpiresAt),
                        ReplaceExpiry = true
                    }, token);
                return Results.Json(MusicPlaylistShareJson(http, info), Json);
            }));

        api.MapPost("/music/playlist-shares/revoke", async (HttpContext http, AuthGateway auth, MusicApi.MusicApiClient music, MusicPlaylistShareIdReq body) =>
            await Guarded(http, auth, async token =>
            {
                await music.RevokePlaylistShareAsync(new RevokeMusicPlaylistShareRequest { ShareId = body.ShareId }, token);
                return Results.Json(new { ok = true }, Json);
            }));

        api.MapPost("/music/shared/grant", async (HttpContext http, AuthGateway auth, MusicApi.MusicApiClient music, MusicPlaylistUserGrant body) =>
            await Guarded(http, auth, async token =>
            {
                await music.SharePlaylistWithUserAsync(new ShareMusicPlaylistWithUserRequest
                {
                    PlaylistId = body.PlaylistId,
                    RecipientUserId = body.RecipientUserId
                }, token);
                return Results.Json(new { ok = true }, Json);
            }));

        api.MapPost("/music/shared/revoke-grant", async (HttpContext http, AuthGateway auth, MusicApi.MusicApiClient music, MusicPlaylistGrantIdReq body) =>
            await Guarded(http, auth, async token =>
            {
                await music.RevokePlaylistUserShareAsync(new RevokeMusicPlaylistUserShareRequest { GrantId = body.GrantId }, token);
                return Results.Json(new { ok = true }, Json);
            }));

        api.MapGet("/music/shared/outgoing", async (HttpContext http, AuthGateway auth, MusicApi.MusicApiClient music,
            UsersApi.UsersApiClient users, string playlistId) =>
            await Guarded(http, auth, async token =>
            {
                var resp = await music.ListMyOutgoingPlaylistSharesAsync(
                    new ListMyOutgoingMusicPlaylistSharesRequest { PlaylistId = playlistId }, token);
                var byId = await ResolveUsers(users, token, resp.Items.Select(i => i.RecipientUserId));
                return Results.Json(new
                {
                    items = resp.Items.Select(i => new
                    {
                        grantId = i.GrantId,
                        playlistId = i.PlaylistId,
                        name = i.Name,
                        recipientUserId = i.RecipientUserId,
                        sharedAt = i.SharedAt?.ToDateTimeOffset(),
                        user = byId.TryGetValue(i.RecipientUserId, out var u) ? UserJson(u) : MinimalUserJson(i.RecipientUserId)
                    }).ToArray()
                }, Json);
            }));

        api.MapGet("/music/shared/with-me", async (HttpContext http, AuthGateway auth, MusicApi.MusicApiClient music) =>
            await Guarded(http, auth, async token =>
            {
                var resp = await music.ListSharedPlaylistsWithMeAsync(new ListSharedMusicPlaylistsWithMeRequest(), token);
                return Results.Json(new
                {
                    items = resp.Items.Select(i => new
                    {
                        grantId = i.GrantId,
                        playlist = MusicPlaylistJson(i.Playlist),
                        ownerUserId = i.OwnerUserId,
                        sharedAt = i.SharedAt?.ToDateTimeOffset()
                    }).ToArray()
                }, Json);
            }));

        // «Воспоминания — В этот день»: фото/видео за сегодняшнюю дату прошлых лет, по группам-годам.
        api.MapGet("/cloud/memories", async (HttpContext http, AuthGateway auth, CloudApi.CloudApiClient cloud,
            int? month, int? day, int? perYear) =>
            await Guarded(http, auth, async token =>
            {
                var req = new GetMemoriesRequest
                {
                    Month = month is >= 1 and <= 12 ? month.Value : 0,
                    Day = day is >= 1 and <= 31 ? day.Value : 0,
                    PerYearLimit = perYear is > 0 ? perYear.Value : 0
                };
                var resp = await cloud.GetMemoriesAsync(req, token);
                return Results.Json(new { groups = resp.Groups.Select(CloudJson.MemoryGroup).ToArray() }, Json);
            }));

        // Заменить превью видео загруженной картинкой-кадром (sourceImageFileId — уже загруженный файл).
        api.MapPost("/cloud/video/thumbnail", async (HttpContext http, AuthGateway auth, CloudApi.CloudApiClient cloud, VideoThumbReq body) =>
            await Guarded(http, auth, async token =>
            {
                await cloud.SetVideoThumbnailAsync(
                    new SetVideoThumbnailRequest { VideoFileId = body.VideoFileId, SourceImageFileId = body.ImageFileId }, token);
                return Results.Json(new { ok = true }, Json);
            }));

        // ───────────────────────── Избранное ─────────────────────────

        api.MapGet("/cloud/favorites", async (HttpContext http, AuthGateway auth, CloudApi.CloudApiClient cloud,
            int? limit, string? cursorAt, string? cursorId) =>
            await Guarded(http, auth, async token =>
            {
                var req = new ListFavoritesRequest { Limit = limit is > 0 and <= 200 ? limit.Value : 60 };
                if (DateTimeOffset.TryParse(cursorAt, out var dt))
                    req.CursorFavoritedAt = Timestamp.FromDateTimeOffset(dt.ToUniversalTime());
                if (!string.IsNullOrEmpty(cursorId))
                    req.CursorFileId = cursorId;

                var resp = await cloud.ListFavoritesAsync(req, token);
                return Results.Json(new
                {
                    items = resp.Items.Where(i => i.File is not null).Select(i => CloudJson.Media(i.File)).ToArray(),
                    nextCursorAt = resp.NextCursorFavoritedAt?.ToDateTimeOffset(),
                    nextCursorId = resp.NextCursorFileId
                }, Json);
            }));

        api.MapPost("/cloud/favorites/add", async (HttpContext http, AuthGateway auth, CloudApi.CloudApiClient cloud, FileIdReq body) =>
            await Guarded(http, auth, async token =>
            {
                await cloud.AddFavoriteAsync(new AddFavoriteRequest { FileId = body.FileId }, token);
                return Results.Json(new { ok = true }, Json);
            }));

        api.MapPost("/cloud/favorites/remove", async (HttpContext http, AuthGateway auth, CloudApi.CloudApiClient cloud, FileIdReq body) =>
            await Guarded(http, auth, async token =>
            {
                await cloud.RemoveFavoriteAsync(new RemoveFavoriteRequest { FileId = body.FileId }, token);
                return Results.Json(new { ok = true }, Json);
            }));

        // ───────────────────────── Публичные ссылки ─────────────────────────

        api.MapGet("/shares", async (HttpContext http, AuthGateway auth, CloudApi.CloudApiClient cloud,
            int? limit, string? cursorAt, string? cursorId) =>
            await Guarded(http, auth, async token =>
            {
                var req = new ListMySharesRequest { Limit = limit is > 0 and <= 200 ? limit.Value : 60 };
                if (DateTimeOffset.TryParse(cursorAt, out var dt))
                    req.CursorCreatedAt = Timestamp.FromDateTimeOffset(dt.ToUniversalTime());
                if (!string.IsNullOrEmpty(cursorId))
                    req.CursorShareId = cursorId;

                var resp = await cloud.ListMySharesAsync(req, token);
                return Results.Json(new
                {
                    items = resp.Shares.Select(s => ShareJson(http, s)).ToArray(),
                    nextCursorAt = resp.NextCursorCreatedAt?.ToDateTimeOffset(),
                    nextCursorId = resp.NextCursorShareId
                }, Json);
            }));

        api.MapPost("/shares", async (HttpContext http, AuthGateway auth, CloudApi.CloudApiClient cloud, ShareCreateReq body) =>
            await Guarded(http, auth, async token =>
            {
                var info = await cloud.CreateShareAsync(
                    new CreateShareRequest { FileId = body.FileId, Name = body.Name ?? "", ExpiresAt = ExpiryTimestamp(body.ExpiresAt) }, token);
                return Results.Json(ShareJson(http, info), Json);
            }));

        api.MapPost("/shares/revoke", async (HttpContext http, AuthGateway auth, CloudApi.CloudApiClient cloud, ShareIdReq body) =>
            await Guarded(http, auth, async token =>
            {
                await cloud.RevokeShareAsync(new RevokeShareRequest { ShareId = body.ShareId }, token);
                return Results.Json(new { ok = true }, Json);
            }));

        // ───────────────────────── Публичные папки (динамическая страница /f/{token}) ─────────────────────────

        api.MapGet("/folder-shares", async (HttpContext http, AuthGateway auth, CloudApi.CloudApiClient cloud,
            int? limit, string? cursorAt, string? cursorId) =>
            await Guarded(http, auth, async token =>
            {
                var req = new ListMyFolderSharesRequest { Limit = limit is > 0 and <= 200 ? limit.Value : 60 };
                if (DateTimeOffset.TryParse(cursorAt, out var dt))
                    req.CursorCreatedAt = Timestamp.FromDateTimeOffset(dt.ToUniversalTime());
                if (!string.IsNullOrEmpty(cursorId))
                    req.CursorFolderShareId = cursorId;

                var resp = await cloud.ListMyFolderSharesAsync(req, token);
                return Results.Json(new
                {
                    items = resp.Shares.Select(s => FolderShareJson(http, s)).ToArray(),
                    nextCursorAt = resp.NextCursorCreatedAt?.ToDateTimeOffset(),
                    nextCursorId = resp.NextCursorFolderShareId
                }, Json);
            }));

        api.MapPost("/folder-shares", async (HttpContext http, AuthGateway auth, CloudApi.CloudApiClient cloud, FolderShareCreateReq body) =>
            await Guarded(http, auth, async token =>
            {
                var info = await cloud.CreateFolderShareAsync(
                    new CreateFolderShareRequest
                    {
                        DirectoryId = body.DirectoryId,
                        Name = body.Name ?? "",
                        ExpiresAt = ExpiryTimestamp(body.ExpiresAt),
                        ReplaceExpiry = true
                    }, token);
                return Results.Json(FolderShareJson(http, info), Json);
            }));

        api.MapPost("/folder-shares/revoke", async (HttpContext http, AuthGateway auth, CloudApi.CloudApiClient cloud, FolderShareIdReq body) =>
            await Guarded(http, auth, async token =>
            {
                await cloud.RevokeFolderShareAsync(new RevokeFolderShareRequest { FolderShareId = body.FolderShareId }, token);
                return Results.Json(new { ok = true }, Json);
            }));

        // ───────────────────────── Публичные альбомы (динамическая страница /al/{token}) ─────────────────────────

        api.MapGet("/album-shares", async (HttpContext http, AuthGateway auth, CloudApi.CloudApiClient cloud,
            int? limit, string? cursorAt, string? cursorId) =>
            await Guarded(http, auth, async token =>
            {
                var req = new ListMyAlbumSharesRequest { Limit = limit is > 0 and <= 200 ? limit.Value : 60 };
                if (DateTimeOffset.TryParse(cursorAt, out var dt))
                    req.CursorCreatedAt = Timestamp.FromDateTimeOffset(dt.ToUniversalTime());
                if (!string.IsNullOrEmpty(cursorId))
                    req.CursorAlbumShareId = cursorId;

                var resp = await cloud.ListMyAlbumSharesAsync(req, token);
                return Results.Json(new
                {
                    items = resp.Shares.Select(s => AlbumShareJson(http, s)).ToArray(),
                    nextCursorAt = resp.NextCursorCreatedAt?.ToDateTimeOffset(),
                    nextCursorId = resp.NextCursorAlbumShareId
                }, Json);
            }));

        api.MapPost("/album-shares", async (HttpContext http, AuthGateway auth, CloudApi.CloudApiClient cloud, AlbumShareCreateReq body) =>
            await Guarded(http, auth, async token =>
            {
                var info = await cloud.CreateAlbumShareAsync(
                    new CreateAlbumShareRequest
                    {
                        AlbumId = body.AlbumId,
                        Name = body.Name ?? "",
                        ExpiresAt = ExpiryTimestamp(body.ExpiresAt),
                        ReplaceExpiry = true
                    }, token);
                return Results.Json(AlbumShareJson(http, info), Json);
            }));

        api.MapPost("/album-shares/revoke", async (HttpContext http, AuthGateway auth, CloudApi.CloudApiClient cloud, AlbumShareIdReq body) =>
            await Guarded(http, auth, async token =>
            {
                await cloud.RevokeAlbumShareAsync(new RevokeAlbumShareRequest { AlbumShareId = body.AlbumShareId }, token);
                return Results.Json(new { ok = true }, Json);
            }));

        // ───────────────────────── Шаринг между пользователями ─────────────────────────

        // Поиск получателей (юзернейм/имя, минимум 2 символа).
        api.MapGet("/shared/users/search", async (HttpContext http, AuthGateway auth, UsersApi.UsersApiClient users, string? q, int? limit) =>
            await Guarded(http, auth, async token =>
            {
                var query = (q ?? "").Trim();
                if (query.Length < 2)
                    return Results.Json(new { users = Array.Empty<object>() }, Json);

                var resp = await users.SearchUsersAsync(
                    new SearchUsersRequest { Query = query, Limit = limit is > 0 and <= 50 ? limit.Value : 20 }, token);
                return Results.Json(new { users = resp.Users.Select(UserJson).ToArray() }, Json);
            }));

        // Поделиться файлом с пользователем.
        api.MapPost("/shared/grant", async (HttpContext http, AuthGateway auth, CloudApi.CloudApiClient cloud, GrantReq body) =>
            await Guarded(http, auth, async token =>
            {
                await cloud.ShareFileWithUserAsync(
                    new ShareFileWithUserRequest { FileId = body.FileId, RecipientUserId = body.RecipientUserId }, token);
                return Results.Json(new { ok = true }, Json);
            }));

        // Отозвать грант доступа.
        api.MapPost("/shared/revoke-grant", async (HttpContext http, AuthGateway auth, CloudApi.CloudApiClient cloud, GrantIdReq body) =>
            await Guarded(http, auth, async token =>
            {
                await cloud.RevokeUserShareAsync(new RevokeUserShareRequest { GrantId = body.GrantId }, token);
                return Results.Json(new { ok = true }, Json);
            }));

        // С кем поделён файл (управление).
        api.MapGet("/shared/outgoing", async (HttpContext http, AuthGateway auth, CloudApi.CloudApiClient cloud,
            UsersApi.UsersApiClient users, string fileId) =>
            await Guarded(http, auth, async token =>
            {
                var resp = await cloud.ListMyOutgoingSharesAsync(new ListMyOutgoingSharesRequest { FileId = fileId }, token);
                var byId = await ResolveUsers(users, token, resp.Items.Select(i => i.RecipientUserId));
                return Results.Json(new
                {
                    items = resp.Items.Select(i => new
                    {
                        grantId = i.GrantId,
                        sharedAt = i.SharedAt?.ToDateTimeOffset(),
                        user = byId.TryGetValue(i.RecipientUserId, out var u) ? UserJson(u) : MinimalUserJson(i.RecipientUserId)
                    }).ToArray()
                }, Json);
            }));

        // Я поделился: все мои исходящие гранты (файлы + кому), от новых к старым.
        api.MapGet("/shared/i-shared", async (HttpContext http, AuthGateway auth, CloudApi.CloudApiClient cloud,
            UsersApi.UsersApiClient users, int? limit, string? cursorAt, string? cursorId) =>
            await Guarded(http, auth, async token =>
            {
                var req = new ListMyOutgoingSharesAllRequest { Limit = limit is > 0 and <= 200 ? limit.Value : 60 };
                if (DateTimeOffset.TryParse(cursorAt, out var dt))
                    req.CursorSharedAt = Timestamp.FromDateTimeOffset(dt.ToUniversalTime());
                if (!string.IsNullOrEmpty(cursorId))
                    req.CursorGrantId = cursorId;

                var resp = await cloud.ListMyOutgoingSharesAllAsync(req, token);
                var byId = await ResolveUsers(users, token, resp.Items.Select(i => i.RecipientUserId));
                return Results.Json(new
                {
                    items = resp.Items.Select(i => new
                    {
                        grantId = i.GrantId,
                        file = CloudJson.Media(i.File),
                        sharedAt = i.SharedAt?.ToDateTimeOffset(),
                        recipient = byId.TryGetValue(i.RecipientUserId, out var u) ? UserJson(u) : MinimalUserJson(i.RecipientUserId)
                    }).ToArray(),
                    nextCursorAt = resp.NextCursorSharedAt?.ToDateTimeOffset(),
                    nextCursorId = resp.NextCursorGrantId
                }, Json);
            }));

        // Доступные мне файлы (раздел «мне доступны»).
        api.MapGet("/shared/with-me", async (HttpContext http, AuthGateway auth, CloudApi.CloudApiClient cloud,
            UsersApi.UsersApiClient users, int? limit, string? cursorAt, string? cursorId) =>
            await Guarded(http, auth, async token =>
            {
                var req = new ListSharedWithMeRequest { Limit = limit is > 0 and <= 200 ? limit.Value : 60 };
                if (DateTimeOffset.TryParse(cursorAt, out var dt))
                    req.CursorSharedAt = Timestamp.FromDateTimeOffset(dt.ToUniversalTime());
                if (!string.IsNullOrEmpty(cursorId))
                    req.CursorGrantId = cursorId;

                var resp = await cloud.ListSharedWithMeAsync(req, token);
                var byId = await ResolveUsers(users, token, resp.Items.Select(i => i.OwnerUserId));
                return Results.Json(new
                {
                    items = resp.Items.Select(i => new
                    {
                        grantId = i.GrantId,
                        file = CloudJson.Media(i.File),
                        sharedAt = i.SharedAt?.ToDateTimeOffset(),
                        owner = byId.TryGetValue(i.OwnerUserId, out var u) ? UserJson(u) : MinimalUserJson(i.OwnerUserId)
                    }).ToArray(),
                    nextCursorAt = resp.NextCursorSharedAt?.ToDateTimeOffset(),
                    nextCursorId = resp.NextCursorGrantId
                }, Json);
            }));

        // Временная ссылка на скачивание доступного мне файла (grant-проверка на сервере).
        api.MapPost("/shared/download", async (HttpContext http, AuthGateway auth, CloudApi.CloudApiClient cloud, FileIdReq body) =>
            await Guarded(http, auth, async token =>
            {
                var resp = await cloud.GetSharedFileDownloadUrlAsync(new GetSharedFileDownloadUrlRequest { FileId = body.FileId }, token);
                return Results.Json(new
                {
                    downloadUrl = resp.DownloadUrl,
                    videoQualities = resp.VideoQualities.Select(q => new
                    {
                        height = q.Height,
                        width = q.Width,
                        fileSize = q.FileSize,
                        isOriginal = q.IsOriginal,
                        url = q.Url
                    }).ToArray()
                }, Json);
            }));

        // ───────────────────────── Шаринг папок между пользователями ─────────────────────────

        // Поделиться папкой с пользователем.
        api.MapPost("/shared/grant-folder", async (HttpContext http, AuthGateway auth, CloudApi.CloudApiClient cloud, GrantFolderReq body) =>
            await Guarded(http, auth, async token =>
            {
                await cloud.ShareFolderWithUserAsync(
                    new ShareFolderWithUserRequest { DirectoryId = body.DirectoryId, RecipientUserId = body.RecipientUserId }, token);
                return Results.Json(new { ok = true }, Json);
            }));

        // Отозвать грант доступа к папке.
        api.MapPost("/shared/revoke-folder-grant", async (HttpContext http, AuthGateway auth, CloudApi.CloudApiClient cloud, GrantIdReq body) =>
            await Guarded(http, auth, async token =>
            {
                await cloud.RevokeFolderUserShareAsync(new RevokeFolderUserShareRequest { GrantId = body.GrantId }, token);
                return Results.Json(new { ok = true }, Json);
            }));

        // Я поделился (папки): какие папки и кому я отдал.
        api.MapGet("/shared/i-shared-folders", async (HttpContext http, AuthGateway auth, CloudApi.CloudApiClient cloud,
            UsersApi.UsersApiClient users) =>
            await Guarded(http, auth, async token =>
            {
                var resp = await cloud.ListMyOutgoingFolderSharesAsync(new ListMyOutgoingFolderSharesRequest(), token);
                var byId = await ResolveUsers(users, token, resp.Items.Select(i => i.RecipientUserId));
                return Results.Json(new
                {
                    items = resp.Items.Select(i => new
                    {
                        grantId = i.GrantId,
                        directoryId = i.DirectoryId,
                        name = i.Name,
                        sharedAt = i.SharedAt?.ToDateTimeOffset(),
                        recipient = byId.TryGetValue(i.RecipientUserId, out var u) ? UserJson(u) : MinimalUserJson(i.RecipientUserId)
                    }).ToArray()
                }, Json);
            }));

        // Мне доступны (папки): какие папки расшарили мне.
        api.MapGet("/shared/folders-with-me", async (HttpContext http, AuthGateway auth, CloudApi.CloudApiClient cloud,
            UsersApi.UsersApiClient users) =>
            await Guarded(http, auth, async token =>
            {
                var resp = await cloud.ListSharedFoldersWithMeAsync(new ListSharedFoldersWithMeRequest(), token);
                var byId = await ResolveUsers(users, token, resp.Items.Select(i => i.OwnerUserId));
                return Results.Json(new
                {
                    items = resp.Items.Select(i => new
                    {
                        grantId = i.GrantId,
                        directoryId = i.DirectoryId,
                        name = i.Name,
                        sharedAt = i.SharedAt?.ToDateTimeOffset(),
                        owner = byId.TryGetValue(i.OwnerUserId, out var u) ? UserJson(u) : MinimalUserJson(i.OwnerUserId)
                    }).ToArray()
                }, Json);
            }));

        // Листинг доступной мне папки (навигация по поддереву; проверка гранта на сервере).
        api.MapGet("/shared/dir", async (HttpContext http, AuthGateway auth, CloudApi.CloudApiClient cloud, string dir) =>
            await Guarded(http, auth, async token =>
            {
                var resp = await cloud.ListSharedDirectoryAsync(new ListSharedDirectoryRequest { DirectoryId = dir }, token);
                if (!resp.Found)
                    return Results.Json(new { found = false }, Json, statusCode: 404);

                return Results.Json(new
                {
                    found = true,
                    directoryId = resp.DirectoryId,
                    name = resp.Name,
                    subdirs = resp.Subdirs.Select(d => new { id = d.Id, name = d.Name }).ToArray(),
                    files = resp.Files.Select(f => new
                    {
                        fileId = f.FileId,
                        name = f.Name,
                        mediaKind = f.MediaKind.ToString().ToLowerInvariant(),
                        downloadUrl = f.DownloadUrl,
                        previewUrl = f.PreviewUrl,
                        fileSize = f.FileSize,
                        imageWidth = f.ImageWidth,
                        imageHeight = f.ImageHeight,
                        videoQualities = f.VideoQualities.Select(q => new
                        {
                            height = q.Height,
                            width = q.Width,
                            fileSize = q.FileSize,
                            isOriginal = q.IsOriginal,
                            url = q.Url
                        }).ToArray()
                    }).ToArray()
                }, Json);
            }));

        // ───────────────────────── Альбомы ─────────────────────────

        api.MapGet("/albums", async (HttpContext http, AuthGateway auth, AlbumApi.AlbumApiClient albums,
            int? limit, string? cursorAt, string? cursorId) =>
            await Guarded(http, auth, async token =>
            {
                var req = new ListAlbumsRequest { Limit = limit is > 0 and <= 200 ? limit.Value : 60 };
                if (DateTimeOffset.TryParse(cursorAt, out var dt))
                    req.CursorUpdatedAt = Timestamp.FromDateTimeOffset(dt.ToUniversalTime());
                if (!string.IsNullOrEmpty(cursorId))
                    req.CursorAlbumId = cursorId;

                var resp = await albums.ListAlbumsAsync(req, token);
                return Results.Json(new
                {
                    albums = resp.Albums.Select(CloudJson.Album).ToArray(),
                    nextCursorAt = resp.NextCursorUpdatedAt?.ToDateTimeOffset(),
                    nextCursorId = resp.NextCursorAlbumId
                }, Json);
            }));

        api.MapGet("/albums/items", async (HttpContext http, AuthGateway auth, AlbumApi.AlbumApiClient albums,
            string album, string? kind, int? limit, string? cursorAt, string? cursorId) =>
            await Guarded(http, auth, async token =>
            {
                var req = new ListAlbumItemsRequest
                {
                    AlbumId = album,
                    Limit = limit is > 0 and <= 200 ? limit.Value : 100
                };
                if (kind == "photo") req.KindFilter = MediaKind.Photo;
                else if (kind == "video") req.KindFilter = MediaKind.Video;
                if (DateTimeOffset.TryParse(cursorAt, out var dt))
                    req.CursorAddedAt = Timestamp.FromDateTimeOffset(dt.ToUniversalTime());
                if (!string.IsNullOrEmpty(cursorId))
                    req.CursorFileId = cursorId;

                var resp = await albums.ListAlbumItemsAsync(req, token);
                return Results.Json(new
                {
                    items = resp.Items.Where(i => i.File is not null).Select(i => CloudJson.Media(i.File)).ToArray(),
                    nextCursorAt = resp.NextCursorAddedAt?.ToDateTimeOffset(),
                    nextCursorId = resp.NextCursorFileId
                }, Json);
            }));

        api.MapPost("/albums", async (HttpContext http, AuthGateway auth, AlbumApi.AlbumApiClient albums, AlbumCreate body) =>
            await Guarded(http, auth, async token =>
            {
                var info = await albums.CreateAlbumAsync(
                    new CreateAlbumRequest { Name = body.Name, Description = body.Description ?? "" }, token);
                return Results.Json(CloudJson.Album(info), Json);
            }));

        api.MapPost("/albums/update", async (HttpContext http, AuthGateway auth, AlbumApi.AlbumApiClient albums, AlbumUpdate body) =>
            await Guarded(http, auth, async token =>
            {
                var req = new UpdateAlbumRequest { AlbumId = body.Album };
                if (body.Name is not null) req.Name = body.Name;
                if (body.Description is not null) req.Description = body.Description;
                if (body.CoverFileId is not null) req.CoverFileId = body.CoverFileId;
                var info = await albums.UpdateAlbumAsync(req, token);
                return Results.Json(CloudJson.Album(info), Json);
            }));

        api.MapPost("/albums/delete", async (HttpContext http, AuthGateway auth, AlbumApi.AlbumApiClient albums, AlbumIdReq body) =>
            await Guarded(http, auth, async token =>
            {
                await albums.DeleteAlbumAsync(new DeleteAlbumRequest { AlbumId = body.Album }, token);
                return Results.Json(new { ok = true }, Json);
            }));

        api.MapPost("/albums/items/add", async (HttpContext http, AuthGateway auth, AlbumApi.AlbumApiClient albums, AlbumItems body) =>
            await Guarded(http, auth, async token =>
            {
                var req = new AddItemsToAlbumRequest { AlbumId = body.Album };
                req.FileIds.AddRange(body.FileIds ?? []);
                await albums.AddItemsToAlbumAsync(req, token);
                return Results.Json(new { ok = true }, Json);
            }));

        api.MapPost("/albums/items/remove", async (HttpContext http, AuthGateway auth, AlbumApi.AlbumApiClient albums, AlbumItems body) =>
            await Guarded(http, auth, async token =>
            {
                var req = new RemoveItemsFromAlbumRequest { AlbumId = body.Album };
                req.FileIds.AddRange(body.FileIds ?? []);
                await albums.RemoveItemsFromAlbumAsync(req, token);
                return Results.Json(new { ok = true }, Json);
            }));

        // ───────────────────────── Умные (динамические) папки ─────────────────────────

        api.MapGet("/dynamic-folders", async (HttpContext http, AuthGateway auth, DynamicFolderApi.DynamicFolderApiClient folders) =>
            await Guarded(http, auth, async token =>
            {
                var resp = await folders.ListDynamicFoldersAsync(new ListDynamicFoldersRequest(), token);
                return Results.Json(new { folders = resp.Folders.Select(CloudJson.DynamicFolder).ToArray() }, Json);
            }));

        api.MapGet("/dynamic-folders/items", async (HttpContext http, AuthGateway auth, DynamicFolderApi.DynamicFolderApiClient folders,
            string folder, string? kind, int? limit, string? cursorAt, string? cursorId) =>
            await Guarded(http, auth, async token =>
            {
                var req = new ListDynamicFolderItemsRequest
                {
                    FolderId = folder,
                    Limit = limit is > 0 and <= 200 ? limit.Value : 100
                };
                if (kind == "photo") req.KindFilter = MediaKind.Photo;
                else if (kind == "video") req.KindFilter = MediaKind.Video;
                if (DateTimeOffset.TryParse(cursorAt, out var dt))
                    req.CursorCreatedAt = Timestamp.FromDateTimeOffset(dt.ToUniversalTime());
                if (!string.IsNullOrEmpty(cursorId))
                    req.CursorFileId = cursorId;

                var resp = await folders.ListDynamicFolderItemsAsync(req, token);
                return Results.Json(new
                {
                    items = resp.Items.Select(CloudJson.MediaItem).ToArray(),
                    nextCursorAt = resp.NextCursorCreatedAt?.ToDateTimeOffset(),
                    nextCursorId = resp.NextCursorFileId
                }, Json);
            }));

        api.MapPost("/dynamic-folders", async (HttpContext http, AuthGateway auth, DynamicFolderApi.DynamicFolderApiClient folders, DfCreate body) =>
            await Guarded(http, auth, async token =>
            {
                var req = new CreateDynamicFolderRequest
                {
                    Name = body.Name,
                    Combinator = (DfCombinator)body.Combinator,
                    IconKey = body.IconKey ?? "",
                    CoverColor = body.CoverColor ?? "",
                    ViewMode = (DfViewMode)(body.ViewMode ?? 0)
                };
                if (body.Rules is not null)
                    req.Rules.AddRange(body.Rules.Select(ToProtoRule));
                var info = await folders.CreateDynamicFolderAsync(req, token);
                return Results.Json(CloudJson.DynamicFolder(info), Json);
            }));

        api.MapPost("/dynamic-folders/update", async (HttpContext http, AuthGateway auth, DynamicFolderApi.DynamicFolderApiClient folders, DfUpdate body) =>
            await Guarded(http, auth, async token =>
            {
                var req = new UpdateDynamicFolderRequest
                {
                    FolderId = body.Folder,
                    Combinator = (DfCombinator)body.Combinator
                };
                if (body.Name is not null) req.Name = body.Name;
                if (body.IconKey is not null) req.IconKey = body.IconKey;
                if (body.CoverColor is not null) req.CoverColor = body.CoverColor;
                if (body.ViewMode is not null) req.ViewMode = (DfViewMode)body.ViewMode.Value;
                if (body.Rules is not null)
                    req.Rules.AddRange(body.Rules.Select(ToProtoRule));
                var info = await folders.UpdateDynamicFolderAsync(req, token);
                return Results.Json(CloudJson.DynamicFolder(info), Json);
            }));

        api.MapPost("/dynamic-folders/delete", async (HttpContext http, AuthGateway auth, DynamicFolderApi.DynamicFolderApiClient folders, DfIdReq body) =>
            await Guarded(http, auth, async token =>
            {
                await folders.DeleteDynamicFolderAsync(new DeleteDynamicFolderRequest { FolderId = body.Folder }, token);
                return Results.Json(new { ok = true }, Json);
            }));

        // ───────────────────────── Файлы: загрузка / оригинал ─────────────────────────

        api.MapPost("/files/uploads", async (
            HttpContext http,
            AuthGateway auth,
            FilesApi.FilesApiClient files,
            IConfiguration config,
            UploadSessionCreateReq body) =>
            await Guarded(http, auth, async (user, _) =>
            {
                var device = BrowserContext.BuildDeviceInfo(
                    http,
                    user.DeviceId ?? auth.GetOrCreateDeviceId(http),
                    config.Value("App:AppName", "BarkCloud Web"),
                    config.Value("App:Version", AppVersion.Current));
                var token = BrowserContext.UserTokenWithDevice(user.AccessToken, device);
                var response = await files.CreateUploadSessionAsync(new CreateUploadSessionRequest
                {
                    IdempotencyKey = body.IdempotencyKey,
                    FileName = body.FileName,
                    FileSize = body.FileSize,
                    ContentType = body.ContentType ?? "application/octet-stream",
                    Sha256 = body.Sha256
                }, token);
                return Results.Json(UploadSessionJson(response), Json);
            }));

        api.MapGet("/files/uploads/{id}", async (
            HttpContext http,
            AuthGateway auth,
            FilesApi.FilesApiClient files,
            string id) =>
            await Guarded(http, auth, async token =>
            {
                var response = await files.GetUploadSessionAsync(
                    new UploadSessionIdRequest { SessionId = id }, token);
                return Results.Json(UploadSessionJson(response), Json);
            }));

        api.MapPost("/files/uploads/{id}/resume", async (
            HttpContext http,
            AuthGateway auth,
            FilesApi.FilesApiClient files,
            string id) =>
            await Guarded(http, auth, async token =>
            {
                var response = await files.ResumeUploadSessionAsync(
                    new UploadSessionIdRequest { SessionId = id }, token);
                return Results.Json(UploadSessionJson(response), Json);
            }));

        api.MapPost("/files/uploads/{id}/complete", async (
            HttpContext http,
            AuthGateway auth,
            FilesApi.FilesApiClient files,
            string id) =>
            await Guarded(http, auth, async token =>
            {
                var response = await files.CompleteUploadSessionAsync(
                    new UploadSessionIdRequest { SessionId = id }, token);
                return Results.Json(UploadSessionJson(response), Json);
            }));

        api.MapDelete("/files/uploads/{id}", async (
            HttpContext http,
            AuthGateway auth,
            FilesApi.FilesApiClient files,
            string id) =>
            await Guarded(http, auth, async token =>
            {
                var response = await files.CancelUploadSessionAsync(
                    new UploadSessionIdRequest { SessionId = id }, token);
                return Results.Json(UploadSessionJson(response), Json);
            }));

        // Проверка наличия по SHA256-хешу (без побочных эффектов): клиент считает хеш в браузере
        // и, если контент уже есть, показывает модалку «такой файл уже есть» с его именем и папкой.
        api.MapPost("/files/check-hash", async (HttpContext http, AuthGateway auth, FilesApi.FilesApiClient files, HashReq body) =>
            await Guarded(http, auth, async token =>
            {
                var resp = await files.CheckFileHashAsync(new CheckFileHashRequest { FileHash = body.Hash ?? "" }, token);
                return Results.Json(new
                {
                    fileId = resp.FileId,
                    exists = resp.Exists,
                    locations = resp.ExistingLocations.Select(l => new
                    {
                        entryId = l.EntryId,
                        name = l.Name,
                        directoryId = l.DirectoryId,
                        directoryName = l.DirectoryName
                    })
                }, Json);
            }));

        // Временная ссылка(и) на оригинал(ы) для просмотра/скачивания.
        api.MapGet("/files/download", async (HttpContext http, AuthGateway auth, FilesApi.FilesApiClient files, string ids) =>
            await Guarded(http, auth, async token =>
            {
                var idList = ids.Split(',', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries);
                var req = new GetTempDownloadUrlRequest();
                req.FileIds.AddRange(idList);

                var resp = await files.GetTempDownloadUrlAsync(req, token);
                return Results.Json(new
                {
                    urls = resp.FileUrls.ToDictionary(f => f.FileId, f => f.Url),
                    videoQualities = resp.FileUrls
                        .Where(f => f.VideoQualities.Count > 0)
                        .ToDictionary(f => f.FileId, f => f.VideoQualities.Select(q => new
                        {
                            height = q.Height,
                            width = q.Width,
                            fileSize = q.FileSize,
                            isOriginal = q.IsOriginal,
                            url = q.Url
                        }).ToArray())
                }, Json);
            }));

        app.MapFileViewEndpoint();

        api.MapGet("/files/activity", async (HttpContext http, AuthGateway auth, CloudApi.CloudApiClient cloud,
            string? id, int? limit, string? cursorAt, string? cursorId) =>
            await Guarded(http, auth, async token =>
            {
                if (string.IsNullOrWhiteSpace(id))
                    return Results.Json(new { error = "Не указан id" }, Json, statusCode: 400);

                var req = new ListFileActivityRequest
                {
                    FileId = id,
                    Limit = limit is > 0 and <= 100 ? limit.Value : 30
                };
                if (DateTimeOffset.TryParse(cursorAt, out var dt))
                    req.CursorCreatedAt = Timestamp.FromDateTimeOffset(dt.ToUniversalTime());
                if (!string.IsNullOrWhiteSpace(cursorId))
                    req.CursorEventId = cursorId;

                var resp = await cloud.ListFileActivityAsync(req, token);
                return Results.Json(new
                {
                    items = resp.Items.Select(FileActivityJson).ToArray(),
                    nextCursorAt = resp.NextCursorCreatedAt?.ToDateTimeOffset(),
                    nextCursorId = resp.NextCursorEventId
                }, Json);
            }));

        // Полные свойства файла по file_id (для модалки «Свойства») — через серверный GetFileData.
        // FilesServerApi авторизуется сервисным токеном (интерцептор), поэтому проверяем владение вручную.
        // Дополнительно подтягиваем EXIF/ffprobe/PDF/Office-метаданные через клиентский GetFileMetadata
        // (юзер-токен → авторизация по Uploaders на стороне Files).
        api.MapGet("/files/info", async (
            HttpContext http,
            AuthGateway auth,
            FilesServerApi.FilesServerApiClient filesServer,
            FilesApi.FilesApiClient filesUser,
            SearchApi.SearchApiClient search,
            string? id) =>
        {
            var user = await auth.AuthenticateAsync(http);
            if (user is null)
                return Results.Json(new { error = "Не авторизован" }, Json, statusCode: 401);
            if (string.IsNullOrEmpty(id))
                return Results.Json(new { error = "Не указан id" }, Json, statusCode: 400);

            try
            {
                var resp = await filesServer.GetFileDataAsync(new GetFileDataRequest { FileId = id, UserId = user.UserId });
                var f = resp.FileInfo;
                if (f is null || string.IsNullOrEmpty(f.Id))
                    return Results.Json(new { error = "Файл не найден" }, Json, statusCode: 404);
                if (!f.Uploaders.Contains(user.UserId))
                    return Results.Json(new { error = "Нет доступа" }, Json, statusCode: 403);

                object? metadataJson = null;
                FileSearchMetadata? searchMetadata = null;
                var searchMetadataLoaded = false;
                try
                {
                    var metaResp = await filesUser.GetFileMetadataAsync(
                        new GetFileMetadataRequest { FileId = id },
                        BrowserContext.UserToken(user.AccessToken));
                    if (metaResp.HasMetadata && metaResp.Metadata is not null)
                        metadataJson = FileMetadataJson(metaResp.Metadata);
                }
                catch (RpcException)
                {
                    // Метаданных может ещё не быть (бэкафилл не дошёл) — это не ошибка модалки.
                }

                try
                {
                    searchMetadata = await search.GetFileSearchMetadataAsync(
                        new GetFileSearchMetadataRequest { FileId = id },
                        BrowserContext.UserToken(user.AccessToken), deadline: DateTime.UtcNow.AddSeconds(5),
                        cancellationToken: http.RequestAborted);
                    searchMetadataLoaded = true;
                }
                catch (RpcException)
                {
                    // Поисковые метаданные необязательны для открытия свойств.
                }

                var (iconKind, ext) = FileKind.Classify(f.FileName);
                return Results.Json(new
                {
                    id = f.Id,
                    name = f.FileName,
                    ext,
                    iconKind,
                    kind = f.MediaKind switch
                    {
                        MediaKind.Photo => "photo",
                        MediaKind.Video => "video",
                        MediaKind.Document => "document",
                        MediaKind.Audio => "audio",
                        _ => "other"
                    },
                    size = f.FileSize,
                    sizeLabel = Format.Size(f.FileSize),
                    width = f.ImageWidth,
                    height = f.ImageHeight,
                    etag = f.Etag,
                    previewCount = f.Previews.Count,
                    createdAt = f.CreatedAt?.ToDateTimeOffset(),
                    uploadedAt = f.UploadedAt?.ToDateTimeOffset(),
                    uploadDeviceName = f.UploadDeviceName,
                    metadata = metadataJson,
                    searchAlias = searchMetadata?.Alias ?? string.Empty,
                    tags = searchMetadata?.Tags.ToArray() ?? Array.Empty<string>(),
                    rating = searchMetadata?.Rating ?? 0,
                    searchMetadataAvailable = searchMetadataLoaded
                }, Json);
            }
            catch (RpcException ex) when (ex.StatusCode == StatusCode.NotFound)
            {
                return Results.Json(new { error = "Файл не найден" }, Json, statusCode: 404);
            }
            catch (RpcException ex) when (ex.StatusCode == StatusCode.FailedPrecondition
                                          && ex.Trailers.GetValue("x-error-code") == ErrCloudAccessDenied)
            {
                return Results.Json(new { error = "Нет доступа" }, Json, statusCode: 403);
            }
            catch (RpcException ex)
            {
                return Results.Json(new { error = ex.Status.Detail }, Json, statusCode: 502);
            }
        });
    }

    // ───────────────────────── Инфраструктура ─────────────────────────

    private static string ResolveOrigin(HttpContext http)
    {
        var publicHost = http.RequestServices.GetRequiredService<IConfiguration>()["App:PublicHost"];
        if (!string.IsNullOrWhiteSpace(publicHost) && Uri.TryCreate(publicHost, UriKind.Absolute, out var uri))
            return $"{uri.Scheme}://{uri.Authority}";
        return $"{http.Request.Scheme}://{http.Request.Host}";
    }

    /// <summary>
    /// JSON-представление публичной ссылки. Дружелюбный URL собирается из App:PublicHost
    /// (если задан — включает порт) либо из хоста текущего запроса.
    /// </summary>
    private static object ShareJson(HttpContext http, ShareInfo s)
    {
        var origin = ResolveOrigin(http);
        var mediaKind = CloudJson.MediaKindName(s.MediaKind);
        var route = mediaKind == "audio" ? "m" : "v";
        return new
        {
            id = s.Id,
            token = s.Token,
            url = $"{origin}/{route}/{s.Token}",
            downloadUrl = $"{origin}/s/{s.Token}",
            fileId = s.FileId,
            name = s.Name,
            createdAt = s.CreatedAt?.ToDateTimeOffset(),
            clickCount = s.ClickCount,
            mediaKind,
            previewUrl = s.PreviewUrl,
            expiresAt = s.ExpiresAt?.ToDateTimeOffset()
        };
    }

    /// <summary>JSON-представление публичной папки. URL `/f/{token}` собирается из App:PublicHost либо хоста запроса.</summary>
    /// <summary>Срок публичной ссылки из тела запроса; <c>null</c> — бессрочно.</summary>
    private static Timestamp? ExpiryTimestamp(DateTimeOffset? expiresAt) =>
        expiresAt is { } value ? Timestamp.FromDateTimeOffset(value.ToUniversalTime()) : null;

    private static object FolderShareJson(HttpContext http, FolderShareInfo s)
    {
        var origin = ResolveOrigin(http);
        return new
        {
            id = s.Id,
            token = s.Token,
            kind = "folder",
            url = $"{origin}/f/{s.Token}",
            directoryId = s.DirectoryId,
            name = s.Name,
            createdAt = s.CreatedAt?.ToDateTimeOffset(),
            clickCount = s.ClickCount,
            expiresAt = s.ExpiresAt?.ToDateTimeOffset()
        };
    }

    /// <summary>JSON-представление публичного альбома. URL `/al/{token}` собирается из App:PublicHost либо хоста запроса.</summary>
    private static object AlbumShareJson(HttpContext http, AlbumShareInfo s)
    {
        var origin = ResolveOrigin(http);
        return new
        {
            id = s.Id,
            token = s.Token,
            kind = "album",
            url = $"{origin}/al/{s.Token}",
            albumId = s.AlbumId,
            name = s.Name,
            createdAt = s.CreatedAt?.ToDateTimeOffset(),
            clickCount = s.ClickCount,
            previewUrl = s.CoverPreviewUrl,
            expiresAt = s.ExpiresAt?.ToDateTimeOffset()
        };
    }

    private static object UserJson(User u) => new
    {
        id = u.Id,
        username = u.Username,
        firstName = u.FirstName,
        lastName = u.LastName,
        avatar = u.ProfilePicturePreview
    };

    private static object MinimalUserJson(long id) => new { id, username = "", firstName = "", lastName = "", avatar = "" };

    private static object FileActivityJson(FileActivityInfo item) => new
    {
        id = item.Id,
        fileId = item.FileId,
        entryId = item.EntryId,
        actorUserId = item.ActorUserId,
        kind = item.Kind,
        summary = item.Summary,
        detailsJson = item.DetailsJson,
        createdAt = item.CreatedAt?.ToDateTimeOffset()
    };

    private static object UploadSessionJson(UploadSessionResponse session) => new
    {
        sessionId = session.SessionId,
        fileId = session.FileId,
        status = session.Status.ToString().ToLowerInvariant(),
        fileSize = session.FileSize,
        partSize = session.PartSize,
        expiresAt = session.ExpiresAt?.ToDateTimeOffset(),
        uploadToken = string.IsNullOrEmpty(session.UploadToken) ? null : session.UploadToken,
        error = string.IsNullOrEmpty(session.ErrorCode)
            ? null
            : new { code = session.ErrorCode, message = session.ErrorMessage },
        uploadedParts = session.UploadedParts.Select(x => new
        {
            partNumber = x.PartNumber,
            size = x.Size,
            hasEtag = x.HasEtag
        }).ToArray()
    };

    private static object MusicTrackJson(MusicTrackInfo item, bool includeEntries = false) => new
    {
        file = MusicTrackFileJson(item, includeEntries),
        title = item.Title,
        artist = item.Artist,
        album = item.Album,
        duration = item.DurationSeconds,
        coverUrl = item.CoverUrl,
        largeCoverUrl = item.LargeCoverUrl,
        url = item.File.FileUrl,
        metadata = item.Metadata is null ? null : FileMetadataJson(item.Metadata)
    };

    private static object MusicTrackFileJson(MusicTrackInfo item, bool includeEntries)
    {
        var file = (Dictionary<string, object?>)CloudJson.Media(item.File);
        if (includeEntries)
        {
            file["entryIds"] = item.EntryIds.ToArray();
            file["entryNames"] = item.EntryNames.ToArray();
        }

        return file;
    }

    private static object MusicPlaylistJson(MusicPlaylistInfo item) => new
    {
        id = item.Id,
        name = item.Name,
        description = item.Description,
        coverFileId = item.CoverFileId,
        coverUrl = item.CoverPreviewUrl,
        count = item.ItemsCount,
        ownerUserId = item.OwnerUserId,
        canReorder = item.CanReorder,
        createdAt = item.CreatedAt?.ToDateTimeOffset(),
        updatedAt = item.UpdatedAt?.ToDateTimeOffset()
    };

    private static object MusicPlaylistShareJson(HttpContext http, MusicPlaylistShareInfo s)
    {
        var origin = ResolveOrigin(http);
        return new
        {
            id = s.Id,
            token = s.Token,
            kind = "musicPlaylist",
            url = $"{origin}/mpl/{s.Token}",
            playlistId = s.PlaylistId,
            name = s.Name,
            createdAt = s.CreatedAt?.ToDateTimeOffset(),
            clickCount = s.ClickCount,
            previewUrl = s.CoverPreviewUrl,
            expiresAt = s.ExpiresAt?.ToDateTimeOffset()
        };
    }

    /// <summary>Резолв id пользователей → User (имена «от кого / кому»).</summary>
    /// <remarks>Через клиентский <c>GetUser</c> с токеном пользователя, а не служебный <c>ListByIds</c>:
    /// так Users применяет видимость профиля к смотрящему, как и для Android/iOS.</remarks>
    private static async Task<Dictionary<long, User>> ResolveUsers(
        UsersApi.UsersApiClient users, Metadata token, IEnumerable<long> ids)
    {
        var resolved = await Task.WhenAll(ids.Distinct().Select(async id =>
        {
            try
            {
                return (await users.GetUserAsync(new GetUserRequest { UserId = id }, token)).User;
            }
            catch (RpcException ex) when (ex.StatusCode == StatusCode.FailedPrecondition)
            {
                // Пользователь удалён — вызывающий код подставит MinimalUserJson.
                return null;
            }
        }));

        return resolved
            .OfType<User>()
            .ToDictionary(u => u.Id);
    }

    private static async Task<object> RunIdBatch(string[]? rawIds, Func<string, Task> action)
    {
        var invalid = new List<string>();
        var ids = new List<string>();
        var seen = new HashSet<string>(StringComparer.OrdinalIgnoreCase);

        foreach (var raw in rawIds ?? Array.Empty<string>())
        {
            if (!Guid.TryParse(raw, out var id))
            {
                invalid.Add(raw);
                continue;
            }

            var normalized = id.ToString();
            if (seen.Add(normalized))
                ids.Add(normalized);
        }

        var succeeded = 0;
        var succeededIds = new List<string>();
        var failedIds = new List<string>(invalid);
        foreach (var id in ids)
        {
            try
            {
                await action(id);
                succeeded++;
                succeededIds.Add(id);
            }
            catch (RpcException ex) when (ex.StatusCode is StatusCode.FailedPrecondition or StatusCode.NotFound or StatusCode.PermissionDenied)
            {
                // Частичная ошибка одного элемента не должна валить всю batch-операцию.
                failedIds.Add(id);
            }
        }

        var total = ids.Count + invalid.Count;
        return new
        {
            total,
            succeeded,
            failed = total - succeeded,
            invalidIds = invalid.ToArray(),
            succeededIds = succeededIds.ToArray(),
            failedIds = failedIds.ToArray()
        };
    }

    /// <summary>
    /// gRPC <see cref="FileMetadataInfo"/> → плоский JSON для модалки «Свойства».
    /// Все поля опциональны — отдаём только те, что заданы (через HasFoo), без «пустых» нулей.
    /// </summary>
    private static object FileMetadataJson(FileMetadataInfo m)
    {
        var dict = new Dictionary<string, object?>();

        if (m.TakenAt is not null) dict["takenAt"] = m.TakenAt.ToDateTimeOffset();
        if (m.HasCreatorTool) dict["creatorTool"] = m.CreatorTool;

        if (m.HasLatitude) dict["latitude"] = m.Latitude;
        if (m.HasLongitude) dict["longitude"] = m.Longitude;
        if (m.HasAltitude) dict["altitude"] = m.Altitude;

        if (m.HasCameraMake) dict["cameraMake"] = m.CameraMake;
        if (m.HasCameraModel) dict["cameraModel"] = m.CameraModel;
        if (m.HasLensModel) dict["lensModel"] = m.LensModel;

        if (m.HasFocalLengthMm) dict["focalLengthMm"] = m.FocalLengthMm;
        if (m.HasFNumber) dict["fNumber"] = m.FNumber;
        if (m.HasExposureTimeSeconds) dict["exposureTimeSeconds"] = m.ExposureTimeSeconds;
        if (m.HasIso) dict["iso"] = m.Iso;
        if (m.HasOrientation) dict["orientation"] = m.Orientation;
        if (m.HasFlash) dict["flash"] = m.Flash;

        if (m.HasDurationSeconds) dict["durationSeconds"] = m.DurationSeconds;
        if (m.HasVideoCodec) dict["videoCodec"] = m.VideoCodec;
        if (m.HasAudioCodec) dict["audioCodec"] = m.AudioCodec;
        if (m.HasBitrate) dict["bitrate"] = m.Bitrate;
        if (m.HasFrameRate) dict["frameRate"] = m.FrameRate;
        if (m.HasIsHdr) dict["isHdr"] = m.IsHdr;

        if (m.HasAudioTitle) dict["audioTitle"] = m.AudioTitle;
        if (m.HasAudioArtist) dict["audioArtist"] = m.AudioArtist;
        if (m.HasAudioAlbum) dict["audioAlbum"] = m.AudioAlbum;
        if (m.HasAudioTrackNumber) dict["audioTrackNumber"] = m.AudioTrackNumber;

        if (m.HasDocumentAuthor) dict["documentAuthor"] = m.DocumentAuthor;
        if (m.HasDocumentTitle) dict["documentTitle"] = m.DocumentTitle;
        if (m.HasDocumentSubject) dict["documentSubject"] = m.DocumentSubject;
        if (m.HasDocumentPageCount) dict["documentPageCount"] = m.DocumentPageCount;

        return dict;
    }

    // Same-origin просмотр оригинала: принудительно скачиваем, чтобы браузер не отображал активное содержимое.
    internal static void MapFileViewEndpoint(this WebApplication app)
    {
        app.MapGet("/api/files/view", async (HttpContext http, AuthGateway auth, FilesApi.FilesApiClient files,
            IHttpClientFactory httpFactory, IConfiguration config, string id) =>
        {
            http.Response.Headers["X-Content-Type-Options"] = "nosniff";
            return await Guarded(http, auth, async token =>
            {
                var req = new GetTempDownloadUrlRequest();
                req.FileIds.Add(id);
                var resp = await files.GetTempDownloadUrlAsync(req, token);
                var url = resp.FileUrls.FirstOrDefault()?.Url;
                if (string.IsNullOrEmpty(url))
                    return Results.NotFound();

                var http1Base = config["FilesService:Http1Base"];
                var fetchUrl = url;
                if (!string.IsNullOrEmpty(http1Base))
                {
                    var tempId = new Uri(url).Segments[^1];
                    fetchUrl = $"{http1Base}/download/{tempId}";
                }

                var client = httpFactory.CreateClient("files-upload");
                using var upstream = await client.GetAsync(fetchUrl, HttpCompletionOption.ResponseHeadersRead);
                if (!upstream.IsSuccessStatusCode)
                    return Results.StatusCode((int)upstream.StatusCode);

                http.Response.ContentType = "application/octet-stream";
                http.Response.Headers.ContentDisposition = "attachment";
                await upstream.Content.CopyToAsync(http.Response.Body);
                return Results.Empty;
            });
        });
    }

    /// <summary>Авторизация по cookie + единая обработка gRPC-ошибок.</summary>
    private static async Task<IResult> Guarded(HttpContext http, AuthGateway auth, Func<Metadata, Task<IResult>> action)
        => await Guarded(http, auth, async (_, token) => await action(token));

    /// <summary>Авторизация по cookie + единая обработка gRPC-ошибок.</summary>
    private static async Task<IResult> Guarded(HttpContext http, AuthGateway auth, Func<WebUser, Metadata, Task<IResult>> action)
    {
        var user = await auth.AuthenticateAsync(http);
        if (user is null)
            return Results.Json(new { error = "Не авторизован" }, Json, statusCode: 401);

        try
        {
            return await action(user, BrowserContext.UserToken(user.AccessToken));
        }
        catch (RpcException ex) when (ex.StatusCode == StatusCode.FailedPrecondition)
        {
            // доменная ошибка: ErrorCode (GUID) в trailing-метадате
            var code = ex.Trailers.GetValue("x-error-code");
            var payload = new Dictionary<string, object?>
            {
                ["error"] = ex.Status.Detail,
                ["code"] = code
            };
            AddInt64Trailer(ex.Trailers, payload, "x-quota-limit", "limit");
            AddInt64Trailer(ex.Trailers, payload, "x-quota-used", "used");
            AddInt64Trailer(ex.Trailers, payload, "x-quota-reserved", "reserved");
            AddInt64Trailer(ex.Trailers, payload, "x-quota-requested", "requested");
            return Results.Json(payload, Json, statusCode: 400);
        }
        catch (RpcException ex) when (ex.StatusCode == StatusCode.Unauthenticated)
        {
            return Results.Json(new { error = "Не авторизован" }, Json, statusCode: 401);
        }
        catch (RpcException ex)
        {
            return Results.Json(new { error = ex.Status.Detail }, Json, statusCode: 502);
        }
    }

    private static void AddInt64Trailer(
        Metadata trailers,
        IDictionary<string, object?> target,
        string trailerName,
        string jsonName)
    {
        if (long.TryParse(trailers.GetValue(trailerName), NumberStyles.Integer, CultureInfo.InvariantCulture, out var value))
            target[jsonName] = value;
    }

    // ───────────────────────── DTO тел запросов ─────────────────────────

    private sealed record DirCreate(string? ParentId, string Name);
    private sealed record VisibilityReq(string Id, bool Inherit, bool HideFromGallery, bool HideFromSearch);
    private sealed record RenameReq(string Id, string Name);
    private sealed record AppearanceReq(string Id, string? IconKey, string? IconColor);
    private sealed record DirViewReq(string? Id, string? Mode, string? Sort, bool Desc);
    private sealed record MoveReq(string Id, string? ParentId);
    private sealed record IdReq(string Id);
    private sealed record AttachReq(
        string? Dir,
        string FileId,
        string Name,
        bool RouteByMediaKind = false,
        string? UploadSessionId = null,
        bool IsUploadRetry = false);
    private sealed record EntryRenameReq(string EntryId, string Name);
    private sealed record EntryMoveReq(string EntryId, string? Dir);
    private sealed record EntryIdReq(string EntryId);
    private sealed record EntryIdsReq(string[]? EntryIds);
    private sealed record FileIdReq(string FileId);
    private sealed record FileIdsReq(string[]? FileIds);
    private sealed record ArchiveReq(string[]? EntryIds, string[]? FileIds, string? DirectoryId, string? AlbumId, string? Name);
    private sealed record GrantReq(string FileId, long RecipientUserId);
    private sealed record GrantFolderReq(string DirectoryId, long RecipientUserId);
    private sealed record GrantIdReq(string GrantId);
    private sealed record AlbumCreate(string Name, string? Description);
    private sealed record AlbumUpdate(string Album, string? Name, string? Description, string? CoverFileId);
    private sealed record AlbumIdReq(string Album);
    private sealed record AlbumItems(string Album, string[]? FileIds);
    private sealed record DfRuleDto(int Field, int Op, string? Value);
    private sealed record DfCreate(string Name, int Combinator, DfRuleDto[]? Rules, string? IconKey, string? CoverColor, int? ViewMode);
    private sealed record DfUpdate(string Folder, int Combinator, DfRuleDto[]? Rules, string? Name, string? IconKey, string? CoverColor, int? ViewMode);
    private sealed record DfIdReq(string Folder);

    private static DfRule ToProtoRule(DfRuleDto r) => new()
    {
        Field = (DfField)r.Field,
        Operator = (DfOperator)r.Op,
        Value = r.Value ?? ""
    };
    private sealed record HashReq(string? Hash);
    private sealed record UploadSessionCreateReq(
        string IdempotencyKey,
        string FileName,
        long FileSize,
        string? ContentType,
        string Sha256);
    private sealed record VideoThumbReq(string VideoFileId, string ImageFileId);
    private sealed record ShareCreateReq(string FileId, string? Name, DateTimeOffset? ExpiresAt);
    private sealed record ShareIdReq(string ShareId);
    private sealed record FolderShareCreateReq(string DirectoryId, string? Name, DateTimeOffset? ExpiresAt);
    private sealed record FolderShareIdReq(string FolderShareId);
    private sealed record AlbumShareCreateReq(string AlbumId, string? Name, DateTimeOffset? ExpiresAt);
    private sealed record AlbumShareIdReq(string AlbumShareId);
    private sealed record MusicPlaylistCreate(string Name, string? Description);
    private sealed record MusicPlaylistUpdate(string PlaylistId, string? Name, string? Description, string? CoverFileId);
    private sealed record MusicPlaylistIdReq(string PlaylistId);
    private sealed record MusicPlaylistItemsReq(string PlaylistId, string[]? FileIds);
    private sealed record MusicPlaylistShareCreate(string PlaylistId, string? Name, DateTimeOffset? ExpiresAt);
    private sealed record MusicPlaylistShareIdReq(string ShareId);
    private sealed record MusicPlaylistUserGrant(string PlaylistId, long RecipientUserId);
    private sealed record MusicPlaylistGrantIdReq(string GrantId);
}
