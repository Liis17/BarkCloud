using BarkCloud.Files.Domain;
using BarkCloud.Files.Persistence;
using BarkCloud.GrpcServer.XAuth;
using BarkCloud.Proto.Files;
using BarkCloud.Shared.Identity;
using Grpc.Core;
using MediatR;

namespace BarkCloud.Files.Features.Album.ListFileAlbumMemberships;

public sealed record ListFileAlbumMembershipsCommand(IReadOnlyList<string> FileIds, string PageToken)
    : IRequest<ListFileAlbumMembershipsResponse>;

public sealed class ListFileAlbumMembershipsHandler(IAlbumStorage storage, UserContext user)
    : IRequestHandler<ListFileAlbumMembershipsCommand, ListFileAlbumMembershipsResponse>
{
    public async Task<ListFileAlbumMembershipsResponse> Handle(ListFileAlbumMembershipsCommand request, CancellationToken ct)
    {
        if (!user.IsAuthenticated || user.UserId <= 0) throw new RpcException(new Status(StatusCode.Unauthenticated, "A user session is required."));
        if (user.TokenType != TokenType.User) throw new RpcException(new Status(StatusCode.PermissionDenied, "A user session is required."));
        if (request.FileIds.Count > 200) throw Invalid("At most 200 file IDs are supported.");
        var ids = new HashSet<Guid>();
        foreach (var id in request.FileIds)
        {
            if (!Guid.TryParseExact(id, "D", out var file) || file == Guid.Empty) throw Invalid("Invalid file ID.");
            ids.Add(file);
        }
        AlbumMembershipKey? after = null;
        if (request.PageToken.Length != 0)
        {
            var parts = request.PageToken.Length == 67 ? request.PageToken.Split(':') : [];
            if (parts.Length != 3 || parts[0] != "1" || !Guid.TryParseExact(parts[1], "N", out var file)
                || !Guid.TryParseExact(parts[2], "N", out var album) || !ids.Contains(file) || album == Guid.Empty)
                throw Invalid("Invalid page token.");
            after = new(file, album);
        }
        var response = new ListFileAlbumMembershipsResponse();
        if (ids.Count == 0) return response;
        var page = await storage.ListMemberships(user.UserId, ids.ToArray(), after, 500, ct);
        if (page.Count > 500)
        {
            page.RemoveAt(500);
            response.NextPageToken = $"1:{page[^1].FileId:N}:{page[^1].AlbumId:N}";
        }
        response.Memberships.AddRange(page.Select(x => new FileAlbumMembership { FileId = x.FileId.ToString(), AlbumId = x.AlbumId.ToString() }));
        return response;
    }

    private static RpcException Invalid(string message) => new(new Status(StatusCode.InvalidArgument, message));
}
