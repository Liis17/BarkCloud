using BarkCloud.Files.Domain;
using BarkCloud.Files.Services;
using BarkCloud.Files.Tests._Helpers;
using BarkCloud.GrpcServer.Settings;
using BarkCloud.Proto.Files;

using Grpc.Core;

using Microsoft.EntityFrameworkCore;

using MediaKind = BarkCloud.Files.Domain.MediaKind;
using UploadFileType = BarkCloud.Files.Domain.UploadFileType;

namespace BarkCloud.Files.Tests.Services;

public class UnifiedSearchServiceTests : IDisposable
{
    private const long OwnerId = 42;
    private readonly SqliteFilesContext _db = new();

    [Fact]
    public async Task GetFileSearchMetadata_FileIsNotReady_ReturnsNotFound()
    {
        var fileId = Guid.NewGuid();
        _db.Context.UploadedFiles.Add(new UploadFile
        {
            Id = fileId,
            Uploaders = new List<long> { OwnerId },
            Type = UploadFileType.CloudFile,
            Filename = "processing.pdf"
        });
        await _db.Context.SaveChangesAsync();
        var service = new UnifiedSearchService(
            _db.Context,
            UserContextFactory.Create(OwnerId),
            new RunSettings { Host = "http://localhost", Http1Port = 7026 },
            TestConfiguration.Empty());

        var act = () => service.GetFileSearchMetadata(fileId, default);

        var exception = await act.Should().ThrowAsync<RpcException>();
        exception.Which.StatusCode.Should().Be(StatusCode.NotFound);
    }

    [Theory]
    [InlineData(SearchHitKind.Photo, MediaKind.Photo)]
    [InlineData(SearchHitKind.Video, MediaKind.Video)]
    [InlineData(SearchHitKind.Track, MediaKind.Audio)]
    public async Task ResolveHit_OwnedMediaByFileId_ReturnsHit(SearchHitKind kind, MediaKind mediaKind)
    {
        var (fileId, entryId) = await AddCloudFile(mediaKind);

        var hit = await CreateService().ResolveHit(new SearchHitReference { Kind = kind, Id = fileId.ToString() }, default);

        hit.Kind.Should().Be(kind);
        hit.FileId.Should().Be(fileId.ToString());
        hit.EntryId.Should().Be(entryId.ToString());
    }

    [Fact]
    public async Task ResolveHit_OwnedMediaByEntryId_ReturnsHit()
    {
        var (fileId, entryId) = await AddCloudFile(MediaKind.Photo);

        var hit = await CreateService().ResolveHit(new SearchHitReference { Kind = SearchHitKind.Photo, Id = entryId.ToString() }, default);

        hit.FileId.Should().Be(fileId.ToString());
    }

    [Fact]
    public async Task ResolveHit_SmallPhoto_ReturnsJpegViewAndPlaceholder()
    {
        var (fileId, entryId) = await AddCloudFile(MediaKind.Photo);
        var (previewId, _) = await AddCloudFile(MediaKind.Photo);
        var sourceId = Guid.NewGuid();
        _db.Context.FilePreviews.Add(new FilePreview
        {
            Id = sourceId, OriginalFileId = fileId, PreviewFileId = previewId,
            TargetWidth = 0, ActualWidth = 20, ActualHeight = 10, CreatedAt = DateTime.UtcNow
        });
        _db.Context.FilePlaceholders.Add(new FilePlaceholder
        {
            FileId = fileId, SourceFilePreviewId = sourceId,
            Colors = Enumerable.Repeat("#112233", 9).ToArray(), AspectRatio = 1
        });
        await _db.Context.SaveChangesAsync();

        var hit = await CreateService().ResolveHit(new SearchHitReference { Kind = SearchHitKind.Photo, Id = entryId.ToString() }, default);

        hit.PreviewUrl.Should().Be($"http://localhost:7026/download/{previewId}");
        hit.JpegViewUrl.Should().BeEmpty();
        hit.Placeholder.Colors.Should().Equal(Enumerable.Repeat("#112233", 9));
        hit.Placeholder.AspectRatio.Should().Be(1);
    }

    [Fact]
    public async Task ResolveHit_PhotoWithJpegView_ReturnsJpegViewUrl()
    {
        var (fileId, entryId) = await AddCloudFile(MediaKind.Photo);
        var (jpegViewId, _) = await AddCloudFile(MediaKind.Photo);
        _db.Context.UploadedFiles.Single(x => x.Id == fileId).JpegViewFileId = jpegViewId;
        await _db.Context.SaveChangesAsync();

        var hit = await CreateService().ResolveHit(new SearchHitReference { Kind = SearchHitKind.Photo, Id = entryId.ToString() }, default);

        hit.JpegViewUrl.Should().Be($"http://localhost:7026/download/{jpegViewId}");
    }

