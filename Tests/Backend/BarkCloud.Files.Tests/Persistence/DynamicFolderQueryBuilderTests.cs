using BarkCloud.Files.Domain;
using BarkCloud.Files.Persistence;
using BarkCloud.Files.Tests._Helpers;

using Microsoft.EntityFrameworkCore;

namespace BarkCloud.Files.Tests.Persistence;

public sealed class DynamicFolderQueryBuilderTests : IDisposable
{
    private const long OwnerId = 42;
    private static readonly DateTime Now = new(2026, 9, 6, 12, 0, 0, DateTimeKind.Utc);

    private readonly SqliteFilesContext _db = new();

    [Fact]
    public async Task BuildQuery_LegacyDeviceField_UsesUploadDevice()
    {
        var uploadDeviceMatch = AddFile("Pixel 9", "Apple", "iPhone 17 Pro Max");
        _ = AddFile("MacBook", "Pixel", "9");
        await _db.Context.SaveChangesAsync();

        var ids = await Query(new DynamicFolderRule
        {
            Field = DfField.Device,
            Operator = DfOperator.Equals,
            Value = "pixel 9"
        });
        var startsWithIds = await Query(new DynamicFolderRule
        {
            Field = DfField.Device,
            Operator = DfOperator.StartsWith,
            Value = "PIXEL"
        });
        var endsWithIds = await Query(new DynamicFolderRule
        {
            Field = DfField.Device,
            Operator = DfOperator.EndsWith,
            Value = "9"
        });

        ids.Should().BeEquivalentTo(new[] { uploadDeviceMatch });
        startsWithIds.Should().BeEquivalentTo(new[] { uploadDeviceMatch });
        endsWithIds.Should().BeEquivalentTo(new[] { uploadDeviceMatch });
        ((int)DfField.Device).Should().Be(9);
    }

    [Fact]
    public async Task BuildQuery_MetadataDeviceField_MatchesCombinedMakeAndModel()
    {
        var metadataMatch = AddFile("MacBook", "Apple", "iPhone 17 Pro Max");
        _ = AddFile("Apple iPhone 17 Pro Max", "Sony", "Xperia 1");
        _ = AddFile("MacBook", "Apple", "iPhone 17 Pro");
        await _db.Context.SaveChangesAsync();

        var ids = await Query(new DynamicFolderRule
        {
            Field = DfField.MetadataDevice,
            Operator = DfOperator.Equals,
            Value = "Apple iPhone 17 Pro Max"
        });

        ids.Should().BeEquivalentTo(new[] { metadataMatch });
    }

    [Fact]
    public async Task BuildQuery_MetadataDeviceContains_MatchesMakeOrModelAndExcludesMissingMetadata()
    {
        var makeMatch = AddFile("Android", "Apple", "iPhone 17 Pro Max");
        var modelMatch = AddFile("Android", "Samsung", "Galaxy S25");
        _ = AddFile("Apple iPhone 17 Pro Max", null, null);
        await _db.Context.SaveChangesAsync();

        var makeIds = await Query(new DynamicFolderRule
        {
            Field = DfField.MetadataDevice,
            Operator = DfOperator.Contains,
            Value = "APPLE"
        });
        var modelIds = await Query(new DynamicFolderRule
        {
            Field = DfField.MetadataDevice,
            Operator = DfOperator.Contains,
            Value = "galaxy"
        });

        makeIds.Should().BeEquivalentTo(new[] { makeMatch });
        modelIds.Should().BeEquivalentTo(new[] { modelMatch });
    }

    [Fact]
    public async Task BuildQuery_FileIsStillProcessing_ExcludesIt()
    {
        var readyFile = AddFile("Pixel 9", "Google", "Pixel 9 Pro");
        _ = AddFile("Pixel 9", "Google", "Pixel 9 Pro", ready: false);
        await _db.Context.SaveChangesAsync();

        var ids = await Query(new DynamicFolderRule
        {
            Field = DfField.Device,
            Operator = DfOperator.Equals,
            Value = "Pixel 9"
        });

        ids.Should().Equal(readyFile);
    }

