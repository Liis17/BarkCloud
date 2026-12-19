using BarkCloud.Drive.Engine.Tests.Fakes;
using BarkCloud.Proto.Files;
using DokanNet;
using Google.Protobuf.WellKnownTypes;

namespace BarkCloud.Drive.Engine.Tests;

public sealed class FindFilesOverlayTests
{
    [Fact]
    public void Index_uses_first_index_across_both_keys_and_does_not_consume_matches()
    {
        var index = new LocalListingIndex(5);
        index.Add(0, null, "First");
        index.Add(1, "ABC", "Second");
        index.Add(2, "ABC", "SECOND");
        index.Add(3, "", "Third");
        index.Add(4, "def", "FIRST");

        Assert.Equal(0, index.Find("ABC", "FIRST"));   // имя раньше ID
        Assert.Equal(1, index.Find("ABC", "third"));   // ID раньше имени
        Assert.Equal(1, index.Find("ABC", "second"));  // первые дубликаты
        Assert.Equal(1, index.Find("ABC", "second"));  // ещё одна облачная строка
        Assert.Equal(3, index.Find("", "other"));     // пустой ID валиден; null у первой записи не ключ
        Assert.Equal(-1, index.Find("abc", "other")); // регистр ID значим
    }

    [Fact]
    public void FindFiles_only_deduplicates_the_local_tail_and_preserves_cloud_order_and_metadata()
    {
        using var temp = new TestDirectory();
        var cloud = new FakeCloud();
        var created = DateTime.UnixEpoch.AddDays(1);
        var updated = created.AddMinutes(3);
        var listing = new DirectoryListingDetailed
        {
            Subdirs = { new BarkCloud.Proto.Files.DirectoryInfo { Name = "Folder", CreatedAt = Timestamp.FromDateTime(created) } },
            Files =
            {
                Row("id", "ALPHA"), Row("id", "alpha"), Row("id", "renamed"),
                Row("foo", "Cloud", 42, updated), Row("bar", "Cloud", 43, updated),
            },
        };
        cloud.Invoker.Handle<ListDirectoryRequest, DirectoryListingDetailed>(FakeCloudMethods.ListDirectoryDetailed, _ => listing);
        using var gateway = cloud.CreateGateway(temp.Path("cache"));
        var fs = new BarkCloudFileSystem(gateway, temp.Path("write"));
        foreach (var local in new[]
        {
            Local("Alpha", 1), Local("ViaId", 2, "id"), Local("fOlDeR", 3),
            Local("tail", 4), Local("TAIL", 5), Local("unrelated", 6, directoryId: "other"),
        })
            Assert.True(fs.RegisterLocalFile(local));

        var files = List(fs);
        Assert.Equal(new[] { "Folder", "Alpha", "Alpha", "ViaId", "Cloud", "Cloud", "tail" },
            files.Select(f => f.FileName));
        Assert.Equal(new long[] { 0, 1, 1, 2, 42, 43, 4 }, files.Select(f => f.Length));
        Assert.Equal(FileAttributes.Directory, files[0].Attributes);
        Assert.Equal(created, files[0].CreationTime);
        Assert.All(files.Skip(1), f => Assert.Equal(FileAttributes.Normal, f.Attributes));
        Assert.Equal(updated, files[4].LastWriteTime);
        Assert.Equal(updated, files[4].LastAccessTime);
        Assert.Equal(DateTime.UnixEpoch, files[1].CreationTime);
    }

    [Fact]
    public void FindFiles_reads_attached_id_after_listing_but_keeps_session_membership_from_before_rpc()
    {
        using var temp = new TestDirectory();
        var cloud = new FakeCloud();
        using var gateway = cloud.CreateGateway(temp.Path("cache"));
        var fs = new BarkCloudFileSystem(gateway, temp.Path("write"));
        var hidden = Local("previous-user", 99);
        hidden.OpenCount = 1;
        fs.RegisterOutboxPending(Pending(hidden, "hidden-key"), hidden);
        fs.UpdateOutboxSession(null); // старый хэндл остаётся в _openOutboxFiles, но не в новом каталоге

        var original = Local("local-name", 7);
        Assert.True(fs.RegisterLocalFile(original));
        cloud.Invoker.Handle<ListDirectoryRequest, DirectoryListingDetailed>(FakeCloudMethods.ListDirectoryDetailed, _ =>
        {
            // Закончилась привязка уже известного файла. В _localFiles и _pendingFiles теперь одна ссылка.
            fs.RegisterOutboxPending(Pending(original, "visible-key", "attached"), original);
            Assert.True(fs.RegisterLocalFile(Local("registered-during-rpc", 8)));
            return new DirectoryListingDetailed { Files = { Row("attached", "server-name") } };
        });

        Assert.Equal(new[] { "local-name" }, List(fs).Select(f => f.FileName));
        Assert.Equal(new[] { "local-name", "registered-during-rpc" }, List(fs).Select(f => f.FileName));
    }

    private static IList<FileInformation> List(BarkCloudFileSystem fs)
    {
        Assert.Equal(DokanResult.Success, fs.FindFiles("\\", out var files, new FakeDokanFileInfo()));
        return files;
    }

    private static LocalFile Local(string name, long length, string? entryId = null, string directoryId = "") => new()
    {
        Path = "\\handle-" + length, Name = name, DirectoryId = directoryId, TempPath = "",
        ExistingEntryId = entryId, ExistingNode = new ResolvedNode { Length = length, Created = DateTime.UnixEpoch },
    };

    private static FileEntryDetailed Row(string id, string name, long length = 0, DateTime? updated = null) => new()
    {
        Entry = new FileEntryInfo { Id = id, Name = name },
        File = new UploadFileInfo { FileSize = length, UploadedAt = Timestamp.FromDateTime(updated ?? DateTime.UnixEpoch) },
    };

    private static UploadOutboxEntry Pending(LocalFile local, string id, string? entryId = null) => new()
    {
        Id = id, Name = local.Name, DirectoryId = local.DirectoryId, DataPath = local.TempPath,
        ExistingEntryId = entryId,
    };
}
