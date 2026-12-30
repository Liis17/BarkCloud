using BarkCloud.Files.Domain;
using BarkCloud.Files.Persistence;
using BarkCloud.Files.Services;
using BarkCloud.Files.Tests._Helpers;
using BarkCloud.GrpcServer.Settings;
using BarkCloud.Shared.Exceptions.Files;

using Microsoft.EntityFrameworkCore;

namespace BarkCloud.Files.Tests.Persistence;

/// <summary>
/// Сортированные листинги на настоящем PostgreSQL: регулярное выражение расширения, NULL в датах
/// и постраничный обход при совпадающих ключах SQLite не подтверждает.
/// </summary>
public sealed class FileSortPostgresTests
{
    private const long Owner = 42;
    private static readonly DateTime Day = new(2026, 5, 10, 12, 0, 0, DateTimeKind.Utc);

    [PostgresTheory]
    [InlineData(FileSort.Name, new[] { "a.jpg", "b.jpg", "c.PNG", "d.mp3", "e.mp4", "f.pdf", "g", "h.docx" })]
    [InlineData(FileSort.UploadedAt, new[] { "h.docx", "g", "f.pdf", "e.mp4", "d.mp3", "c.PNG", "b.jpg", "a.jpg" })]
    // a.jpg снят раньше всех, e.mp4 позже всех; у остальных даты создания нет — берётся дата загрузки.
    [InlineData(FileSort.TakenAt, new[] { "a.jpg", "h.docx", "g", "f.pdf", "d.mp3", "c.PNG", "b.jpg", "e.mp4" })]
    // аудио, видео, документ (docx, pdf), файл, фото (jpg, png)
    [InlineData(FileSort.Type, new[] { "d.mp3", "e.mp4", "h.docx", "f.pdf", "g", "a.jpg", "b.jpg", "c.PNG" })]
    public async Task Directory_PagesInOrderBothWays(FileSort sort, string[] ascending)
    {
        await using var database = await PostgresFilesDatabase.CreateAsync();
        await SeedDirectory(database);
        await using var context = database.CreateContext();
        var storage = new CloudHierarchyStorage(context);

        (await WalkDirectory(storage, sort, descending: false, limit: 3)).Should().Equal(ascending);
        (await WalkDirectory(storage, sort, descending: true, limit: 3)).Should().Equal(ascending.Reverse());
    }

    [PostgresTheory]
    [InlineData(FileSort.UploadedAt)]
    [InlineData(FileSort.TakenAt)]
    public async Task EqualDates_ArePagedWithoutGapsOrDuplicates(FileSort sort)
    {
        await using var database = await PostgresFilesDatabase.CreateAsync();
        await using (var seed = database.CreateContext())
        {
            for (var i = 0; i < 7; i++)
                AddFile(seed, $"{i}.jpg", MediaKind.Photo, Day, takenAt: i % 2 == 0 ? Day : null);
            await seed.SaveChangesAsync();
        }

        await using var context = database.CreateContext();
        var directory = new CloudHierarchyStorage(context);
        var media = new UploadedFilesStorage(context);
        foreach (var descending in new[] { false, true })
        {
            (await WalkDirectory(directory, sort, descending, limit: 1)).Should().OnlyHaveUniqueItems().And.HaveCount(7);
            (await WalkMedia(media, sort, descending, limit: 2)).Should().OnlyHaveUniqueItems().And.HaveCount(7);
        }
    }

