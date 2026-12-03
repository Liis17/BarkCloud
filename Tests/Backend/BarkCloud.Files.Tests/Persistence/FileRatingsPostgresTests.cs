using System.Data.Common;

using BarkCloud.Files.Domain;
using BarkCloud.Files.Infrastructure;
using BarkCloud.Files.Persistence;
using BarkCloud.Files.Services;
using BarkCloud.Files.Tests._Helpers;
using BarkCloud.GrpcServer.Settings;
using BarkCloud.Proto.Files;

using Grpc.Core;

using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Diagnostics;
using Microsoft.EntityFrameworkCore.Infrastructure;
using Microsoft.EntityFrameworkCore.Migrations;
using Microsoft.Extensions.Logging.Abstractions;

using Npgsql;

using DomainMediaKind = BarkCloud.Files.Domain.MediaKind;
using DomainUploadFileType = BarkCloud.Files.Domain.UploadFileType;

namespace BarkCloud.Files.Tests.Persistence;

public sealed class FileRatingsPostgresTests
{
    private const long Owner = 42;
    private const long OtherOwner = 99;
    private const string Profile = "rating-test-storage";
    private static readonly TimeSpan Safety = TimeSpan.FromSeconds(10);
    private const string PreviousMigration = "20261119040442_AddShareLinkExpiry";
    private const string RatingMigration = "20261203110010_AddFileRatings";

    [PostgresFact]
    public async Task Migration_UpDownUpRestoresRatingTableWithoutChangingOriginals()
    {
        await using var database = await PostgresFilesDatabase.CreateAsync(PreviousMigration);
        await using var context = database.CreateContext();
        var file = ReadyFile(Guid.NewGuid(), Owner);
        context.UploadedFiles.Add(file);
        await context.SaveChangesAsync();

        await context.Database.MigrateAsync();
        (await context.Database.GetAppliedMigrationsAsync()).Should().Contain(RatingMigration);
        await context.FileRatings.AddAsync(new FileRating { OwnerId = Owner, FileId = file.Id, Value = 4 });
        await context.SaveChangesAsync();

        await context.GetService<IMigrator>().MigrateAsync(PreviousMigration);
        (await context.Database.SqlQuery<bool>($"SELECT to_regclass('public.\"FileRatings\"') IS NULL AS \"Value\"").SingleAsync())
            .Should().BeTrue();
        (await context.UploadedFiles.AnyAsync(x => x.Id == file.Id)).Should().BeTrue();

        await context.Database.MigrateAsync();
        (await context.Database.GetAppliedMigrationsAsync()).Should().Contain(RatingMigration);
        (await context.FileRatings.CountAsync()).Should().Be(0);
        (await context.UploadedFiles.AnyAsync(x => x.Id == file.Id)).Should().BeTrue();
    }

    [PostgresFact]
    public async Task Constraint_RejectsRatingsOutsideRangeAndCascadesWithOriginal()
    {
        await using var database = await PostgresFilesDatabase.CreateAsync();
        await using var context = database.CreateContext();
        var file = ReadyFile(Guid.NewGuid(), Owner);
        context.UploadedFiles.Add(file);
        await context.SaveChangesAsync();

        var invalid = () => context.Database.ExecuteSqlInterpolatedAsync(
            $"INSERT INTO \"FileRatings\" (\"OwnerId\", \"FileId\", \"Value\") VALUES ({Owner}, {file.Id}, {0})");
        (await invalid.Should().ThrowAsync<PostgresException>()).Which.SqlState.Should().Be(PostgresErrorCodes.CheckViolation);

        context.FileRatings.Add(new FileRating { OwnerId = Owner, FileId = file.Id, Value = 5 });
        await context.SaveChangesAsync();
        await context.UploadedFiles.Where(x => x.Id == file.Id).ExecuteDeleteAsync();
        (await context.FileRatings.AnyAsync(x => x.FileId == file.Id)).Should().BeFalse();
    }

