using BarkCloud.Files.Domain;
using BarkCloud.Files.Persistence;
using BarkCloud.Files.Services;
using BarkCloud.Files.Tests._Helpers;
using BarkCloud.GrpcServer.Settings;

namespace BarkCloud.Files.Tests.Services;

public class PlaylistPageTests
{
    [Fact]
    public async Task UsesBoundedQueriesAndPreservesCoverFallbackCountsAndCursor()
    {
        var reads = new AsyncReadCounter();
        using var db = new SqliteFilesContext(reads);
        // SQLite stores UUIDs as uppercase text; production uses PostgreSQL uuid.
        // A numeric boundary UUID keeps its pre-existing string cursor provider-neutral here.
        await CheckPage(db.Context, reads, Guid.Parse("00000000-0000-0000-0000-000000000042"));
    }

    [PostgresFact]
    public async Task UsesBoundedQueriesAndPreservesCoverFallbackCountsAndCursorOnPostgres()
    {
        var reads = new AsyncReadCounter();
        await using var db = await PostgresFilesDatabase.CreateAsync();
        await using var context = db.CreateContext(reads);
        await CheckPage(context, reads, Guid.Parse("abcde123-aaaa-bbbb-cccc-001122334455"));
    }

    private static async Task CheckPage(FilesContext ctx, AsyncReadCounter reads, Guid cursorId)
    {
        var music = new MusicLibraryService(ctx, new UploadedFilesStorage(ctx), new Mock<ITempFilesStorage>().Object,
            UserContextFactory.Create(42), new RunSettings { Host = "http://localhost", Http1Port = 7026 }, TestConfiguration.Empty());
        var now = new DateTime(2025, 4, 2, 0, 0, 0, DateTimeKind.Utc);
        MusicPlaylist Playlist(string name, int hour, long owner, Guid? cover) => new()
        {
            Id = Guid.NewGuid(), Name = name, OwnerId = owner, CoverFileId = cover, CreatedAt = now, UpdatedAt = now.AddHours(hour)
        };
        var custom = Guid.NewGuid(); var missingCover = Guid.NewGuid();
        var onlyTrash = Guid.NewGuid(); var liveAndTrash = Guid.NewGuid(); var noEntry = Guid.NewGuid();
        var empty = Playlist("empty", 3, 42, custom);
        var list = Playlist("tracks", 2, 42, missingCover);
        list.Id = cursorId;
        var later = Playlist("next", 1, 42, null);
        ctx.MusicPlaylists.AddRange(empty, list, later, Playlist("foreign", 4, 9, null));
        foreach (var id in new[] { onlyTrash, liveAndTrash })
            ctx.UploadedFiles.Add(new UploadFile { Id = id, CreatedAt = now, Etag = "ok", UploadedAt = now });
        void Entry(Guid id, bool deleted, long owner) => ctx.CloudFileEntries.Add(new CloudFileEntry {
            Id = Guid.NewGuid(), FileId = id, DirectoryId = Guid.NewGuid(), Name = "entry", OwnerId = owner, IsDeleted = deleted, CreatedAt = now });
        Entry(onlyTrash, true, 42); Entry(onlyTrash, false, 9);
        Entry(liveAndTrash, true, 42); Entry(liveAndTrash, false, 42);
        void Add(Guid file, int position, int order) => ctx.MusicPlaylistItems.Add(new MusicPlaylistItem {
            Id = Guid.NewGuid(), PlaylistId = list.Id, OwnerId = 42, FileId = file, AddedAt = now.AddSeconds(order), Position = position });
        Add(liveAndTrash, 1, 2); Add(onlyTrash, 1, 1); Add(noEntry, 3, 0);
        Guid Preview(Guid file, int width) {
            var id = Guid.NewGuid();
            ctx.FilePreviews.Add(new FilePreview { Id = Guid.NewGuid(), OriginalFileId = file, PreviewFileId = id, TargetWidth = width, CreatedAt = now });
            return id;
        }
        Preview(onlyTrash, 256); var wide = Preview(onlyTrash, 768);
        Preview(missingCover, 0); var customId = Preview(custom, 512);
        await ctx.SaveChangesAsync();

        reads.Reset();
        var page = await music.ListPlaylists(2, null, null, default);
        reads.Count.Should().Be(4);
        page.Items.Select(x => x.Name).Should().Equal("empty", "tracks");
        page.Items[0].CoverPreviewUrl.Should().EndWith(customId.ToString());
        page.Items[0].ItemsCount.Should().Be(0);
        page.Items[1].CoverPreviewUrl.Should().EndWith(wide.ToString());
        page.Items[1].ItemsCount.Should().Be(2);
        page.Items[1].CanReorder.Should().BeTrue();
        page.NextCursorPlaylistId.Should().Be(list.Id.ToString());

        var next = await music.ListPlaylists(2, page.NextCursorUpdatedAt.ToDateTime(), list.Id, default);
        next.Items.Select(x => x.Id).Should().Equal(later.Id.ToString());
        reads.Reset();
        var none = await music.ListPlaylists(2, now.AddDays(-1), later.Id, default);
        none.Items.Should().BeEmpty();
        reads.Count.Should().Be(1);

        var one = await music.UpdatePlaylist(list.Id, null, null, false, null, default);
        one.CoverPreviewUrl.Should().Be(page.Items[1].CoverPreviewUrl);
        one.ItemsCount.Should().Be(page.Items[1].ItemsCount);
    }
}
