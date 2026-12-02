using BarkCloud.Files.Domain;
using BarkCloud.Files.Features.DynamicFolder.ListDynamicFolderItems;
using BarkCloud.Files.Persistence;
using BarkCloud.Files.Tests._Helpers;
using BarkCloud.GrpcServer.Settings;

using Microsoft.Extensions.Logging.Abstractions;

using UploadFileEntity = BarkCloud.Files.Domain.UploadFile;

namespace BarkCloud.Files.Tests.Features.DynamicFolder;

public sealed class ListDynamicFolderItemsCommandHandlerTests
{
    private const long OwnerId = 42;
    private readonly Mock<IDynamicFolderStorage> _folders = new();
    private readonly Mock<IUploadedFilesStorage> _files = new();
    private readonly Mock<ICloudHierarchyStorage> _hierarchy = new();
    private readonly Mock<IFileMetadataStorage> _metadata = new();
    private readonly UploadFileEntity _photo = new() { Id = Guid.NewGuid(), MediaKind = MediaKind.Photo, CreatedAt = DateTime.UtcNow };
    private readonly UploadFileEntity _video = new() { Id = Guid.NewGuid(), MediaKind = MediaKind.Video, CreatedAt = DateTime.UtcNow };

    public ListDynamicFolderItemsCommandHandlerTests()
    {
        _files.Setup(s => s.GetPreviewsForFiles(It.IsAny<IEnumerable<Guid>>(), It.IsAny<CancellationToken>()))
            .ReturnsAsync(new Dictionary<Guid, List<FilePreview>>());
        _files.Setup(s => s.GetPlaceholdersForFiles(It.IsAny<IEnumerable<Guid>>(), It.IsAny<CancellationToken>()))
            .ReturnsAsync(new Dictionary<Guid, FilePlaceholder>());
        _metadata.Setup(s => s.GetForFiles(It.IsAny<IReadOnlyCollection<Guid>>(), It.IsAny<CancellationToken>()))
            .ReturnsAsync(new Dictionary<Guid, FileMetadata> { [_video.Id] = new() { FileId = _video.Id, DurationSeconds = 125 } });
    }

    [Fact]
    public async Task DuplicateFolder_ReturnsFolderPathOfEachEntryAndVideoDuration()
    {
        var musicDir = Guid.NewGuid();
        var older = Entry(_photo.Id, CloudHierarchyStorage.RootDirectoryId, DateTime.UtcNow.AddDays(-1));
        var newer = Entry(_photo.Id, musicDir, DateTime.UtcNow);
        _folders.Setup(s => s.ListDuplicateItemsPage(OwnerId, false, null, null, 50, It.IsAny<CancellationToken>()))
            .ReturnsAsync([new DuplicateFileItem(_photo, "hash"), new DuplicateFileItem(_video, "hash")]);
        _hierarchy.Setup(s => s.GetLiveEntriesForFiles(OwnerId, It.IsAny<IReadOnlyCollection<Guid>>(), It.IsAny<CancellationToken>()))
            .ReturnsAsync([older, newer]);
        _hierarchy.Setup(s => s.GetDirectoryPaths(OwnerId, It.IsAny<IReadOnlyCollection<Guid>>(), It.IsAny<CancellationToken>()))
            .ReturnsAsync(new Dictionary<Guid, string> { [CloudHierarchyStorage.RootDirectoryId] = "/", [musicDir] = "/Музыка" });

        var response = await CreateSut().Handle(
            new ListDynamicFolderItemsCommand { FolderId = SystemDynamicFolders.KeyDuplicateFiles, Limit = 50 }, default);

        var photo = response.Items.Single(i => i.File.Id == _photo.Id.ToString());
        photo.EntryIds.Should().Equal(newer.Id.ToString(), older.Id.ToString());
        photo.EntryDirPaths.Should().Equal("/Музыка", "/");
        response.Items.Single(i => i.File.Id == _video.Id.ToString()).File.VideoMeta.DurationSeconds.Should().Be(125);
    }

    [Fact]
    public async Task RegularFolder_DoesNotResolveFolderPaths()
    {
        _folders.Setup(s => s.ListItemsPage(OwnerId, It.IsAny<DynamicFolderCriteria>(), It.IsAny<DateTime>(),
                It.IsAny<DateTime?>(), It.IsAny<Guid?>(), 50, It.IsAny<CancellationToken>()))
            .ReturnsAsync([_photo]);
        _hierarchy.Setup(s => s.GetLiveEntriesForFiles(OwnerId, It.IsAny<IReadOnlyCollection<Guid>>(), It.IsAny<CancellationToken>()))
            .ReturnsAsync([Entry(_photo.Id, CloudHierarchyStorage.RootDirectoryId, DateTime.UtcNow)]);

        var response = await CreateSut().Handle(
            new ListDynamicFolderItemsCommand { FolderId = SystemDynamicFolders.KeyRecentMedia, Limit = 50 }, default);

        response.Items.Should().ContainSingle().Which.EntryDirPaths.Should().BeEmpty();
        _hierarchy.Verify(s => s.GetDirectoryPaths(It.IsAny<long>(), It.IsAny<IReadOnlyCollection<Guid>>(), It.IsAny<CancellationToken>()), Times.Never);
    }

    private ListDynamicFolderItemsCommandHandler CreateSut() => new(
        _folders.Object, _files.Object, _hierarchy.Object, _metadata.Object, UserContextFactory.Create(OwnerId),
        new RunSettings { Host = "http://localhost", Http1Port = 7026 }, TestConfiguration.Empty(),
        NullLogger<ListDynamicFolderItemsCommandHandler>.Instance);

    private static CloudFileEntry Entry(Guid fileId, Guid directoryId, DateTime createdAt) => new()
    {
        Id = Guid.NewGuid(), OwnerId = OwnerId, FileId = fileId, DirectoryId = directoryId, Name = "a.jpg", CreatedAt = createdAt
    };
}