    [PostgresFact]
    public async Task Search_FiltersByExactOwnerTagsAndRatingBeforeEmptyTextPagingAndTextMatch()
    {
        await using var database = await PostgresFilesDatabase.CreateAsync();
        var now = DateTime.UtcNow;
        var personal = Tag(Owner, "Личное", "личное");
        var work = Tag(Owner, "Работа", "работа");
        var foreign = Tag(OtherOwner, "Личное", "личное");
        var files = new[]
        {
            ReadyFile(Guid.NewGuid(), "needle-old.txt", Owner),
            ReadyFile(Guid.NewGuid(), "needle-new.txt", Owner),
            ReadyFile(Guid.NewGuid(), "needle-one-tag.txt", Owner),
            ReadyFile(Guid.NewGuid(), "needle-other-rating.txt", Owner),
            ReadyFile(Guid.NewGuid(), "needle-hidden.txt", Owner),
            ReadyFile(Guid.NewGuid(), "needle-trash.txt", Owner),
            ReadyFile(Guid.NewGuid(), "needle-foreign.txt", OtherOwner),
        };
        var hiddenDirectory = new CloudDirectory
        {
            Id = Guid.NewGuid(), OwnerId = Owner, Name = "Hidden", EffectiveHideFromSearch = true,
            CreatedAt = now, UpdatedAt = now
        };
        var entries = new[]
        {
            Entry(files[0].Id, Owner, now.AddSeconds(-1)),
            Entry(files[1].Id, Owner, now),
            Entry(files[2].Id, Owner, now),
            Entry(files[3].Id, Owner, now),
            Entry(files[4].Id, Owner, now, directoryId: hiddenDirectory.Id),
            Entry(files[5].Id, Owner, now, deleted: true),
        };
        foreach (var entry in entries)
            entry.Name = files.Single(file => file.Id == entry.FileId).Filename;
        var assignments = new[]
        {
            Assignment(Owner, files[0].Id, personal), Assignment(Owner, files[0].Id, work),
            Assignment(Owner, files[1].Id, personal), Assignment(Owner, files[1].Id, work),
            Assignment(Owner, files[2].Id, personal),
            Assignment(Owner, files[3].Id, personal), Assignment(Owner, files[3].Id, work),
            Assignment(Owner, files[4].Id, personal), Assignment(Owner, files[4].Id, work),
            Assignment(Owner, files[5].Id, personal), Assignment(Owner, files[5].Id, work),
            Assignment(OtherOwner, files[6].Id, foreign),
        };
        var ratings = new[]
        {
            new FileRating { OwnerId = Owner, FileId = files[0].Id, Value = 5 },
            new FileRating { OwnerId = Owner, FileId = files[1].Id, Value = 5 },
            new FileRating { OwnerId = Owner, FileId = files[2].Id, Value = 5 },
            new FileRating { OwnerId = Owner, FileId = files[3].Id, Value = 4 },
            new FileRating { OwnerId = Owner, FileId = files[4].Id, Value = 5 },
            new FileRating { OwnerId = Owner, FileId = files[5].Id, Value = 5 },
            new FileRating { OwnerId = OtherOwner, FileId = files[6].Id, Value = 5 },
        };
        await Seed(database, files.Cast<object>().Concat([personal, work, foreign, hiddenDirectory])
            .Concat(entries).Concat(assignments).Concat(ratings).ToArray());

        await using var context = database.CreateContext();
        var service = CreateSearch(context, Owner);
        var request = new SearchRequest { Rating = 5 };
        request.TagIds.Add(personal.Id.ToString());
        request.TagIds.Add(work.Id.ToString());
        request.Pages.Add(new SearchSectionPage { Section = BarkCloud.Proto.Files.SearchSection.Files, Limit = 1 });

        var first = await service.Search(request, default);
        first.FiltersApplied.Should().BeTrue();
        first.Sections.Should().ContainSingle();
        first.Sections[0].Hits.Select(hit => hit.FileId).Should().Equal(files[1].Id.ToString());
        first.Sections[0].HasMore.Should().BeTrue();

        request.Pages[0].Cursor = first.Sections[0].NextCursor;
        var second = await service.Search(request, default);
        second.Sections.Single().Hits.Select(hit => hit.FileId).Should().Equal(files[0].Id.ToString());

        request.Pages[0].Cursor = "";
        request.Pages[0].Limit = 10;
        request.Query = "needle";
        var textMatches = await service.Search(request, default);
        textMatches.Sections.Single().Hits.Select(hit => hit.FileId).Should().Equal(files[1].Id.ToString(), files[0].Id.ToString());

        request.TagIds[1] = foreign.Id.ToString();
        var unknownTag = await service.Search(request, default);
        unknownTag.FiltersApplied.Should().BeTrue();
        unknownTag.Sections.Single().Hits.Should().BeEmpty();
    }

