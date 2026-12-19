using BarkCloud.Files.Domain;
using BarkCloud.Files.Persistence;
using BarkCloud.Files.Services;
using BarkCloud.Files.Tests._Helpers;
using BarkCloud.GrpcServer.Settings;
using BarkCloud.Shared.Exceptions.Files;
using Microsoft.EntityFrameworkCore;

namespace BarkCloud.Files.Tests.Services;

public class PlaylistReorderTests
{
    [Fact]
    public async Task ValidatesBeforeMutationKeepsFirstOccurrenceAndUpdatesEvenForEmptyOrUnchanged()
    {
        using var db = new SqliteFilesContext();
        var ctx = db.Context;
        var music = new MusicLibraryService(ctx, new UploadedFilesStorage(ctx), new Mock<ITempFilesStorage>().Object,
            UserContextFactory.Create(42), new RunSettings { Host = "http://localhost", Http1Port = 7026 }, TestConfiguration.Empty());
        var old = new DateTime(2025, 1, 1, 0, 0, 0, DateTimeKind.Utc);
        MusicPlaylist Playlist(string name, long owner) => new() { Id = Guid.NewGuid(), Name = name, OwnerId = owner, CreatedAt = old, UpdatedAt = old };
        var list = Playlist("list", 42); var empty = Playlist("empty", 42); var foreign = Playlist("foreign", 7);
        ctx.MusicPlaylists.AddRange(list, empty, foreign);
        var initial = Enumerable.Range(1, 3).Select(i => new MusicPlaylistItem
        {
            Id = Guid.NewGuid(), OwnerId = 42, PlaylistId = list.Id, FileId = Guid.NewGuid(), Position = i, AddedAt = old
        }).ToArray();
        ctx.MusicPlaylistItems.AddRange(initial);
        await ctx.SaveChangesAsync();
        var a = initial[0].FileId; var b = initial[1].FileId; var c = initial[2].FileId;
        foreach (var bad in new[] { new[] { c, b, b }, new[] { c, b, Guid.NewGuid() } })
        {
            Func<Task> action = () => music.ReorderPlaylistTracks(list.Id, bad, default);
            await action.Should().ThrowAsync<CloudAccessDeniedException>();
            initial.Select(i => i.Position).Should().Equal(1, 2, 3);
            ctx.ChangeTracker.HasChanges().Should().BeFalse();
        }
        Func<Task> forbidden = () => music.ReorderPlaylistTracks(foreign.Id, [], default);
        await forbidden.Should().ThrowAsync<CloudAccessDeniedException>();

        await music.ReorderPlaylistTracks(list.Id, [c, c, a, c, b, a], default);
        var persisted = await ctx.MusicPlaylistItems.AsNoTracking().OrderBy(x => x.Position).ToListAsync();
        persisted.Select(x => x.FileId).Should().Equal(c, a, b);
        persisted.Select(x => x.Position).Should().Equal(1, 2, 3);
        list.UpdatedAt = old;
        await ctx.SaveChangesAsync();
        await music.ReorderPlaylistTracks(list.Id, [c, a, b], default);
        await music.ReorderPlaylistTracks(empty.Id, [], default);
        (await ctx.MusicPlaylists.AsNoTracking().Where(x => x.OwnerId == 42).ToListAsync())
            .Should().OnlyContain(x => x.UpdatedAt > old);
    }
}