    [PostgresFact]
    public async Task Media_SortsByTakenDateWithUploadDateFallback()
    {
        await using var database = await PostgresFilesDatabase.CreateAsync();
        await using (var seed = database.CreateContext())
        {
            AddFile(seed, "old-shot.jpg", MediaKind.Photo, Day, takenAt: Day.AddYears(-3));
            AddFile(seed, "no-date.jpg", MediaKind.Photo, Day.AddDays(-1), takenAt: null);
            AddFile(seed, "fresh-shot.jpg", MediaKind.Photo, Day.AddDays(-9), takenAt: Day.AddDays(3));
            AddFile(seed, "clip.mp4", MediaKind.Video, Day, takenAt: Day);
            await seed.SaveChangesAsync();
        }

        await using var context = database.CreateContext();
        var storage = new UploadedFilesStorage(context);
        (await WalkMedia(storage, FileSort.TakenAt, descending: true, limit: 1))
            .Should().Equal("fresh-shot.jpg", "no-date.jpg", "old-shot.jpg");
        (await WalkMedia(storage, FileSort.UploadedAt, descending: false, limit: 1))
            .Should().Equal("fresh-shot.jpg", "no-date.jpg", "old-shot.jpg");

        var unsupported = () => storage.ListUserMediaSorted(Owner, MediaKind.Photo, FileSort.Type, false, null, 1);
        await unsupported.Should().ThrowAsync<FileSortInvalidException>();
    }

    [PostgresFact]
    public async Task Tracks_SortByDisplayedTitle()
    {
        await using var database = await PostgresFilesDatabase.CreateAsync();
        await using (var seed = database.CreateContext())
        {
            AddFile(seed, "zz.mp3", MediaKind.Audio, Day, takenAt: null, audioTitle: "Alpha");
            AddFile(seed, "bravo.mp3", MediaKind.Audio, Day.AddDays(1), takenAt: null, audioTitle: "  ");
            AddFile(seed, "charlie.mp3", MediaKind.Audio, Day.AddDays(-1), takenAt: null);
            AddFile(seed, "charlie 2.mp3", MediaKind.Audio, Day.AddDays(-2), takenAt: null);
            AddFile(seed, "delta", MediaKind.Audio, Day.AddDays(-3), takenAt: null);
            await seed.SaveChangesAsync();
        }

        await using var context = database.CreateContext();
        var tempFiles = new Mock<ITempFilesStorage>();
        tempFiles.Setup(x => x.CreateTempFilesBatchAsync(It.IsAny<List<Guid>>(), It.IsAny<DateTime?>(), It.IsAny<CancellationToken>()))
            .ReturnsAsync([]);
        var music = new MusicLibraryService(context, new UploadedFilesStorage(context), tempFiles.Object,
            UserContextFactory.Create(Owner), new RunSettings { Host = "http://localhost", Http1Port = 7026 }, TestConfiguration.Empty());

        async Task<List<string>> Walk(FileSort sort, bool descending)
        {
            var titles = new List<string>();
            var cursor = "";
            do
            {
                var page = await music.ListTracks(null, 1, null, null, default, sort, descending, cursor);
                titles.AddRange(page.Items.Select(x => x.Title));
                cursor = page.NextCursor;
            } while (cursor.Length > 0 && titles.Count < 10);
            return titles;
        }

        (await Walk(FileSort.Name, false)).Should().Equal("Alpha", "bravo", "charlie", "charlie 2", "delta");
        (await Walk(FileSort.Name, true)).Should().Equal("delta", "charlie 2", "charlie", "bravo", "Alpha");
        (await Walk(FileSort.UploadedAt, false)).Should().Equal("delta", "charlie 2", "charlie", "Alpha", "bravo");
        (await Walk(FileSort.UploadedAt, true)).Should().Equal("bravo", "Alpha", "charlie", "charlie 2", "delta");
        var unsupported = () => Walk(FileSort.TakenAt, false);
        await unsupported.Should().ThrowAsync<FileSortInvalidException>();
    }