    [PostgresFact]
    public async Task SaveAndPurge_SerializeAndNeverRecreateReleasedOwnerRating()
    {
        await using var database = await PostgresFilesDatabase.CreateAsync();
        var now = DateTime.UtcNow;
        var fileId = Guid.NewGuid();
        var trashedEntry = new CloudFileEntry
        {
            Id = Guid.NewGuid(), OwnerId = Owner, FileId = fileId, DirectoryId = Guid.Empty,
            Name = "rated.txt", CreatedAt = now, IsDeleted = true, DeletedAt = now.AddDays(-15), PurgeAt = now.AddDays(-1)
        };
        var otherEntry = new CloudFileEntry
        {
            Id = Guid.NewGuid(), OwnerId = OtherOwner, FileId = fileId, DirectoryId = Guid.Empty,
            Name = "shared-original.txt", CreatedAt = now
        };
        await Seed(database,
            ReadyFile(fileId, Owner, OtherOwner),
            trashedEntry,
            otherEntry);

        var saveBarrier = new OwnershipReadBarrier();
        var attempt = new TreeLockAttempt();
        await using var saveContext = database.CreateContext(saveBarrier);
        await using var purgeContext = database.CreateContext(attempt);
        var saveTask = Capture(() => CreateSearch(saveContext, Owner)
            .ReplaceFileSearchMetadata(fileId, "", [], default, rating: 5));
        Task<Exception?>? purgeTask = null;
        var purgeWaitedForSave = false;
        using var timeout = new CancellationTokenSource(Safety);
        try
        {
            await saveBarrier.Reached.WaitAsync(timeout.Token);
            purgeTask = Capture(() => CreatePurge(purgeContext).PurgeEntriesAsync([trashedEntry], timeout.Token));
            purgeWaitedForSave = await WaitForTreeLockOrCompletion(database, purgeTask, attempt, timeout.Token);
        }
        finally
        {
            saveBarrier.Release();
            await saveTask.WaitAsync(Safety);
            if (purgeTask is not null)
                await purgeTask.WaitAsync(Safety);
        }

        purgeWaitedForSave.Should().BeTrue("сохранение держит блокировку дерева до проверки владения и коммита");
        (await saveTask).Should().BeNull();
        (await purgeTask!).Should().BeNull();

        await using var verify = database.CreateContext();
        (await verify.FileRatings.AnyAsync(x => x.OwnerId == Owner && x.FileId == fileId))
            .Should().BeFalse("очистка последней записи владельца удаляет его личный рейтинг");
        (await verify.UploadedFiles.AsNoTracking().SingleAsync(x => x.Id == fileId)).Uploaders.Should().Equal(OtherOwner);
        (await verify.CloudFileEntries.CountAsync(x => x.OwnerId == Owner && x.FileId == fileId)).Should().Be(0);
        (await verify.CloudFileEntries.CountAsync(x => x.OwnerId == OtherOwner && x.FileId == fileId)).Should().Be(1);
    }

