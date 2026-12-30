using BarkCloud.Files.Domain;
using BarkCloud.Files.Features.Cloud.ListDirectoryDetailed;
using BarkCloud.Files.Persistence;
using BarkCloud.Files.Tests._Helpers;
using BarkCloud.GrpcServer.Settings;
using BarkCloud.Shared.Exceptions.Files;

using Microsoft.Extensions.Logging.Abstractions;

using DirectoryNotFoundException = BarkCloud.Shared.Exceptions.Files.DirectoryNotFoundException;
using UploadFileEntity = BarkCloud.Files.Domain.UploadFile;

namespace BarkCloud.Files.Tests.Features.Cloud.ListDirectoryDetailed;

public class ListDirectoryDetailedCommandHandlerTests
{
    private const long OwnerId = 42;
    private readonly Mock<ICloudHierarchyStorage> _storage = new();
    private readonly Mock<IUploadedFilesStorage> _files = new();

    private ListDirectoryDetailedCommandHandler CreateSut() => new(
        _storage.Object, _files.Object, new Mock<IFileMetadataStorage>().Object,
        UserContextFactory.Create(OwnerId),
        new RunSettings { Host = "http://localhost", Http1Port = 7026 }, TestConfiguration.Empty(),
        NullLogger<ListDirectoryDetailedCommandHandler>.Instance);

    [Fact]
    public async Task Handle_DirNotFound_Throws()
    {
        var id = Guid.NewGuid();
        _storage.Setup(s => s.GetDirectoryAsNoTracking(id, It.IsAny<CancellationToken>())).ReturnsAsync((CloudDirectory?)null);

        var act = () => CreateSut().Handle(new ListDirectoryDetailedCommand { DirectoryId = id }, default);

        await act.Should().ThrowAsync<DirectoryNotFoundException>();
    }

    [Fact]
    public async Task Handle_Root_HidesEntriesWithoutReadyFile()
    {
        var liveFile = Guid.NewGuid();
        var orphanFile = Guid.NewGuid();
        _storage.Setup(s => s.ListSubdirectories(OwnerId, null, It.IsAny<CancellationToken>()))
            .ReturnsAsync(new List<CloudDirectory>());
        _storage.Setup(s => s.ListFilesInDirectoryPage(
                OwnerId, CloudHierarchyStorage.RootDirectoryId, null, null, 50, It.IsAny<CancellationToken>()))
            .ReturnsAsync(new List<CloudFileEntry>
            {
                new() { Id = Guid.NewGuid(), OwnerId = OwnerId, FileId = liveFile, Name = "live.jpg" },
                new() { Id = Guid.NewGuid(), OwnerId = OwnerId, FileId = orphanFile, Name = "orphan.jpg" },
            });
        _files.Setup(s => s.GetFiles(It.IsAny<List<Guid>>()))
            .ReturnsAsync(new List<UploadFileEntity> { new() { Id = liveFile, MediaKind = MediaKind.Photo } });
        _files.Setup(s => s.GetPreviewsForFiles(It.IsAny<IEnumerable<Guid>>(), It.IsAny<CancellationToken>()))
            .ReturnsAsync(new Dictionary<Guid, List<FilePreview>>());

        var response = await CreateSut().Handle(new ListDirectoryDetailedCommand { DirectoryId = null }, default);

        response.Files.Should().ContainSingle();
        response.Files[0].File.Id.Should().Be(liveFile.ToString());
    }

    [Fact]
    public async Task Handle_ReturnsCursorWhenStorageHasAnotherPage()
    {
        var first = new CloudFileEntry
        {
            Id = Guid.NewGuid(), OwnerId = OwnerId, FileId = Guid.NewGuid(), Name = "a.txt"
        };
        var second = new CloudFileEntry
        {
            Id = Guid.NewGuid(), OwnerId = OwnerId, FileId = Guid.NewGuid(), Name = "b.txt"
        };
        _storage.Setup(s => s.ListSubdirectories(OwnerId, null, It.IsAny<CancellationToken>()))
            .ReturnsAsync([]);
        _storage.Setup(s => s.ListFilesInDirectoryPage(
                OwnerId, CloudHierarchyStorage.RootDirectoryId, null, null, 1, It.IsAny<CancellationToken>()))
            .ReturnsAsync([first, second]);
        _files.Setup(s => s.GetFiles(It.IsAny<List<Guid>>()))
            .ReturnsAsync([new UploadFileEntity { Id = first.FileId, MediaKind = MediaKind.Other }]);
        _files.Setup(s => s.GetPreviewsForFiles(It.IsAny<IEnumerable<Guid>>(), It.IsAny<CancellationToken>()))
            .ReturnsAsync(new Dictionary<Guid, List<FilePreview>>());

        var response = await CreateSut().Handle(new ListDirectoryDetailedCommand { Limit = 1 }, default);

        response.Files.Should().ContainSingle();
        response.Files[0].Entry.Name.Should().Be("a.txt");
        response.NextCursorName.Should().Be("a.txt");
        response.NextCursorEntryId.Should().Be(first.Id.ToString());
    }