    [PostgresFact]
    public async Task DirectoryView_IsSavedPerFolderAndSurvivesConcurrentFirstSave()
    {
        await using var database = await PostgresFilesDatabase.CreateAsync();
        var folder = Guid.NewGuid();
        DirectoryViewSettings View(Guid directory, DirectoryViewMode mode, FileSort sort) => new()
        {
            OwnerId = Owner, DirectoryId = directory, Mode = mode, Sort = sort, SortDescending = true
        };

        await Task.WhenAll(Enumerable.Range(0, 8).Select(async _ =>
        {
            await using var parallel = database.CreateContext();
            await new CloudHierarchyStorage(parallel).SaveDirectoryView(View(folder, DirectoryViewMode.List, FileSort.Type));
        }));

        await using var context = database.CreateContext();
        var storage = new CloudHierarchyStorage(context);
        await storage.SaveDirectoryView(View(folder, DirectoryViewMode.Grid, FileSort.TakenAt));
        await storage.SaveDirectoryView(View(CloudHierarchyStorage.RootDirectoryId, DirectoryViewMode.List, FileSort.Name));

        (await storage.GetDirectoryView(Owner, folder)).Should().BeEquivalentTo(View(folder, DirectoryViewMode.Grid, FileSort.TakenAt));
        (await storage.GetDirectoryView(Owner, CloudHierarchyStorage.RootDirectoryId))!.Sort.Should().Be(FileSort.Name);
        (await storage.GetDirectoryView(Owner + 1, folder)).Should().BeNull();

        await storage.RemoveDirectoryViews(Owner, [folder]);
        (await context.DirectoryViewSettings.Select(x => x.DirectoryId).ToListAsync())
            .Should().Equal(CloudHierarchyStorage.RootDirectoryId);
    }

    private static async Task SeedDirectory(PostgresFilesDatabase database)
    {
        await using var context = database.CreateContext();
        (string Name, MediaKind Kind, DateTime? TakenAt)[] files =
        [
            ("a.jpg", MediaKind.Photo, Day.AddYears(-5)),
            ("b.jpg", MediaKind.Photo, null),
            ("c.PNG", MediaKind.Photo, null),
            ("d.mp3", MediaKind.Audio, null),
            ("e.mp4", MediaKind.Video, Day.AddYears(1)),
            ("f.pdf", MediaKind.Document, null),
            ("g", MediaKind.Other, null),
            ("h.docx", MediaKind.Document, null),
        ];
        for (var i = 0; i < files.Length; i++)
            AddFile(context, files[i].Name, files[i].Kind, Day.AddMinutes(-i), files[i].TakenAt);
        await context.SaveChangesAsync();
    }

    private static void AddFile(
        FilesContext context, string name, MediaKind kind, DateTime createdAt, DateTime? takenAt, string? audioTitle = null)
    {
        var id = Guid.NewGuid();
        context.UploadedFiles.Add(new UploadFile
        {
            Id = id, Uploaders = [Owner], CreatedAt = createdAt, UploadedAt = createdAt, Etag = "etag",
            Type = UploadFileType.CloudFile, MediaKind = kind, Filename = name, StorageProfileId = "sort-test"
        });
        context.CloudFileEntries.Add(new CloudFileEntry
        {
            Id = Guid.NewGuid(), OwnerId = Owner, FileId = id, DirectoryId = CloudHierarchyStorage.RootDirectoryId,
            Name = name, CreatedAt = createdAt
        });
        if (takenAt is not null || audioTitle is not null)
            context.FileMetadata.Add(new FileMetadata
            {
                FileId = id, CreatedAt = createdAt, TakenAt = takenAt, AudioTitle = audioTitle
            });
    }

    // Курсор проходит через строку, как у клиента.
    private static async Task<List<string>> WalkDirectory(CloudHierarchyStorage storage, FileSort sort, bool descending, int limit)
    {
        var names = new List<string>();
        FileSortCursor? cursor = null;
        do
        {
            var page = await storage.ListFilesInDirectorySorted(
                Owner, CloudHierarchyStorage.RootDirectoryId, sort, descending, cursor, limit);
            names.AddRange(page.Items.Select(x => x.Entry.Name));
            cursor = page.Next is null ? null : FileSortCursor.Decode(page.Next.Encode(), sort);
        } while (cursor is not null && names.Count < 50);
        return names;
    }

    private static async Task<List<string>> WalkMedia(UploadedFilesStorage storage, FileSort sort, bool descending, int limit)
    {
        var names = new List<string>();
        FileSortCursor? cursor = null;
        do
        {
            var page = await storage.ListUserMediaSorted(Owner, MediaKind.Photo, sort, descending, cursor, limit);
            names.AddRange(page.Items.Select(x => x.File.Filename!));
            cursor = page.Next is null ? null : FileSortCursor.Decode(page.Next.Encode(), sort);
        } while (cursor is not null && names.Count < 50);
        return names;
    }
}
