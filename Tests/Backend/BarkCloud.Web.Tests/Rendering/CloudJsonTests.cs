using BarkCloud.Proto.Files;
using BarkCloud.Web.Rendering;
using Google.Protobuf.WellKnownTypes;
using DirectoryInfo = BarkCloud.Proto.Files.DirectoryInfo;

namespace BarkCloud.Web.Tests.Rendering;

public class CloudJsonTests
{
    private static UploadFileInfo SampleFile() => new()
    {
        Id = "f1",
        FileName = "photo.jpg",
        FileSize = 2048,
        MediaKind = MediaKind.Photo,
        ImageWidth = 1920,
        ImageHeight = 1080
    };

    [Fact]
    public void Media_BuildsCardWithFileMetadata()
    {
        var card = (Dictionary<string, object?>)CloudJson.Media(SampleFile());

        card["id"].Should().Be("f1");
        card["name"].Should().Be("photo.jpg");
        card["ext"].Should().Be("JPG");
        card["kind"].Should().Be("photo");
        card["iconKind"].Should().Be("img");
        card["size"].Should().Be(2048L);
        card["sizeLabel"].Should().Be("2 КБ");
        card["width"].Should().Be(1920);
        card["height"].Should().Be(1080);
        card["placeholder"].Should().BeNull();
    }

    [Fact]
    public void Media_EmbedsPlaceholderInSameJsonResponse()
    {
        var file = SampleFile();
        file.Placeholder = new FilePlaceholderInfo
        {
            Colors = { Enumerable.Repeat("#112233", 9) }, AspectRatio = 1.5f
        };

        var card = CloudJson.Media(file);
        using var json = System.Text.Json.JsonDocument.Parse(System.Text.Json.JsonSerializer.Serialize(card));

        var placeholder = json.RootElement.GetProperty("placeholder");
        placeholder.GetProperty("colors").EnumerateArray().Select(c => c.GetString())
            .Should().Equal(Enumerable.Repeat("#112233", 9));
        placeholder.GetProperty("aspectRatio").GetSingle().Should().Be(1.5f);
    }

    [Fact]
    public void Media_PreviewsOnlyWithUrl_OrderedByTargetWidth()
    {
        var file = SampleFile();
        file.Previews.Add(new FilePreviewInfo { TargetWidth = 1024, ActualWidth = 1000, PreviewUrl = "u1024" });
        file.Previews.Add(new FilePreviewInfo { TargetWidth = 128, ActualWidth = 120, PreviewUrl = "u128" });
        file.Previews.Add(new FilePreviewInfo { TargetWidth = 512, PreviewUrl = "" }); // без URL — отфильтровывается

        var card = (Dictionary<string, object?>)CloudJson.Media(file);
        var previews = ((System.Collections.IEnumerable)card["previews"]!).Cast<object>().ToArray();

        previews.Should().HaveCount(2);
        previews[0].GetType().GetProperty("target")!.GetValue(previews[0]).Should().Be(128);
        previews[1].GetType().GetProperty("target")!.GetValue(previews[1]).Should().Be(1024);
        previews[0].GetType().GetProperty("w")!.GetValue(previews[0]).Should().Be(120);
    }

    [Fact]
    public void MediaItem_AddsEntryFields()
    {
        var item = new UserImageItem
        {
            File = SampleFile(),
            EntriesCount = 2,
            EntryNames = { "a.jpg", "b.jpg" },
            EntryIds = { "e1", "e2" }
        };

        var card = (Dictionary<string, object?>)CloudJson.MediaItem(item);

        card["entriesCount"].Should().Be(2);
        ((string[])card["entryNames"]!).Should().Equal("a.jpg", "b.jpg");
        ((string[])card["entryIds"]!).Should().Equal("e1", "e2");
        card["name"].Should().Be("photo.jpg");
    }

    [Fact]
    public void DirView_MapsConfiguredAndUnsetValues()
    {
        CloudJson.DirView(null).Should().BeNull();
        CloudJson.DirView(new DirectoryView()).Should().BeEquivalentTo(new { mode = (string?)null, sort = (string?)null, desc = false });
        CloudJson.DirView(new DirectoryView { Mode = DirectoryViewMode.DirectoryViewGrid, Sort = FileSort.TakenAt, SortDescending = true })
            .Should().BeEquivalentTo(new { mode = "grid", sort = "taken", desc = true });
    }

