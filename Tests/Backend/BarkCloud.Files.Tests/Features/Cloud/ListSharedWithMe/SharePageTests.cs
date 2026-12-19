using BarkCloud.Files.Domain;
using BarkCloud.Files.Features.Cloud.ListMyOutgoingSharesAll;
using BarkCloud.Files.Features.Cloud.ListSharedWithMe;
using BarkCloud.Files.Persistence;
using BarkCloud.Files.Tests._Helpers;
using BarkCloud.GrpcServer.Settings;

namespace BarkCloud.Files.Tests.Features.Cloud.ListSharedWithMe;

public class SharePageTests
{
    [Fact]
    public async Task BatchesFilesButKeepsGrantOrderCursorAndEachHandlersVisibility()
    {
        var reads = new AsyncReadCounter();
        using var db = new SqliteFilesContext(reads);
        // SQLite stores UUIDs as uppercase text; production uses PostgreSQL uuid.
        // A numeric boundary UUID keeps its pre-existing string cursor provider-neutral here.
        await CheckPage(db.Context, reads, Guid.Parse("00000000-0000-0000-0000-000000000042"));
    }

    [PostgresFact]
    public async Task BatchesFilesButKeepsGrantOrderCursorAndEachHandlersVisibilityOnPostgres()
    {
        var reads = new AsyncReadCounter();
        await using var db = await PostgresFilesDatabase.CreateAsync();
        await using var context = db.CreateContext(reads);
        await CheckPage(context, reads, Guid.Parse("abcde123-aaaa-bbbb-cccc-001122334455"));
    }

    private static async Task CheckPage(FilesContext context, AsyncReadCounter reads, Guid cursorId)
    {
        var files = new UploadedFilesStorage(context);
        var grants = new GrantStorage(context);
        var settings = new RunSettings { Host = "http://localhost", Http1Port = 7026 };
        var config = TestConfiguration.Empty();
        var now = new DateTime(2025, 1, 1, 0, 0, 0, DateTimeKind.Utc);
        BarkCloud.Files.Domain.UploadFile File(bool ready) => new() { Id = Guid.NewGuid(), CreatedAt = now, UploadedAt = ready ? now : null, Etag = "etag" };
        FileGrant Grant(Guid fileId, long target, int time) => new()
        {
            Id = Guid.NewGuid(), OwnerId = 42, RecipientId = target, FileId = fileId, CreatedAt = now.AddSeconds(time)
        };
        var live = File(true); var pending = File(false); var trash = File(true);
        context.UploadedFiles.AddRange(live, pending, trash);
        context.CloudFileEntries.Add(new CloudFileEntry
        {
            Id = Guid.NewGuid(), OwnerId = 42, DirectoryId = Guid.NewGuid(), FileId = trash.Id,
            IsDeleted = true, Name = "trash", CreatedAt = now
        });
        var gone = Grant(Guid.NewGuid(), 7, 5); var notReady = Grant(pending.Id, 7, 4);
        notReady.Id = cursorId;
        var a = Grant(live.Id, 8, 3); var b = Grant(live.Id, 7, 2); var c = Grant(trash.Id, 7, 1);
        context.FileGrants.AddRange(gone, notReady, a, b, c);
        await context.SaveChangesAsync();

        var sent = new ListMyOutgoingSharesAllCommandHandler(grants, files, UserContextFactory.Create(42), settings, config);
        reads.Reset();
        var first = await sent.Handle(new() { Limit = 2 }, default);
        first.Items.Should().BeEmpty();
        first.NextCursorGrantId.Should().Be(notReady.Id.ToString());
        reads.Count.Should().Be(3);

        reads.Reset();
        var next = await sent.Handle(new() { Limit = 3, CursorSharedAt = first.NextCursorSharedAt.ToDateTime(),
            CursorGrantId = notReady.Id }, default);
        next.Items.Select(x => x.GrantId).Should().Equal(a.Id.ToString(), b.Id.ToString(), c.Id.ToString());
        next.Items.Select(x => x.RecipientUserId).Should().Equal(8L, 7L, 7L);
        reads.Count.Should().Be(3);

        var incoming = new ListSharedWithMeCommandHandler(grants, files, UserContextFactory.Create(7), settings, config);
        reads.Reset();
        var mine = await incoming.Handle(new() { Limit = 60 }, default);
        mine.Items.Select(x => x.GrantId).Should().Equal(b.Id.ToString());
        reads.Count.Should().Be(3);
        reads.Reset();
        var empty = await incoming.Handle(new() { CursorSharedAt = now.AddDays(-1), CursorGrantId = b.Id }, default);
        empty.Items.Should().BeEmpty();
        reads.Count.Should().Be(1);
    }
}
