using BarkCloud.Files.Consumers;
using BarkCloud.Files.Domain;
using BarkCloud.Files.Tests._Helpers;
using BarkCloud.GrpcServer.Metrics;
using BarkCloud.Shared.Queue.Users;

using MassTransit;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Logging.Abstractions;

namespace BarkCloud.Files.Tests.Consumers;

public sealed class UserDeletedConsumerTests
{
    [Fact]
    public async Task Consume_RemovesDeletedOwnersRatingsAndKeepsOtherOwnersRatings()
    {
        using var database = new SqliteFilesContext();
        var fileId = Guid.NewGuid();
        database.Context.UploadedFiles.Add(new UploadFile
        {
            Id = fileId, Uploaders = [42, 99], Type = UploadFileType.CloudFile, MediaKind = MediaKind.Document,
            Filename = "shared.txt", StorageProfileId = "test", Size = 1,
            CreatedAt = DateTime.UtcNow, UploadedAt = DateTime.UtcNow, Etag = "etag"
        });
        database.Context.FileRatings.AddRange(
            new FileRating { OwnerId = 42, FileId = fileId, Value = 3 },
            new FileRating { OwnerId = 99, FileId = fileId, Value = 5 });
        database.Context.DirectoryViewSettings.AddRange(
            new DirectoryViewSettings { OwnerId = 42, Sort = FileSort.Name },
            new DirectoryViewSettings { OwnerId = 99, Sort = FileSort.Type });
        await database.Context.SaveChangesAsync();

        var context = new Mock<ConsumeContext<UserDeleted>>();
        context.SetupGet(x => x.Message).Returns(new UserDeleted { UserId = 42 });
        await new UserDeletedConsumer(database.Context, new MetricsCollector(), NullLogger<UserDeletedConsumer>.Instance)
            .Consume(context.Object);

        (await database.Context.DirectoryViewSettings.Select(x => x.OwnerId).ToListAsync()).Should().Equal(99);
        (await database.Context.FileRatings.AnyAsync(x => x.OwnerId == 42 && x.FileId == fileId)).Should().BeFalse();
        (await database.Context.FileRatings.SingleAsync(x => x.OwnerId == 99 && x.FileId == fileId)).Value.Should().Be(5);
        (await database.Context.UploadedFiles.SingleAsync(x => x.Id == fileId)).Uploaders.Should().Equal(99);
    }
}
