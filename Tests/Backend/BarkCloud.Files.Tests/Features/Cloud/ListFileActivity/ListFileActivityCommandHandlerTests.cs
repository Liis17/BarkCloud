using System.Text.Json.Nodes;

using BarkCloud.Files.Domain;
using BarkCloud.Files.Features.Cloud.ListFileActivity;
using BarkCloud.Files.Persistence;
using BarkCloud.Files.Services;
using BarkCloud.Files.Tests._Helpers;
using BarkCloud.Shared.Exceptions.Files;

using UploadFileEntity = BarkCloud.Files.Domain.UploadFile;

namespace BarkCloud.Files.Tests.Features.Cloud.ListFileActivity;

public class ListFileActivityCommandHandlerTests
{
    private const long OwnerId = 42;
    private readonly Mock<IFileActivityStorage> _activity = new();
    private readonly Mock<IUploadedFilesStorage> _files = new();
    private readonly Mock<ICloudHierarchyStorage> _hierarchy = new();
    private readonly Guid _fileId = Guid.NewGuid();

    private ListFileActivityCommandHandler CreateSut() => new(
        _activity.Object, _files.Object, _hierarchy.Object, UserContextFactory.Create(OwnerId));

    [Fact]
    public async Task Handle_FileStillProcessing_ThrowsFileNotReady()
    {
        var fileId = Guid.NewGuid();
        _files.Setup(x => x.GetFile(fileId)).ReturnsAsync(new UploadFileEntity
        {
            Id = fileId,
            Uploaders = [OwnerId],
            Etag = "etag",
            UploadedAt = null
        });

        var act = () => CreateSut().Handle(new ListFileActivityCommand { FileId = fileId }, default);

        await act.Should().ThrowAsync<FileNotReadyException>();
        _activity.Verify(x => x.ListPage(
            It.IsAny<long>(), It.IsAny<Guid>(), It.IsAny<DateTime?>(), It.IsAny<Guid?>(),
            It.IsAny<int>(), It.IsAny<CancellationToken>()), Times.Never);
    }

    [Fact]
    public async Task Handle_AddsCurrentDirectoryPaths_AndMarksDeletedDirectoryWithNull()
    {
        var photos = Guid.NewGuid();
        var deleted = Guid.NewGuid();
        SetupPage(
            Event(FileActivityKind.Moved, new { oldDirectoryId = deleted, newDirectoryId = CloudHierarchyStorage.RootDirectoryId }),
            Event(FileActivityKind.Attached, new { directoryId = photos, name = "a.jpg" }),
            Event(FileActivityKind.Uploaded, new { fileName = "a.jpg" }));
        // Хранилище возвращает "/" и для корня, и для ненайденной папки.
        _hierarchy.Setup(x => x.GetDirectoryPaths(OwnerId, It.IsAny<IReadOnlyCollection<Guid>>(), It.IsAny<CancellationToken>()))
            .ReturnsAsync(new Dictionary<Guid, string>
            {
                [deleted] = "/", [CloudHierarchyStorage.RootDirectoryId] = "/", [photos] = "/Фото",
            });

        var response = await CreateSut().Handle(new ListFileActivityCommand { FileId = _fileId }, default);

        var details = response.Items.Select(x => JsonNode.Parse(x.DetailsJson)!.AsObject()).ToList();
        details[0].ContainsKey("oldDirectoryPath").Should().BeTrue();
        details[0]["oldDirectoryPath"].Should().BeNull();
        details[0]["newDirectoryPath"]!.GetValue<string>().Should().Be("/");
        details[1]["directoryPath"]!.GetValue<string>().Should().Be("/Фото");
        details[1]["name"]!.GetValue<string>().Should().Be("a.jpg");
        details[2].ContainsKey("directoryPath").Should().BeFalse();
        _hierarchy.Verify(x => x.GetDirectoryPaths(
            It.IsAny<long>(), It.IsAny<IReadOnlyCollection<Guid>>(), It.IsAny<CancellationToken>()), Times.Once);
    }

    private FileActivityEvent Event(string kind, object details) =>
        FileActivityWriter.Create(OwnerId, _fileId, OwnerId, kind, "summary", details: details);

    private void SetupPage(params FileActivityEvent[] events)
    {
        _files.Setup(x => x.GetFile(_fileId)).ReturnsAsync(new UploadFileEntity
        {
            Id = _fileId, Uploaders = [OwnerId], Etag = "etag", UploadedAt = DateTime.UtcNow,
        });
        _activity.Setup(x => x.ListPage(OwnerId, _fileId, null, null, It.IsAny<int>(), It.IsAny<CancellationToken>()))
            .ReturnsAsync(events.ToList());
    }
}