    [PostgresFact]
    public async Task GetSearchFilterOptions_CountsDistinctVisibleOriginalsAndKeepsZeroTagsLast()
    {
        await using var database = await PostgresFilesDatabase.CreateAsync();
        var now = DateTime.UtcNow;
        var popular = Tag(Owner, "Фото", "фото");
        var zeroNotes = Tag(Owner, "Заметки", "заметки");
        var zeroArchive = Tag(Owner, "Архив", "архив");
        var foreignTag = Tag(OtherOwner, "Фото", "фото");
        var files = new[]
        {
            ReadyFile(Guid.NewGuid(), Owner), // без записи каталога — учитывается по наличию владения оригиналом
            ReadyFile(Guid.NewGuid(), Owner), // несколько живых записей не увеличивают число файлов
            ReadyFile(Guid.NewGuid(), Owner), // скрыт из поиска
            ReadyFile(Guid.NewGuid(), Owner), // только корзина
            ReadyFile(Guid.NewGuid(), OtherOwner),
            PendingFile(Guid.NewGuid(), Owner),
        };
        var hiddenDirectoryId = Guid.NewGuid();
        var hiddenDirectory = new CloudDirectory
        {
            Id = hiddenDirectoryId, OwnerId = Owner, Name = "Скрытая", EffectiveHideFromSearch = true,
            CreatedAt = now, UpdatedAt = now
        };
        var duplicateFileId = files[1].Id;
        var entries = new[]
        {
            Entry(files[1].Id, Owner, now, directoryId: Guid.NewGuid()),
            Entry(files[1].Id, Owner, now, directoryId: Guid.NewGuid()),
            Entry(files[2].Id, Owner, now, directoryId: hiddenDirectoryId),
            Entry(files[3].Id, Owner, now, deleted: true),
        };
        var fileTags = new[]
        {
            Assignment(Owner, files[0].Id, popular),
            Assignment(Owner, duplicateFileId, popular),
            Assignment(Owner, files[2].Id, popular),
            Assignment(Owner, files[3].Id, popular),
            Assignment(OtherOwner, files[4].Id, foreignTag),
            Assignment(Owner, files[5].Id, popular),
        };
        await Seed(database, files.Cast<object>().Concat([hiddenDirectory, popular, zeroNotes, zeroArchive, foreignTag])
            .Concat(entries).Concat(fileTags).ToArray());

        var counter = new CommandCounter();
        await using var context = database.CreateContext(counter);
        var options = await CreateSearch(context, Owner).GetSearchFilterOptions(default);

        options.Tags.Select(x => (x.Name, x.FileCount)).Should().Equal(
            ("Фото", 2L), ("Архив", 0L), ("Заметки", 0L));
        counter.Commands.Should().Be(2, "один сгруппированный подсчёт и одна загрузка каталога, без N+1");
    }

    private static UploadFile ReadyFile(Guid id, params long[] uploaders) => ReadyFile(id, "rated.txt", uploaders);

    private static UploadFile ReadyFile(Guid id, string filename, params long[] uploaders) => new()
    {
        Id = id, Uploaders = uploaders.ToList(), Type = DomainUploadFileType.CloudFile,
        MediaKind = DomainMediaKind.Document, Filename = filename, StorageProfileId = Profile,
        Size = 12, CreatedAt = DateTime.UtcNow, UploadedAt = DateTime.UtcNow, Etag = "etag"
    };

    private static UploadFile PendingFile(Guid id, params long[] uploaders) => new()
    {
        Id = id, Uploaders = uploaders.ToList(), Type = DomainUploadFileType.CloudFile,
        MediaKind = DomainMediaKind.Document, Filename = "pending.txt", StorageProfileId = Profile,
        Size = 12, CreatedAt = DateTime.UtcNow
    };

    private static UserTag Tag(long owner, string name, string normalized) => new()
    {
        Id = Guid.NewGuid(), OwnerId = owner, Name = name, NormalizedName = normalized, Color = "#123456"
    };

    private static FileTag Assignment(long owner, Guid fileId, UserTag tag) => new()
    {
        OwnerId = owner, FileId = fileId, Value = tag.Name, NormalizedValue = tag.NormalizedName, CreatedAt = DateTime.UtcNow
    };

    private static CloudFileEntry Entry(Guid fileId, long owner, DateTime now, Guid directoryId = default, bool deleted = false) => new()
    {
        Id = Guid.NewGuid(), OwnerId = owner, FileId = fileId, DirectoryId = directoryId,
        Name = "rated.txt", CreatedAt = now, IsDeleted = deleted,
        DeletedAt = deleted ? now : null, PurgeAt = deleted ? now.AddDays(14) : null
    };

