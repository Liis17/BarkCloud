using BarkCloud.Files.Features.Cloud.AddFavorite;
using BarkCloud.Files.Features.Cloud.AttachFile;
using BarkCloud.Files.Features.Cloud.CreateDirectory;
using BarkCloud.Files.Features.Cloud.DeleteDirectory;
using BarkCloud.Files.Features.Cloud.DeleteFileEntry;
using BarkCloud.Files.Features.Cloud.DeleteFileEntries;
using BarkCloud.Files.Features.Cloud.MoveFileEntries;
using BarkCloud.Files.Features.Cloud.CreateArchive;
using BarkCloud.Files.Features.Cloud.DeleteFromTrash;
using BarkCloud.Files.Features.Cloud.DeleteUserMedia;
using BarkCloud.Files.Features.Cloud.EmptyTrash;
using BarkCloud.Files.Features.Cloud.GetPath;
using BarkCloud.Files.Features.Cloud.GetDirectoryProperties;
using BarkCloud.Files.Features.Cloud.CreateShare;
using BarkCloud.Files.Features.Cloud.CreateFolderShare;
using BarkCloud.Files.Features.Cloud.ListMyFolderShares;
using BarkCloud.Files.Features.Cloud.RevokeFolderShare;
using BarkCloud.Files.Features.Cloud.CreateAlbumShare;
using BarkCloud.Files.Features.Cloud.ListMyAlbumShares;
using BarkCloud.Files.Features.Cloud.RevokeAlbumShare;
using BarkCloud.Files.Features.Cloud.ListFavorites;
using BarkCloud.Files.Features.Cloud.ListMyShares;
using BarkCloud.Files.Features.Cloud.GetTrashSummary;
using BarkCloud.Files.Features.Cloud.ListTrash;
using BarkCloud.Files.Features.Cloud.ListDirectory;
using BarkCloud.Files.Features.Cloud.ListDirectoryDetailed;
using BarkCloud.Files.Features.Cloud.ListFileActivity;
using BarkCloud.Files.Features.Cloud.SearchFiles;
using BarkCloud.Files.Features.Cloud.ListUserImages;
using BarkCloud.Files.Features.Cloud.ListUserMedia;
using BarkCloud.Files.Features.Cloud.MoveDirectory;
using BarkCloud.Files.Features.Cloud.MoveFileEntry;
using BarkCloud.Files.Features.Cloud.RenameDirectory;
using BarkCloud.Files.Features.Cloud.RemoveFavorite;
using BarkCloud.Files.Features.Cloud.RenameFileEntry;
using BarkCloud.Files.Features.Cloud.RestoreFromTrash;
using BarkCloud.Files.Features.Cloud.RevokeShare;
using BarkCloud.Files.Features.Cloud.RevokeUserShare;
using BarkCloud.Files.Features.Cloud.ShareFileWithUser;
using BarkCloud.Files.Features.Cloud.ShareFolderWithUser;
using BarkCloud.Files.Features.Cloud.RevokeFolderUserShare;
using BarkCloud.Files.Features.Cloud.ListMyOutgoingFolderShares;
using BarkCloud.Files.Features.Cloud.ListSharedFoldersWithMe;
using BarkCloud.Files.Features.Cloud.ListSharedDirectory;
using BarkCloud.Files.Features.Cloud.ListMyOutgoingShares;
using BarkCloud.Files.Features.Cloud.ListMyOutgoingSharesAll;
using BarkCloud.Files.Features.Cloud.ListSharedWithMe;
using BarkCloud.Files.Features.Cloud.GetSharedFileDownloadUrl;
using BarkCloud.Files.Features.Cloud.SetVideoThumbnail;
using BarkCloud.Files.Features.Cloud.SetDirectoryAppearance;
using BarkCloud.Files.Features.Cloud.SetDirectoryView;
using BarkCloud.Files.Features.Cloud.SetDirectoryVisibility;
using BarkCloud.Files.Features.Cloud.GetMemories;
using BarkCloud.Files.Features.Cloud.GetUserMediaStats;
using BarkCloud.Files.Features.Cloud.ListMediaLocations;
using BarkCloud.Proto.Files;
using BarkCloud.Shared.Identity;

using Grpc.Core;

using MediatR;

using Microsoft.AspNetCore.Authorization;

