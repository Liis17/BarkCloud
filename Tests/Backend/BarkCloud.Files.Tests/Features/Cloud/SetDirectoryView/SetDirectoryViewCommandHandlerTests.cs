using BarkCloud.Files.Domain;
using BarkCloud.Files.Features.Cloud.SetDirectoryView;
using BarkCloud.Files.Persistence;
using BarkCloud.Files.Tests._Helpers;
using BarkCloud.Shared.Exceptions.Files;

using DirectoryNotFoundException = BarkCloud.Shared.Exceptions.Files.DirectoryNotFoundException;

namespace BarkCloud.Files.Tests.Features.Cloud.SetDirectoryView;

public class SetDirectoryViewCommandHandlerTests
{
    private const long OwnerId = 42;
    private readonly Mock<ICloudHierarchyStorage> _storage = new();

    private SetDirectoryViewCommandHandler CreateSut() => new(_storage.Object, UserContextFactory.Create(OwnerId));

    [Fact]
    public async Task Handle_MissingOrForeignDirectory_Throws()
    {
        var foreign = Guid.NewGuid();
        _storage.Setup(s => s.GetDirectoryAsNoTracking(foreign, It.IsAny<CancellationToken>()))
            .ReturnsAsync(new CloudDirectory { Id = foreign, OwnerId = 999 });

        var missing = () => CreateSut().Handle(new SetDirectoryViewCommand { DirectoryId = Guid.NewGuid() }, default);
        await missing.Should().ThrowAsync<DirectoryNotFoundException>();
        var denied = () => CreateSut().Handle(new SetDirectoryViewCommand { DirectoryId = foreign }, default);
        await denied.Should().ThrowAsync<CloudAccessDeniedException>();
        _storage.Verify(s => s.SaveDirectoryView(It.IsAny<DirectoryViewSettings>(), It.IsAny<CancellationToken>()), Times.Never);
    }

    [Fact]
    public async Task Handle_UnknownValues_Throws()
    {
        var sort = () => CreateSut().Handle(new SetDirectoryViewCommand { Sort = (FileSort)99 }, default);
        await sort.Should().ThrowAsync<FileSortInvalidException>();
        var mode = () => CreateSut().Handle(new SetDirectoryViewCommand { Mode = (DirectoryViewMode)99 }, default);
        await mode.Should().ThrowAsync<FileSortInvalidException>();
    }

    [Fact]
    public async Task Handle_Root_SavesUnderRootIdentifier()
    {
        var view = await CreateSut().Handle(new SetDirectoryViewCommand
        {
            Mode = DirectoryViewMode.Grid, Sort = FileSort.TakenAt, SortDescending = true
        }, default);

        view.Sort.Should().Be(BarkCloud.Proto.Files.FileSort.TakenAt);
        _storage.Verify(s => s.SaveDirectoryView(It.Is<DirectoryViewSettings>(x =>
            x.OwnerId == OwnerId && x.DirectoryId == CloudHierarchyStorage.RootDirectoryId
            && x.Mode == DirectoryViewMode.Grid && x.Sort == FileSort.TakenAt && x.SortDescending), It.IsAny<CancellationToken>()));
    }
}