    [Fact]
    public async Task Handle_CompactContinuation_SkipsSubdirsAndPreviewsAndAllowsLargerPage()
    {
        var cursorId = Guid.NewGuid();
        var entry = new CloudFileEntry
        {
            Id = Guid.NewGuid(), OwnerId = OwnerId, FileId = Guid.NewGuid(), Name = "b.jpg"
        };
        _storage.Setup(s => s.ListFilesInDirectoryPage(
                OwnerId, CloudHierarchyStorage.RootDirectoryId, "a.jpg", cursorId, 1000, It.IsAny<CancellationToken>()))
            .ReturnsAsync([entry]);
        _files.Setup(s => s.GetFiles(It.IsAny<List<Guid>>()))
            .ReturnsAsync([new UploadFileEntity { Id = entry.FileId, Size = 7, MediaKind = MediaKind.Photo }]);

        var response = await CreateSut().Handle(new ListDirectoryDetailedCommand
        {
            Limit = 5000, CursorName = "a.jpg", CursorEntryId = cursorId, Compact = true
        }, default);

        response.Subdirs.Should().BeEmpty();
        response.Files.Should().ContainSingle();
        response.Files[0].File.FileSize.Should().Be(7);
        response.Files[0].File.FileUrl.Should().BeEmpty();
        _storage.Verify(s => s.ListSubdirectories(It.IsAny<long>(), It.IsAny<Guid?>(), It.IsAny<CancellationToken>()),
            Times.Never);
        _files.Verify(s => s.GetPreviewsForFiles(It.IsAny<IEnumerable<Guid>>(), It.IsAny<CancellationToken>()),
            Times.Never);
    }

    [Fact]
    public async Task Handle_CompactFirstPage_ReturnsSubdirs()
    {
        _storage.Setup(s => s.ListSubdirectories(OwnerId, null, It.IsAny<CancellationToken>()))
            .ReturnsAsync([new CloudDirectory { Id = Guid.NewGuid(), OwnerId = OwnerId, Name = "Фото" }]);
        _storage.Setup(s => s.ListFilesInDirectoryPage(
                OwnerId, CloudHierarchyStorage.RootDirectoryId, null, null, 1000, It.IsAny<CancellationToken>()))
            .ReturnsAsync([]);

        var response = await CreateSut().Handle(new ListDirectoryDetailedCommand { Limit = 1000, Compact = true },
            default);

        response.Subdirs.Should().ContainSingle(d => d.Name == "Фото");
    }

    [Fact]
    public async Task Handle_SavedView_OrdersFilesAndFoldersAndReturnsSettings()
    {
        var now = DateTime.UtcNow;
        var older = new CloudDirectory { Id = Guid.NewGuid(), OwnerId = OwnerId, Name = "a", CreatedAt = now.AddDays(-1) };
        var newer = new CloudDirectory { Id = Guid.NewGuid(), OwnerId = OwnerId, Name = "b", CreatedAt = now };
        var entry = new CloudFileEntry { Id = Guid.NewGuid(), OwnerId = OwnerId, FileId = Guid.NewGuid(), Name = "x.jpg" };
        var takenAt = new DateTime(2020, 1, 2, 3, 4, 5, DateTimeKind.Utc);
        var next = FileSortCursor.ForDate(FileSort.TakenAt, true, takenAt, entry.Id);
        _storage.Setup(s => s.GetDirectoryView(OwnerId, CloudHierarchyStorage.RootDirectoryId, It.IsAny<CancellationToken>()))
            .ReturnsAsync(new DirectoryViewSettings { Mode = DirectoryViewMode.Grid, Sort = FileSort.TakenAt, SortDescending = true });
        _storage.Setup(s => s.ListSubdirectories(OwnerId, null, It.IsAny<CancellationToken>())).ReturnsAsync([older, newer]);
        _storage.Setup(s => s.ListFilesInDirectorySorted(
                OwnerId, CloudHierarchyStorage.RootDirectoryId, FileSort.TakenAt, true, It.IsAny<FileSortCursor?>(), 50, It.IsAny<CancellationToken>()))
            .ReturnsAsync(new SortedPage<SortedFileEntry>([new SortedFileEntry(entry, takenAt)], next));
        _files.Setup(s => s.GetFiles(It.IsAny<List<Guid>>()))
            .ReturnsAsync([new UploadFileEntity { Id = entry.FileId, MediaKind = MediaKind.Photo }]);
        _files.Setup(s => s.GetPreviewsForFiles(It.IsAny<IEnumerable<Guid>>(), It.IsAny<CancellationToken>()))
            .ReturnsAsync(new Dictionary<Guid, List<FilePreview>>());

        var response = await CreateSut().Handle(new ListDirectoryDetailedCommand { UseSavedView = true }, default);

        response.View.Mode.Should().Be(BarkCloud.Proto.Files.DirectoryViewMode.DirectoryViewGrid);
        response.View.Sort.Should().Be(BarkCloud.Proto.Files.FileSort.TakenAt);
        response.Subdirs.Select(x => x.Name).Should().Equal("b", "a");
        response.Files.Single().TakenAt.ToDateTime().Should().Be(takenAt);
        response.NextCursorName.Should().BeEmpty();

        // Следующая страница: порядок берётся из курсора, даже если сохранённые настройки уже другие.
        await CreateSut().Handle(new ListDirectoryDetailedCommand { Cursor = response.NextCursor }, default);
        _storage.Verify(s => s.ListFilesInDirectorySorted(
            OwnerId, CloudHierarchyStorage.RootDirectoryId, FileSort.TakenAt, true,
            It.Is<FileSortCursor?>(c => c != null && c.Id == entry.Id && c.DateKey() == takenAt), 50, It.IsAny<CancellationToken>()));
    }

    [Theory]
    [InlineData("не base64")]
    [InlineData("e30")]
    public async Task Handle_BrokenCursor_Throws(string cursor)
    {
        var act = () => CreateSut().Handle(new ListDirectoryDetailedCommand { Cursor = cursor }, default);

        await act.Should().ThrowAsync<FileSortInvalidException>();
    }
}