using DirectoryInfo = BarkCloud.Proto.Files.DirectoryInfo;

namespace BarkCloud.Files.Host;

/// <summary>
/// gRPC-сервис для работы с NextCloud-подобной иерархией папок и файловых записей.
/// Тонкий слой: каждый метод оборачивает аргументы в Command и шлёт через MediatR.
/// </summary>
[Authorize(Policy = nameof(TokenType.User))]
public class CloudApiService : CloudApi.CloudApiBase
{
    private readonly IMediator _mediator;

    public CloudApiService(IMediator mediator)
    {
        _mediator = mediator;
    }

    public override Task<DirectoryInfo> CreateDirectory(CreateDirectoryRequest request, ServerCallContext context)
    {
        var command = new CreateDirectoryCommand
        {
            ParentId = ParseOptionalGuid(request.ParentId),
            Name = request.Name
        };

        return _mediator.Send(command);
    }

    public override Task<DirectoryProperties> GetDirectoryProperties(GetDirectoryPropertiesRequest request, ServerCallContext context) =>
        _mediator.Send(new GetDirectoryPropertiesCommand { DirectoryId = Guid.Parse(request.DirectoryId) });

    public override Task<DirectoryProperties> SetDirectoryVisibility(SetDirectoryVisibilityRequest request, ServerCallContext context) =>
        _mediator.Send(new SetDirectoryVisibilityCommand
        {
            DirectoryId = Guid.Parse(request.DirectoryId),
            Inherit = request.Inherit,
            HideFromGallery = request.HideFromGallery,
            HideFromSearch = request.HideFromSearch
        });

    public override Task<DirectoryInfo> SetDirectoryAppearance(SetDirectoryAppearanceRequest request, ServerCallContext context) =>
        _mediator.Send(new SetDirectoryAppearanceCommand
        {
            DirectoryId = Guid.Parse(request.DirectoryId),
            IconKey = request.IconKey,
            IconColor = request.IconColor
        });

    public override Task<DirectoryView> SetDirectoryView(SetDirectoryViewRequest request, ServerCallContext context) =>
        _mediator.Send(new SetDirectoryViewCommand
        {
            DirectoryId = ParseOptionalGuid(request.DirectoryId),
            Mode = (BarkCloud.Files.Domain.DirectoryViewMode)(int)(request.View?.Mode ?? default),
            Sort = (BarkCloud.Files.Domain.FileSort)(int)(request.View?.Sort ?? default),
            SortDescending = request.View?.SortDescending ?? false
        }, context.CancellationToken);

    public override Task<CloudEmpty> RenameDirectory(RenameDirectoryRequest request, ServerCallContext context)
    {
        var command = new RenameDirectoryCommand
        {
            DirectoryId = Guid.Parse(request.DirectoryId),
            NewName = request.NewName
        };

        return _mediator.Send(command);
    }

    public override Task<CloudEmpty> MoveDirectory(MoveDirectoryRequest request, ServerCallContext context)
    {
        var command = new MoveDirectoryCommand
        {
            DirectoryId = Guid.Parse(request.DirectoryId),
            NewParentId = ParseOptionalGuid(request.NewParentId)
        };

        return _mediator.Send(command);
    }

    public override Task<CloudEmpty> DeleteDirectory(DeleteDirectoryRequest request, ServerCallContext context)
    {
        var command = new DeleteDirectoryCommand
        {
            DirectoryId = Guid.Parse(request.DirectoryId)
        };

        return _mediator.Send(command);
    }

    public override Task<DirectoryListing> ListDirectory(ListDirectoryRequest request, ServerCallContext context)
    {
        Guid? cursorEntryId = string.IsNullOrWhiteSpace(request.CursorEntryId)
            ? null
            : Guid.Parse(request.CursorEntryId);

        var command = new ListDirectoryCommand
        {
            DirectoryId = request.HasDirectoryId ? ParseOptionalGuid(request.DirectoryId) : null,
            Limit = request.Limit,
            CursorName = request.HasCursorName ? request.CursorName : null,
            CursorEntryId = cursorEntryId
        };

        return _mediator.Send(command);
    }