    private static UnifiedSearchService CreateSearch(FilesContext context, long owner) => new(
        context, UserContextFactory.Create(owner), new RunSettings { Host = "http://localhost", Http1Port = 7026 }, TestConfiguration.Empty());

    private static TrashPurgeService CreatePurge(FilesContext context)
    {
        var registry = new Mock<S3BucketRegistry>(TestConfiguration.Empty());
        return new TrashPurgeService(context, new Mock<S3Uploader>(registry.Object).Object, registry.Object,
            new Mock<IFileHashesStorage>().Object, NullLogger<TrashPurgeService>.Instance);
    }

    private static async Task Seed(PostgresFilesDatabase database, params object[] entities)
    {
        await using var context = database.CreateContext();
        context.AddRange(entities);
        await context.SaveChangesAsync();
    }

    private static async Task<Exception?> Capture(Func<Task> action)
    {
        try { await action(); return null; }
        catch (Exception error) { return error; }
    }

    private static async Task<bool> WaitForTreeLockOrCompletion(
        PostgresFilesDatabase database, Task task, TreeLockAttempt attempt, CancellationToken cancellationToken)
    {
        await Task.WhenAny(task, attempt.Started).WaitAsync(cancellationToken);
        if (task.IsCompleted)
            return false;

        await using var connection = await database.DataSource.OpenConnectionAsync(cancellationToken);
        await using var command = new NpgsqlCommand(
            "SELECT EXISTS (SELECT 1 FROM pg_locks WHERE pid = $1 AND locktype = 'advisory' AND NOT granted)", connection);
        command.Parameters.AddWithValue(await attempt.Started);
        while (!task.IsCompleted)
        {
            if (await command.ExecuteScalarAsync(cancellationToken) is true)
                return true;
            await Task.Delay(10, cancellationToken);
        }
        return false;
    }

    private sealed class OwnershipReadBarrier : DbCommandInterceptor
    {
        private readonly TaskCompletionSource _reached = new(TaskCreationOptions.RunContinuationsAsynchronously);
        private readonly TaskCompletionSource _release = new(TaskCreationOptions.RunContinuationsAsynchronously);
        public Task Reached => _reached.Task;
        public void Release() => _release.TrySetResult();

        public override async ValueTask<InterceptionResult<DbDataReader>> ReaderExecutingAsync(
            DbCommand command, CommandEventData eventData, InterceptionResult<DbDataReader> result,
            CancellationToken cancellationToken = default)
        {
            if (command.CommandText.Contains("\"UploadedFiles\"", StringComparison.Ordinal)
                && command.CommandText.Contains("Uploaders", StringComparison.Ordinal))
            {
                _reached.TrySetResult();
                await _release.Task.WaitAsync(Safety, cancellationToken);
            }
            return result;
        }
    }

    private sealed class TreeLockAttempt : DbCommandInterceptor
    {
        private readonly TaskCompletionSource<int> _started = new(TaskCreationOptions.RunContinuationsAsynchronously);
        public Task<int> Started => _started.Task;

        public override ValueTask<InterceptionResult<int>> NonQueryExecutingAsync(
            DbCommand command, CommandEventData eventData, InterceptionResult<int> result,
            CancellationToken cancellationToken = default)
        {
            if (command.CommandText.Contains("pg_advisory_xact_lock", StringComparison.Ordinal))
                _started.TrySetResult(((NpgsqlConnection)command.Connection!).ProcessID);
            return ValueTask.FromResult(result);
        }
    }

    private sealed class CommandCounter : DbCommandInterceptor
    {
        public int Commands { get; private set; }

        public override ValueTask<InterceptionResult<DbDataReader>> ReaderExecutingAsync(
            DbCommand command, CommandEventData eventData, InterceptionResult<DbDataReader> result,
            CancellationToken cancellationToken = default)
        {
            Commands++;
            return ValueTask.FromResult(result);
        }
    }
}