    [Theory]
    [InlineData("name", FileSort.Name)]
    [InlineData("uploaded", FileSort.UploadedAt)]
    [InlineData("taken", FileSort.TakenAt)]
    [InlineData("type", FileSort.Type)]
    [InlineData(null, FileSort.Default)]
    [InlineData("прочее", FileSort.Default)]
    public void ParseSort_MapsQueryValue(string? value, FileSort expected) =>
        CloudJson.ParseSort(value).Should().Be(expected);

    [Fact]
    public void Dir_WithSize_AddsFormattedSizeLabel()
    {
        var directory = new DirectoryInfo { Id = "dir-1", Name = "Фильмы", CreatedAt = Timestamp.FromDateTime(DateTime.UtcNow), UpdatedAt = Timestamp.FromDateTime(DateTime.UtcNow) };

        using var withSize = System.Text.Json.JsonDocument.Parse(System.Text.Json.JsonSerializer.Serialize(CloudJson.Dir(directory, 2048)));
        using var withoutSize = System.Text.Json.JsonDocument.Parse(System.Text.Json.JsonSerializer.Serialize(CloudJson.Dir(directory)));

        withSize.RootElement.GetProperty("sizeLabel").GetString().Should().Be("2 КБ");
        withoutSize.RootElement.GetProperty("sizeLabel").ValueKind.Should().Be(System.Text.Json.JsonValueKind.Null);
    }


    [Fact]
    public void DirProperties_MapsDirectoryCountsAndVisibilityFields()
    {
        var createdAt = new DateTime(2026, 1, 1, 10, 0, 0, DateTimeKind.Utc);
        var updatedAt = createdAt.AddDays(1);
        var properties = new DirectoryProperties
        {
            Directory = new DirectoryInfo
            {
                Id = "dir-1",
                Name = "Фотографии",
                CreatedAt = Timestamp.FromDateTime(createdAt),
                UpdatedAt = Timestamp.FromDateTime(updatedAt)
            },
            FileCount = 3,
            FolderCount = 2,
            TotalSizeBytes = 1234,
            Inherit = true,
            HideFromGallery = false,
            HideFromSearch = true,
            EffectiveHideFromGallery = true,
            EffectiveHideFromSearch = false,
            HasParent = true
        };

        using var json = System.Text.Json.JsonDocument.Parse(
            System.Text.Json.JsonSerializer.Serialize(CloudJson.DirProperties(properties)));
        var card = json.RootElement;

        card.GetProperty("id").GetString().Should().Be("dir-1");
        card.GetProperty("name").GetString().Should().Be("Фотографии");
        DateTimeOffset.Parse(card.GetProperty("createdAt").GetString()!).Should().Be(new DateTimeOffset(createdAt));
        DateTimeOffset.Parse(card.GetProperty("updatedAt").GetString()!).Should().Be(new DateTimeOffset(updatedAt));
        card.GetProperty("fileCount").GetInt64().Should().Be(3);
        card.GetProperty("folderCount").GetInt64().Should().Be(2);
        card.GetProperty("totalSize").GetInt64().Should().Be(1234);
        card.GetProperty("inherit").GetBoolean().Should().BeTrue();
        card.GetProperty("hideFromGallery").GetBoolean().Should().BeFalse();
        card.GetProperty("hideFromSearch").GetBoolean().Should().BeTrue();
        card.GetProperty("effectiveHideFromGallery").GetBoolean().Should().BeTrue();
        card.GetProperty("effectiveHideFromSearch").GetBoolean().Should().BeFalse();
        card.GetProperty("hasParent").GetBoolean().Should().BeTrue();
    }

    [Theory]
    [InlineData(MediaKind.Photo, "photo")]
    [InlineData(MediaKind.Video, "video")]
    [InlineData(MediaKind.Document, "document")]
    [InlineData(MediaKind.Audio, "audio")]
    [InlineData(MediaKind.Other, "other")]
    public void Media_MapsMediaKindName(MediaKind kind, string expected)
    {
        var file = SampleFile();
        file.MediaKind = kind;
        var card = (Dictionary<string, object?>)CloudJson.Media(file);
        card["kind"].Should().Be(expected);
    }
}