    public override Task<DirectoryListingDetailed> ListDirectoryDetailed(ListDirectoryRequest request, ServerCallContext context)
    {
        Guid? cursorEntryId = string.IsNullOrWhiteSpace(request.CursorEntryId)
            ? null
            : Guid.Parse(request.CursorEntryId);

        var command = new ListDirectoryDetailedCommand
        {
            DirectoryId = request.HasDirectoryId ? ParseOptionalGuid(request.DirectoryId) : null,
            Limit = request.Limit,
            CursorName = request.HasCursorName ? request.CursorName : null,
            CursorEntryId = cursorEntryId,
            Compact = request.Compact,
            Sort = (BarkCloud.Files.Domain.FileSort)(int)request.Sort,
            SortDescending = request.SortDescending,
            UseSavedView = request.UseSavedView,
            Cursor = request.Cursor
        };

        return _mediator.Send(command, context.CancellationToken);
    }

    public override Task<SearchFilesResponse> SearchFiles(SearchFilesRequest request, ServerCallContext context)
    {
        DateTime? cursorCreatedAt = null;
        Guid? cursorEntryId = null;
        if (request.CursorCreatedAt is not null && !string.IsNullOrWhiteSpace(request.CursorEntryId))
        {
            cursorCreatedAt = request.CursorCreatedAt.ToDateTime();
            cursorEntryId = Guid.Parse(request.CursorEntryId);
        }

        return _mediator.Send(new SearchFilesCommand
        {
            Query = request.Query,
            Limit = request.Limit,
            CursorCreatedAt = cursorCreatedAt,
            CursorEntryId = cursorEntryId,
            KindFilter = request.KindFilter.Select(k => (BarkCloud.Files.Domain.MediaKind)(int)k).Distinct().ToList(),
            ExcludeHiddenFromGallery = request.ExcludeHiddenFromGallery
        });
    }

    public override Task<CloudEmpty> AttachFile(AttachFileRequest request, ServerCallContext context)
    {
        var command = new AttachFileCommand
        {
            DirectoryId = ParseOptionalGuid(request.DirectoryId),
            FileId = Guid.Parse(request.FileId),
            Name = request.Name,
            RouteByMediaKind = request.RouteByMediaKind,
            UploadSessionId = ParseOptionalGuid(request.UploadSessionId),
            IsUploadRetry = request.IsUploadRetry
        };

        return _mediator.Send(command);
    }

    public override Task<CloudEmpty> RenameFileEntry(RenameFileEntryRequest request, ServerCallContext context)
    {
        var command = new RenameFileEntryCommand
        {
            EntryId = Guid.Parse(request.EntryId),
            NewName = request.NewName
        };

        return _mediator.Send(command);
    }

    public override Task<CloudEmpty> MoveFileEntry(MoveFileEntryRequest request, ServerCallContext context)
    {
        var command = new MoveFileEntryCommand
        {
            EntryId = Guid.Parse(request.EntryId),
            NewDirectoryId = ParseOptionalGuid(request.NewDirectoryId)
        };

        return _mediator.Send(command);
    }

    public override Task<CloudEmpty> DeleteFileEntry(DeleteFileEntryRequest request, ServerCallContext context)
    {
        var command = new DeleteFileEntryCommand
        {
            EntryId = Guid.Parse(request.EntryId)
        };

        return _mediator.Send(command);
    }

    public override Task<DeleteFileEntriesResponse> DeleteFileEntries(DeleteFileEntriesRequest request, ServerCallContext context)
    {
        var ids = new List<Guid>(request.EntryIds.Count);
        foreach (var raw in request.EntryIds)
            if (Guid.TryParse(raw, out var id))
                ids.Add(id);

        var command = new DeleteFileEntriesCommand { EntryIds = ids };

        return _mediator.Send(command);
    }

    private const int MoveFileEntriesMax = 100;

    public override Task<MoveFileEntriesResponse> MoveFileEntries(MoveFileEntriesRequest request, ServerCallContext context)
    {
        if (request.EntryIds.Count > MoveFileEntriesMax)
            throw new RpcException(new Status(StatusCode.InvalidArgument,
                $"Не более {MoveFileEntriesMax} записей за запрос"));

        var command = new MoveFileEntriesCommand
        {
            EntryIds = ParseGuids(request.EntryIds),
            NewDirectoryId = ParseOptionalGuid(request.NewDirectoryId)
        };

        return _mediator.Send(command);
    }