    [Fact]
    public async Task ResolveHit_UnknownId_ReturnsNotFound()
    {
        await AddCloudFile(MediaKind.Photo);

        var act = () => CreateService().ResolveHit(new SearchHitReference { Kind = SearchHitKind.Photo, Id = Guid.NewGuid().ToString() }, default);

        var exception = await act.Should().ThrowAsync<RpcException>();
        exception.Which.StatusCode.Should().Be(StatusCode.NotFound);
    }

    private async Task<(Guid FileId, Guid EntryId)> AddCloudFile(MediaKind mediaKind)
    {
        var fileId = Guid.NewGuid();
        var entryId = Guid.NewGuid();
        _db.Context.UploadedFiles.Add(new UploadFile
        {
            Id = fileId,
            Uploaders = new List<long> { OwnerId },
            Type = UploadFileType.CloudFile,
            MediaKind = mediaKind,
            Filename = "cat.bin",
            Etag = "etag",
            UploadedAt = DateTime.UtcNow,
            CreatedAt = DateTime.UtcNow
        });
        _db.Context.CloudFileEntries.Add(new CloudFileEntry
        {
            Id = entryId,
            OwnerId = OwnerId,
            DirectoryId = Guid.NewGuid(),
            FileId = fileId,
            Name = "cat.bin",
            CreatedAt = DateTime.UtcNow
        });
        await _db.Context.SaveChangesAsync();
        return (fileId, entryId);
    }

    private UnifiedSearchService CreateService() => new(
        _db.Context,
        UserContextFactory.Create(OwnerId),
        new RunSettings { Host = "http://localhost", Http1Port = 7026 },
        TestConfiguration.Empty());

    [Fact]
    public async Task Tags_CreateAndList_ArePrivateAndPreserveColor()
    {
        var service = CreateService();
        var saved = await service.SaveUserTag(new SaveUserTagRequest { Name = "  Личное  ", Color = "#ab12cd" }, default);
        saved.Name.Should().Be("Личное");
        saved.Color.Should().Be("#AB12CD");
        var other = new UnifiedSearchService(_db.Context, UserContextFactory.Create(99), new RunSettings(), TestConfiguration.Empty());
        (await other.ListUserTags(default)).Items.Should().BeEmpty();
        (await service.ListUserTags(default)).Items.Should().ContainSingle(x => x.Id == saved.Id);
        var act = () => other.DeleteUserTag(saved.Id, default);
        (await act.Should().ThrowAsync<RpcException>()).Which.StatusCode.Should().Be(StatusCode.NotFound);
    }

    [Theory]
    [InlineData("", "#123456")]
    [InlineData("тег", "red")]
    [InlineData("тег", "#zzzzzz")]
    public async Task Tags_RejectInvalidNameOrColor(string name, string color)
    {
        var act = () => CreateService().SaveUserTag(new SaveUserTagRequest { Name = name, Color = color }, default);
        (await act.Should().ThrowAsync<RpcException>()).Which.StatusCode.Should().Be(StatusCode.InvalidArgument);
    }

    [Fact]
    public async Task Tags_RejectNormalizedDuplicates()
    {
        var service = CreateService();
        await service.SaveUserTag(new SaveUserTagRequest { Name = "Личное", Color = "#123456" }, default);
        var act = () => service.SaveUserTag(new SaveUserTagRequest { Name = "  ЛИЧНОЕ ", Color = "#654321" }, default);
        (await act.Should().ThrowAsync<RpcException>()).Which.StatusCode.Should().Be(StatusCode.AlreadyExists);
    }

    [Fact]
    public async Task Tags_RenameAndDelete_UpdateAssignmentsAndPreserveOtherOwners()
    {
        var (fileId, _) = await AddCloudFile(MediaKind.Document);
        var service = CreateService();
        await service.ReplaceFileSearchMetadata(fileId, "псевдоним", ["старый"], default);
        var tag = (await service.ListUserTags(default)).Items.Single();
        _db.Context.FileTags.Add(new FileTag { OwnerId = 99, FileId = fileId, Value = "старый", NormalizedValue = "старый" });
        await _db.Context.SaveChangesAsync();

        await service.SaveUserTag(new SaveUserTagRequest { Id = tag.Id, Name = "Новый", Color = "#123456" }, default);
        (await service.GetFileSearchMetadata(fileId, default)).Tags.Should().Equal("Новый");
        await service.DeleteUserTag(tag.Id, default);
        var metadata = await service.GetFileSearchMetadata(fileId, default);
        metadata.Tags.Should().BeEmpty();
        metadata.Alias.Should().Be("псевдоним");
        _db.Context.FileTags.Count(x => x.OwnerId == 99).Should().Be(1);
    }