    [Fact]
    public async Task BuildBaseQuery_ExcludesVideoVariants()
    {
        var originalId = AddFile("video", null, null);
        var variantId = Guid.NewGuid();
        _db.Context.UploadedFiles.Add(new UploadFile
        {
            Id = variantId,
            Uploaders = [OwnerId],
            CreatedAt = Now,
            Type = UploadFileType.VideoVariant,
            MediaKind = MediaKind.Video,
            Filename = "360p.webm",
            Size = 1,
            UploadedAt = Now,
            Etag = "variant-etag"
        });
        await _db.Context.SaveChangesAsync();

        var ids = await DynamicFolderQueryBuilder.BuildBaseQuery(_db.Context, OwnerId)
            .Select(file => file.Id)
            .ToListAsync();

        ids.Should().Contain(originalId).And.NotContain(variantId);
    }

    [Fact]
    public async Task UnattachedFolders_SplitReadyOriginalsAndExcludeRootAndTrash()
    {
        var photo = AddFile("phone", null, null);
        var video = AddFile("phone", null, null, kind: MediaKind.Video);
        var document = AddFile("phone", null, null, kind: MediaKind.Document);
        var audio = AddFile("phone", null, null, kind: MediaKind.Audio);
        var other = AddFile("phone", null, null, kind: MediaKind.Other);
        var root = AddFile("phone", null, null);
        var trash = AddFile("phone", null, null, kind: MediaKind.Document);
        AddFile("phone", null, null, ready: false);
        _db.Context.CloudFileEntries.AddRange(
            new CloudFileEntry { OwnerId = OwnerId, FileId = root, Name = "root.jpg" },
            new CloudFileEntry { OwnerId = OwnerId, FileId = trash, Name = "trash.pdf", IsDeleted = true },
            new CloudFileEntry { OwnerId = OwnerId + 1, FileId = photo, Name = "shared.jpg" });
        await _db.Context.SaveChangesAsync();

        var storage = new DynamicFolderStorage(_db.Context);
        var folders = SystemDynamicFolders.All();
        var grid = folders.Single(f => f.SystemKey == SystemDynamicFolders.KeyUnattachedMedia);
        var list = folders.Single(f => f.SystemKey == SystemDynamicFolders.KeyUnattachedFiles);
        grid.ViewMode.Should().Be(DfViewMode.Grid);
        list.ViewMode.Should().Be(DfViewMode.List);
        var media = await storage.ListItemsPage(OwnerId, grid.Criteria, Now, null, null, 10);
        var files = await storage.ListItemsPage(OwnerId, list.Criteria, Now, null, null, 10);
        media.Select(f => f.Id).Should().BeEquivalentTo(new[] { photo, video });
        files.Select(f => f.Id).Should().BeEquivalentTo(new[] { document, audio, other });

        _db.Context.CloudFileEntries.Add(new CloudFileEntry { OwnerId = OwnerId, FileId = photo, Name = "attached.jpg" });
        await _db.Context.SaveChangesAsync();
        (await storage.CountByCriteria(OwnerId, grid.Criteria, Now)).Should().Be(1);
        (await storage.GetFirstItem(OwnerId, grid.Criteria, Now))!.Id.Should().Be(video);
    }

    private Guid AddFile(string uploadDevice, string? cameraMake, string? cameraModel, bool ready = true, MediaKind kind = MediaKind.Photo)
    {
        var fileId = Guid.NewGuid();
        _db.Context.UploadedFiles.Add(new UploadFile
        {
            Id = fileId,
            Uploaders = new List<long> { OwnerId },
            CreatedAt = Now,
            Type = UploadFileType.CloudFile,
            MediaKind = kind,
            Filename = $"{fileId}.jpg",
            UploadDeviceName = uploadDevice,
            Size = 1,
            UploadedAt = ready ? Now : null,
            Etag = ready ? $"etag-{fileId}" : null
        });

        if (cameraMake is not null || cameraModel is not null)
        {
            _db.Context.FileMetadata.Add(new FileMetadata
            {
                FileId = fileId,
                CreatedAt = Now,
                CameraMake = cameraMake,
                CameraModel = cameraModel
            });
        }

        return fileId;
    }

    private Task<List<Guid>> Query(DynamicFolderRule rule)
    {
        var criteria = new DynamicFolderCriteria { Rules = new List<DynamicFolderRule> { rule } };
        return DynamicFolderQueryBuilder
            .BuildQuery(_db.Context, OwnerId, criteria, Now)
            .Select(file => file.Id)
            .ToListAsync();
    }

    public void Dispose() => _db.Dispose();
}