    public override Task<CreateArchiveResponse> CreateArchive(CreateArchiveRequest request, ServerCallContext context)
    {
        var command = new CreateArchiveCommand
        {
            EntryIds = ParseGuids(request.EntryIds),
            FileIds = ParseGuids(request.FileIds),
            DirectoryId = ParseOptionalGuid(request.DirectoryId),
            AlbumId = ParseOptionalGuid(request.AlbumId),
            ArchiveName = string.IsNullOrWhiteSpace(request.ArchiveName) ? null : request.ArchiveName,
        };

        return _mediator.Send(command);
    }

    public override Task<CloudEmpty> DeleteUserMedia(DeleteUserMediaRequest request, ServerCallContext context)
    {
        var command = new DeleteUserMediaCommand
        {
            FileId = Guid.Parse(request.FileId)
        };

        return _mediator.Send(command);
    }

    public override Task<ListUserImagesResponse> ListUserImages(ListUserImagesRequest request, ServerCallContext context)
    {
        DateTime? cursorCreatedAt = null;
        Guid? cursorFileId = null;
        if (request.CursorCreatedAt is not null && !string.IsNullOrWhiteSpace(request.CursorFileId))
        {
            cursorCreatedAt = request.CursorCreatedAt.ToDateTime();
            cursorFileId = Guid.Parse(request.CursorFileId);
        }

        var command = new ListUserImagesCommand
        {
            Limit = request.Limit,
            CursorCreatedAt = cursorCreatedAt,
            CursorFileId = cursorFileId
        };

        return _mediator.Send(command);
    }

    public override Task<ListUserMediaResponse> ListUserMedia(ListUserMediaRequest request, ServerCallContext context)
    {
        DateTime? cursorCreatedAt = null;
        Guid? cursorFileId = null;
        if (request.CursorCreatedAt is not null && !string.IsNullOrWhiteSpace(request.CursorFileId))
        {
            cursorCreatedAt = request.CursorCreatedAt.ToDateTime();
            cursorFileId = Guid.Parse(request.CursorFileId);
        }

        var command = new ListUserMediaCommand
        {
            Kind = (BarkCloud.Files.Domain.MediaKind)(int)request.Kind,
            Limit = request.Limit,
            CursorCreatedAt = cursorCreatedAt,
            CursorFileId = cursorFileId,
            Sort = (BarkCloud.Files.Domain.FileSort)(int)request.Sort,
            SortDescending = request.SortDescending,
            Cursor = request.Cursor
        };

        return _mediator.Send(command, context.CancellationToken);
    }

    public override Task<GetUserMediaStatsResponse> GetUserMediaStats(GetUserMediaStatsRequest request, ServerCallContext context)
    {
        var command = new GetUserMediaStatsCommand
        {
            Kind = (BarkCloud.Files.Domain.MediaKind)(int)request.Kind
        };

        return _mediator.Send(command);
    }

    public override Task<CloudEmpty> SetVideoThumbnail(SetVideoThumbnailRequest request, ServerCallContext context)
    {
        var command = new SetVideoThumbnailCommand
        {
            VideoFileId = Guid.Parse(request.VideoFileId),
            SourceImageFileId = Guid.Parse(request.SourceImageFileId)
        };

        return _mediator.Send(command);
    }

    public override Task<GetMemoriesResponse> GetMemories(GetMemoriesRequest request, ServerCallContext context)
    {
        var command = new GetMemoriesCommand
        {
            Month = request.Month,
            Day = request.Day,
            PerYearLimit = request.PerYearLimit
        };

        return _mediator.Send(command);
    }

    public override Task<ListMediaLocationsResponse> ListMediaLocations(ListMediaLocationsRequest request, ServerCallContext context)
    {
        DateTime? cursorCreatedAt = null;
        Guid? cursorFileId = null;
        if (request.CursorCreatedAt is not null && !string.IsNullOrWhiteSpace(request.CursorFileId))
        {
            cursorCreatedAt = request.CursorCreatedAt.ToDateTime();
            cursorFileId = Guid.Parse(request.CursorFileId);
        }

        var command = new ListMediaLocationsCommand
        {
            Limit = request.Limit,
            CursorCreatedAt = cursorCreatedAt,
            CursorFileId = cursorFileId
        };

        return _mediator.Send(command);
    }

