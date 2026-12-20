using FileBlob = BarkCloud.Files.Domain.UploadFile;
using System.IO.Compression;
using System.Text;
using BarkCloud.Files.Domain;
using BarkCloud.Files.Features.Cloud.CreateArchive;
using BarkCloud.Files.Infrastructure;
using BarkCloud.Files.Persistence;
using BarkCloud.Files.Tests._Helpers;
using BarkCloud.GrpcServer.Settings;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Logging.Abstractions;

namespace BarkCloud.Files.Tests.Features.Cloud.CreateArchive;

public sealed class GalleryArchiveContractTests
{
    [Fact]
    public async Task FileIdsCreateAReadableZipWithoutTrashingSources()
    {
        const long owner = 131;
        using var fixture = new SqliteFilesContext();
        var db = fixture.Context;
        var data = new Dictionary<string,byte[]>();
        foreach (var name in new[] { "one.txt", "two.txt", "not-ours.txt" }) {
            var id = Guid.NewGuid();
            data[id.ToString()] = Encoding.UTF8.GetBytes("test:" + name);
            db.UploadedFiles.Add(new FileBlob { Id = id, Filename = name, CreatedAt = DateTime.UtcNow, UploadedAt = DateTime.UtcNow,
                Etag = "ok", Type = UploadFileType.CloudFile, StorageProfileId = "fixture", Uploaders = [name == "not-ours.txt" ? 239 : owner] });
        }
        await db.SaveChangesAsync();
        var config = TestConfiguration.With(("TempFiles:ExpiresAt","15"));
        var registry = new Mock<S3BucketRegistry>(config);
        registry.Setup(x=>x.ResolveReadProfileId(It.IsAny<FileBlob>())).Returns("fixture");
        registry.Setup(x=>x.ResolveWriteProfileId(UploadFileType.CloudFile, MediaKind.Other, false)).Returns("fixture");
        var fake = new Mock<S3Uploader>(registry.Object);
        fake.Setup(x=>x.DownloadAsync("fixture", It.IsAny<string>()))
            .Returns((string _, string key) => Task.FromResult<Stream>(new MemoryStream(data[key])));
        fake.Setup(x=>x.UploadAsync("fixture", It.IsAny<string>(), It.IsAny<Stream>(), "application/zip"))
            .Returns(async (string _, string key, Stream stream, string type) => {
                using var bytes = new MemoryStream(); await stream.CopyToAsync(bytes); data[key] = bytes.ToArray(); return "archive-etag";
            });
        var sut = new CreateArchiveCommandHandler(new CloudHierarchyStorage(db), new UploadedFilesStorage(db), new AlbumStorage(db),
            new TempFilesStorage(db,config), fake.Object, registry.Object, UserContextFactory.Create(owner),
            new RunSettings(), config, NullLogger<CreateArchiveCommandHandler>.Instance);
        var reply = await sut.Handle(new CreateArchiveCommand { FileIds = data.Keys.Select(Guid.Parse).ToList(), ArchiveName = "selection" }, default);
        Assert.EndsWith(".zip", reply.FileName); Assert.Contains("/download/", reply.Url);
        using var zip = new ZipArchive(new MemoryStream(data[reply.FileId]), ZipArchiveMode.Read);
        Assert.Equal(new[]{"one.txt","two.txt"}, zip.Entries.Select(e=>e.FullName).OrderBy(x=>x).ToArray());
        foreach (var entry in zip.Entries) {
            using var reader = new StreamReader(entry.Open()); Assert.Equal("test:" + entry.Name, await reader.ReadToEndAsync());
        }
        var trash = Assert.Single(await db.CloudFileEntries.ToListAsync());
        Assert.True(trash.IsDeleted); Assert.Equal(Guid.Parse(reply.FileId), trash.FileId);
        Assert.Equal(owner,trash.OwnerId);
    }
}
