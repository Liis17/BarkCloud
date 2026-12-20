using FileBlob = BarkCloud.Files.Domain.UploadFile;
using BarkCloud.Files.Domain;
using BarkCloud.Files.Features.Album.ListFileAlbumMemberships;
using BarkCloud.Files.Host;
using BarkCloud.Files.Persistence;
using BarkCloud.Files.Tests._Helpers;
using BarkCloud.Shared.Identity;
using Grpc.Core;
using Microsoft.AspNetCore.Authorization;
using System.Reflection;
using DomainAlbum = BarkCloud.Files.Domain.Album;

namespace BarkCloud.Files.Tests.Features.Album.ListFileAlbumMemberships;

public sealed class AlbumMembershipContractTests
{
    private const long Owner = 131, Other = 239;

    [Fact]
    public async Task SqliteEnforcesOwnershipReadinessAndVisibilityAndPaginates()
    {
        var reads = new AsyncReadCounter();
        using var db = new SqliteFilesContext(reads);
        await Contract(db.Context, reads);
    }

    [PostgresFact]
    public async Task PostgreSqlEnforcesOwnershipReadinessAndVisibilityAndPaginates()
    {
        await using var db = await PostgresFilesDatabase.CreateAsync();
        var reads = new AsyncReadCounter();
        await using var context = db.CreateContext(reads);
        await Contract(context, reads);
    }

    [Theory]
    [InlineData(0, TokenType.Unknown, StatusCode.Unauthenticated)]
    [InlineData(Owner, TokenType.Service, StatusCode.PermissionDenied)]
    public async Task RequiresUserSession(long id, TokenType token, StatusCode expected)
    {
        Assert.Equal(nameof(TokenType.User), typeof(AlbumApiService).GetCustomAttribute<AuthorizeAttribute>()?.Policy);
        using var db = new SqliteFilesContext();
        var handler = new ListFileAlbumMembershipsHandler(new AlbumStorage(db.Context), UserContextFactory.Create(id, tokenType: token));
        var error = await Assert.ThrowsAsync<RpcException>(() => handler.Handle(new([], ""), default));
        Assert.Equal(expected, error.StatusCode);
    }

    [Fact]
    public async Task EmptyMalformedExcessiveOrInvalidCursorDoesNotReadTheDatabase()
    {
        var reads = new AsyncReadCounter();
        using var db = new SqliteFilesContext(reads);
        var handler = new ListFileAlbumMembershipsHandler(new AlbumStorage(db.Context), UserContextFactory.Create(Owner));
        reads.Reset();
        Assert.Empty((await handler.Handle(new([], ""), default)).Memberships);
        foreach (var bad in new ListFileAlbumMembershipsCommand[] {
            new(["?"], ""), new([Guid.Empty.ToString()], ""), new(Enumerable.Repeat(Guid.NewGuid().ToString(),201).ToArray(), ""),
            new([Guid.NewGuid().ToString()], "bad"), new([Guid.NewGuid().ToString()], $"1:{Guid.NewGuid():N}:{Guid.NewGuid():N}") })
        {
            var error = await Assert.ThrowsAsync<RpcException>(() => handler.Handle(bad, default));
            Assert.Equal(StatusCode.InvalidArgument, error.StatusCode);
        }
        Assert.Equal(0, reads.Count);
    }

    private static async Task Contract(FilesContext db, AsyncReadCounter reads)
    {
        var now = DateTime.UtcNow;
        FileBlob Blob(params long[] uploaders) {
            var f = new FileBlob { Id = Guid.NewGuid(), Uploaders = [..uploaders], CreatedAt = now, UploadedAt = now,
                Etag = "test", StorageProfileId = "test", Type = UploadFileType.CloudFile, MediaKind = MediaKind.Photo };
            db.UploadedFiles.Add(f); return f;
        }
        DomainAlbum Album(long owner) {
            var a = new DomainAlbum { Id = Guid.NewGuid(), OwnerId = owner, Name = Guid.NewGuid().ToString(), CreatedAt = now, UpdatedAt = now };
            db.Albums.Add(a); return a;
        }
        void Item(DomainAlbum album, FileBlob f, long owner) =>
            db.AlbumItems.Add(new AlbumItem { Id = Guid.NewGuid(), AlbumId = album.Id, FileId = f.Id, OwnerId = owner, AddedAt = now });
        void Entry(FileBlob f, bool trashed, long owner) =>
            db.CloudFileEntries.Add(new CloudFileEntry { Id = Guid.NewGuid(), DirectoryId = CloudHierarchyStorage.RootDirectoryId, OwnerId = owner,
                FileId = f.Id, Name = Guid.NewGuid().ToString(), CreatedAt = now, IsDeleted = trashed });

        var shared = Blob(Owner, Other); var foreign = Blob(Other); var trash = Blob(Owner);
        var notReady = Blob(Owner); notReady.Etag = ""; var document = Blob(Owner); document.MediaKind = MediaKind.Document;
        var own = Album(Owner); var other = Album(Other);
        Entry(shared, true, Owner); Entry(shared, false, Owner);
        Entry(trash, true, Owner); Entry(trash, false, Other);
        foreach (var f in new[]{foreign, trash, notReady, document}) Item(own, f, Owner);
        Item(other, shared, Other);
        // Inconsistent denormalized owner on a link must not confer access to the other person's album.
        Item(Album(Other), shared, Owner); Item(Album(Owner), shared, Other);
        var expected = new HashSet<string>();
        for (int i = 0; i < 503; i++) { var a = Album(Owner); Item(a, shared, Owner); expected.Add(a.Id.ToString()); }
        await db.SaveChangesAsync(); db.ChangeTracker.Clear();
        var ids = new[] {shared.Id, shared.Id, foreign.Id, trash.Id, notReady.Id, document.Id, Guid.NewGuid()}.Select(x=>x.ToString()).ToArray();
        var storage = new AlbumStorage(db);
        var handler = new ListFileAlbumMembershipsHandler(storage, UserContextFactory.Create(Owner));
        reads.Reset();
        var first = await handler.Handle(new(ids, ""), default);
        Assert.Equal(500, first.Memberships.Count); Assert.NotEmpty(first.NextPageToken);
        var last = await handler.Handle(new(ids, first.NextPageToken), default);
        Assert.Equal(3, last.Memberships.Count); Assert.Empty(last.NextPageToken); Assert.Equal(2, reads.Count);
        var rows = first.Memberships.Concat(last.Memberships).ToArray();
        Assert.All(rows, x => Assert.Equal(shared.Id.ToString(), x.FileId));
        Assert.True(expected.SetEquals(rows.Select(x=>x.AlbumId)));
        var otherHandler = new ListFileAlbumMembershipsHandler(storage, UserContextFactory.Create(Other));
        var otherRows = await otherHandler.Handle(new(ids, ""), default);
        Assert.Equal(other.Id.ToString(), Assert.Single(otherRows.Memberships).AlbumId);
    }
}