    public override Task<ListTrashResponse> ListTrash(ListTrashRequest request, ServerCallContext context)
    {
        DateTime? cursorDeletedAt = null;
        Guid? cursorEntryId = null;
        if (request.CursorDeletedAt is not null && !string.IsNullOrWhiteSpace(request.CursorEntryId))
        {
            cursorDeletedAt = request.CursorDeletedAt.ToDateTime();
            cursorEntryId = Guid.Parse(request.CursorEntryId);
        }

        var command = new ListTrashCommand
        {
            Limit = request.Limit,
            CursorDeletedAt = cursorDeletedAt,
            CursorEntryId = cursorEntryId
        };

        return _mediator.Send(command);
    }

    public override Task<GetTrashSummaryResponse> GetTrashSummary(GetTrashSummaryRequest request, ServerCallContext context)
    {
        return _mediator.Send(new GetTrashSummaryCommand());
    }

    public override Task<CloudEmpty> RestoreFromTrash(RestoreFromTrashRequest request, ServerCallContext context)
    {
        var command = new RestoreFromTrashCommand
        {
            EntryId = Guid.Parse(request.EntryId)
        };

        return _mediator.Send(command);
    }

    public override Task<CloudEmpty> DeleteFromTrash(DeleteFromTrashRequest request, ServerCallContext context)
    {
        var command = new DeleteFromTrashCommand
        {
            EntryId = Guid.Parse(request.EntryId)
        };

        return _mediator.Send(command);
    }

    public override Task<CloudEmpty> EmptyTrash(EmptyTrashRequest request, ServerCallContext context)
    {
        return _mediator.Send(new EmptyTrashCommand());
    }

    public override Task<CloudEmpty> AddFavorite(AddFavoriteRequest request, ServerCallContext context)
    {
        return _mediator.Send(new AddFavoriteCommand { FileId = Guid.Parse(request.FileId) });
    }

    public override Task<CloudEmpty> RemoveFavorite(RemoveFavoriteRequest request, ServerCallContext context)
    {
        return _mediator.Send(new RemoveFavoriteCommand { FileId = Guid.Parse(request.FileId) });
    }

    public override Task<ListFavoritesResponse> ListFavorites(ListFavoritesRequest request, ServerCallContext context)
    {
        DateTime? cursorFavoritedAt = null;
        Guid? cursorFileId = null;
        if (request.CursorFavoritedAt is not null && !string.IsNullOrWhiteSpace(request.CursorFileId))
        {
            cursorFavoritedAt = request.CursorFavoritedAt.ToDateTime();
            cursorFileId = Guid.Parse(request.CursorFileId);
        }

        var command = new ListFavoritesCommand
        {
            Limit = request.Limit,
            CursorCreatedAt = cursorFavoritedAt,
            CursorFileId = cursorFileId
        };

        return _mediator.Send(command);
    }

    public override Task<ShareInfo> CreateShare(CreateShareRequest request, ServerCallContext context)
    {
        var command = new CreateShareCommand
        {
            FileId = Guid.Parse(request.FileId),
            Name = request.Name,
            ExpiresAt = request.ExpiresAt?.ToDateTime()
        };

        return _mediator.Send(command);
    }

    public override Task<ListMySharesResponse> ListMyShares(ListMySharesRequest request, ServerCallContext context)
    {
        DateTime? cursorCreatedAt = null;
        Guid? cursorShareId = null;
        if (request.CursorCreatedAt is not null && !string.IsNullOrWhiteSpace(request.CursorShareId))
        {
            cursorCreatedAt = request.CursorCreatedAt.ToDateTime();
            cursorShareId = Guid.Parse(request.CursorShareId);
        }

        var command = new ListMySharesCommand
        {
            Limit = request.Limit,
            CursorCreatedAt = cursorCreatedAt,
            CursorShareId = cursorShareId
        };

        return _mediator.Send(command);
    }

    public override Task<CloudEmpty> RevokeShare(RevokeShareRequest request, ServerCallContext context)
    {
        return _mediator.Send(new RevokeShareCommand { ShareId = Guid.Parse(request.ShareId) });
    }