    [Fact]
    public async Task Tags_LegacyStringApi_UsesCatalogCasingAndRetainsUnusedTags()
    {
        var (fileId, _) = await AddCloudFile(MediaKind.Document);
        var service = CreateService();
        await service.SaveUserTag(new SaveUserTagRequest { Name = "Личное", Color = "#123456" }, default);
        var saved = await service.ReplaceFileSearchMetadata(fileId, "", ["личное", "Архив"], default);
        saved.Tags.Should().Contain("Личное");
        (await service.ListUserTags(default)).Items.Should().HaveCount(2);
        await service.ReplaceFileSearchMetadata(fileId, "", [], default);
        (await service.ListUserTags(default)).Items.Should().HaveCount(2);
    }

    [Fact]
    public async Task Rating_DefaultsToNone_SetsResetsAndOldRequestPreservesItPerOwner()
    {
        var (fileId, _) = await AddCloudFile(MediaKind.Document);
        _db.Context.UploadedFiles.Single(x => x.Id == fileId).Uploaders.Add(99);
        await _db.Context.SaveChangesAsync();
        var service = CreateService();
        var otherOwner = new UnifiedSearchService(_db.Context, UserContextFactory.Create(99), new RunSettings(), TestConfiguration.Empty());

        (await service.GetFileSearchMetadata(fileId, default)).Rating.Should().Be(0);
        (await _db.Context.FileRatings.CountAsync()).Should().Be(0);

        await service.ReplaceFileSearchMetadata(fileId, "", [], default, rating: 4);
        (await service.GetFileSearchMetadata(fileId, default)).Rating.Should().Be(4);
        (await otherOwner.GetFileSearchMetadata(fileId, default)).Rating.Should().Be(0);

        await otherOwner.ReplaceFileSearchMetadata(fileId, "", [], default, rating: 2);
        (await otherOwner.GetFileSearchMetadata(fileId, default)).Rating.Should().Be(2);
        (await service.GetFileSearchMetadata(fileId, default)).Rating.Should().Be(4);

        // Старый клиент не передаёт optional-поле rating.
        await service.ReplaceFileSearchMetadata(fileId, "alias", [], default);
        (await service.GetFileSearchMetadata(fileId, default)).Rating.Should().Be(4);

        await service.ReplaceFileSearchMetadata(fileId, "", [], default, rating: 0);
        (await service.GetFileSearchMetadata(fileId, default)).Rating.Should().Be(0);
        (await _db.Context.FileRatings.CountAsync(x => x.OwnerId == OwnerId && x.FileId == fileId)).Should().Be(0);
    }

    [Theory]
    [InlineData(-1)]
    [InlineData(6)]
    public async Task Rating_RejectsValuesOutsideRange(int rating)
    {
        var (fileId, _) = await AddCloudFile(MediaKind.Document);

        var act = () => CreateService().ReplaceFileSearchMetadata(fileId, "", [], default, rating);

        (await act.Should().ThrowAsync<RpcException>()).Which.StatusCode.Should().Be(StatusCode.InvalidArgument);
        (await _db.Context.FileRatings.CountAsync()).Should().Be(0);
    }

    [Theory]
    [InlineData(0)]
    [InlineData(6)]
    public async Task Rating_DatabaseConstraintRejectsValuesOutsideRange(int rating)
    {
        var (fileId, _) = await AddCloudFile(MediaKind.Document);
        _db.Context.FileRatings.Add(new BarkCloud.Files.Domain.FileRating
        {
            OwnerId = OwnerId, FileId = fileId, Value = rating
        });

        var act = () => _db.Context.SaveChangesAsync();

        await act.Should().ThrowAsync<DbUpdateException>();
    }

    [Fact]
    public async Task SearchFilters_UseAllTagsAndRatingWithoutTextAndIgnoreOtherSections()
    {
        var (matchingId, _) = await AddCloudFile(MediaKind.Photo);
        var (missingTagId, _) = await AddCloudFile(MediaKind.Photo);
        var service = CreateService();
        var firstTag = await service.SaveUserTag(new SaveUserTagRequest { Name = "Личное", Color = "#123456" }, default);
        var secondTag = await service.SaveUserTag(new SaveUserTagRequest { Name = "Архив", Color = "#654321" }, default);
        await service.ReplaceFileSearchMetadata(matchingId, "", ["Личное", "Архив"], default, rating: 5);
        await service.ReplaceFileSearchMetadata(missingTagId, "", ["Личное"], default, rating: 5);

        var request = new SearchRequest { Rating = 5 };
        request.TagIds.Add(firstTag.Id);
        request.TagIds.Add(secondTag.Id);
        request.Pages.Add(new SearchSectionPage { Section = SearchSection.Photos, Limit = 10 });
        request.Pages.Add(new SearchSectionPage { Section = SearchSection.Trash, Limit = 10 });
        request.Pages.Add(new SearchSectionPage { Section = SearchSection.Folders, Limit = 10 });

        var response = await service.Search(request, default);

        response.Sections.Should().ContainSingle(x => x.Section == SearchSection.Photos);
        response.Sections.Single().Hits.Select(x => x.FileId).Should().Equal(matchingId.ToString());
    }

    public void Dispose() => _db.Dispose();
}