    public override Task<FolderShareInfo> CreateFolderShare(CreateFolderShareRequest request, ServerCallContext context)
    {
        return _mediator.Send(new CreateFolderShareCommand
        {
            DirectoryId = Guid.Parse(request.DirectoryId),
            Name = request.Name,
            ExpiresAt = request.ExpiresAt?.ToDateTime(),
            ReplaceExpiry = request.ReplaceExpiry
        });
    }

    public override Task<ListMyFolderSharesResponse> ListMyFolderShares(ListMyFolderSharesRequest request, ServerCallContext context)
    {
        DateTime? cursorCreatedAt = null;
        Guid? cursorId = null;
        if (request.CursorCreatedAt is not null && !string.IsNullOrWhiteSpace(request.CursorFolderShareId))
        {
            cursorCreatedAt = request.CursorCreatedAt.ToDateTime();
            cursorId = Guid.Parse(request.CursorFolderShareId);
        }

        return _mediator.Send(new ListMyFolderSharesCommand
        {
            Limit = request.Limit,
            CursorCreatedAt = cursorCreatedAt,
            CursorFolderShareId = cursorId
        });
    }

    public override Task<CloudEmpty> RevokeFolderShare(RevokeFolderShareRequest request, ServerCallContext context)
    {
        return _mediator.Send(new RevokeFolderShareCommand { FolderShareId = Guid.Parse(request.FolderShareId) });
    }

    public override Task<AlbumShareInfo> CreateAlbumShare(CreateAlbumShareRequest request, ServerCallContext context)
    {
        return _mediator.Send(new CreateAlbumShareCommand
        {
            AlbumId = Guid.Parse(request.AlbumId),
            Name = request.Name,
            ExpiresAt = request.ExpiresAt?.ToDateTime(),
            ReplaceExpiry = request.ReplaceExpiry
        });
    }

    public override Task<ListMyAlbumSharesResponse> ListMyAlbumShares(ListMyAlbumSharesRequest request, ServerCallContext context)
    {
        DateTime? cursorCreatedAt = null;
        Guid? cursorId = null;
        if (request.CursorCreatedAt is not null && !string.IsNullOrWhiteSpace(request.CursorAlbumShareId))
        {
            cursorCreatedAt = request.CursorCreatedAt.ToDateTime();
            cursorId = Guid.Parse(request.CursorAlbumShareId);
        }

        return _mediator.Send(new ListMyAlbumSharesCommand
        {
            Limit = request.Limit,
            CursorCreatedAt = cursorCreatedAt,
            CursorAlbumShareId = cursorId
        });
    }

    public override Task<CloudEmpty> RevokeAlbumShare(RevokeAlbumShareRequest request, ServerCallContext context)
    {
        return _mediator.Send(new RevokeAlbumShareCommand { AlbumShareId = Guid.Parse(request.AlbumShareId) });
    }

    public override Task<CloudEmpty> ShareFileWithUser(ShareFileWithUserRequest request, ServerCallContext context)
    {
        var command = new ShareFileWithUserCommand
        {
            FileId = Guid.Parse(request.FileId),
            RecipientUserId = request.RecipientUserId
        };
        return _mediator.Send(command);
    }

    public override Task<CloudEmpty> RevokeUserShare(RevokeUserShareRequest request, ServerCallContext context)
    {
        return _mediator.Send(new RevokeUserShareCommand { GrantId = Guid.Parse(request.GrantId) });
    }

    public override Task<ListMyOutgoingSharesResponse> ListMyOutgoingShares(ListMyOutgoingSharesRequest request, ServerCallContext context)
    {
        return _mediator.Send(new ListMyOutgoingSharesCommand { FileId = Guid.Parse(request.FileId) });
    }

    public override Task<ListMyOutgoingSharesAllResponse> ListMyOutgoingSharesAll(ListMyOutgoingSharesAllRequest request, ServerCallContext context)
    {
        DateTime? cursorSharedAt = null;
        Guid? cursorGrantId = null;
        if (request.CursorSharedAt is not null && !string.IsNullOrWhiteSpace(request.CursorGrantId))
        {
            cursorSharedAt = request.CursorSharedAt.ToDateTime();
            cursorGrantId = Guid.Parse(request.CursorGrantId);
        }

        return _mediator.Send(new ListMyOutgoingSharesAllCommand
        {
            Limit = request.Limit,
            CursorSharedAt = cursorSharedAt,
            CursorGrantId = cursorGrantId
        });
    }

    public override Task<ListSharedWithMeResponse> ListSharedWithMe(ListSharedWithMeRequest request, ServerCallContext context)
    {
        DateTime? cursorSharedAt = null;
        Guid? cursorGrantId = null;
        if (request.CursorSharedAt is not null && !string.IsNullOrWhiteSpace(request.CursorGrantId))
        {
            cursorSharedAt = request.CursorSharedAt.ToDateTime();
            cursorGrantId = Guid.Parse(request.CursorGrantId);
        }

        return _mediator.Send(new ListSharedWithMeCommand
        {
            Limit = request.Limit,
            CursorSharedAt = cursorSharedAt,
            CursorGrantId = cursorGrantId
        });
    }

    public override Task<GetSharedFileDownloadUrlResponse> GetSharedFileDownloadUrl(GetSharedFileDownloadUrlRequest request, ServerCallContext context)
    {
        return _mediator.Send(new GetSharedFileDownloadUrlCommand { FileId = Guid.Parse(request.FileId) });
    }

    public override Task<CloudEmpty> ShareFolderWithUser(ShareFolderWithUserRequest request, ServerCallContext context)
    {
        return _mediator.Send(new ShareFolderWithUserCommand
        {
            DirectoryId = Guid.Parse(request.DirectoryId),
            RecipientUserId = request.RecipientUserId
        });
    }

    public override Task<CloudEmpty> RevokeFolderUserShare(RevokeFolderUserShareRequest request, ServerCallContext context)
    {
        return _mediator.Send(new RevokeFolderUserShareCommand { GrantId = Guid.Parse(request.GrantId) });
    }

    public override Task<ListMyOutgoingFolderSharesResponse> ListMyOutgoingFolderShares(ListMyOutgoingFolderSharesRequest request, ServerCallContext context)
    {
        return _mediator.Send(new ListMyOutgoingFolderSharesCommand());
    }

    public override Task<ListSharedFoldersWithMeResponse> ListSharedFoldersWithMe(ListSharedFoldersWithMeRequest request, ServerCallContext context)
    {
        return _mediator.Send(new ListSharedFoldersWithMeCommand());
    }

    public override Task<ListSharedDirectoryResponse> ListSharedDirectory(ListSharedDirectoryRequest request, ServerCallContext context)
    {
        return _mediator.Send(new ListSharedDirectoryCommand { DirectoryId = Guid.Parse(request.DirectoryId) });
    }

    public override Task<PathResponse> GetPath(GetPathRequest request, ServerCallContext context)
    {
        var command = new GetPathCommand();
        switch (request.TargetCase)
        {
            case GetPathRequest.TargetOneofCase.DirectoryId:
                command.DirectoryId = ParseOptionalGuid(request.DirectoryId);
                break;
            case GetPathRequest.TargetOneofCase.EntryId:
                command.EntryId = ParseOptionalGuid(request.EntryId);
                break;
        }

        return _mediator.Send(command);
    }

    public override Task<ListFileActivityResponse> ListFileActivity(ListFileActivityRequest request, ServerCallContext context)
    {
        DateTime? cursorCreatedAt = null;
        Guid? cursorEventId = null;
        if (request.CursorCreatedAt is not null && !string.IsNullOrWhiteSpace(request.CursorEventId))
        {
            cursorCreatedAt = request.CursorCreatedAt.ToDateTime();
            cursorEventId = Guid.Parse(request.CursorEventId);
        }

        return _mediator.Send(new ListFileActivityCommand
        {
            FileId = Guid.Parse(request.FileId),
            Limit = request.Limit,
            CursorCreatedAt = cursorCreatedAt,
            CursorEventId = cursorEventId
        });
    }

    /// <summary>
    /// Парсит строку как Guid. Пустая строка интерпретируется как «корень» (null).
    /// </summary>
    private static Guid? ParseOptionalGuid(string? value)
    {
        return string.IsNullOrWhiteSpace(value) ? null : Guid.Parse(value);
    }

    /// <summary>Парсит набор строк в Guid, молча отбрасывая невалидные.</summary>
    private static List<Guid> ParseGuids(IEnumerable<string> values)
    {
        var result = new List<Guid>();
        foreach (var raw in values)
            if (Guid.TryParse(raw, out var id))
                result.Add(id);
        return result;
    }
}
