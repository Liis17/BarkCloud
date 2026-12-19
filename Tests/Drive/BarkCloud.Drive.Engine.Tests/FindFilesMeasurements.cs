using System.Diagnostics;
using BarkCloud.Drive.Engine.Tests.Fakes;
using BarkCloud.Proto.Files;
using DokanNet;
using Microsoft.Extensions.Time.Testing;
using Xunit.Abstractions;

namespace BarkCloud.Drive.Engine.Tests;

public sealed class FindFilesMeasurements(ITestOutputHelper output)
{
    // Для замера исполняется этот же файл на обеих ревизиях. Нет порогов времени в CI.
    // BARKCLOUD_BENCH_FINDFILES=1 dotnet test -c Release --filter FullyQualifiedName~FindFilesMeasurements --logger "console;verbosity=detailed"
    [Fact]
    public void Lists_mixed_overlay_with_a_warm_cloud_snapshot()
    {
        var measure = Environment.GetEnvironmentVariable("BARKCLOUD_BENCH_FINDFILES") == "1";
        foreach (var size in measure ? new[] { 100, 1000, 5000 } : new[] { 8 })
        {
            using var temp = new TestDirectory();
            var cloud = new FakeCloud();
            var directory = new DirectoryListingDetailed();
            cloud.Invoker.Handle<ListDirectoryRequest, DirectoryListingDetailed>(
                FakeCloudMethods.ListDirectoryDetailed, _ => directory);
            using var gateway = cloud.CreateGateway(temp.Path("cache"), new FakeTimeProvider());
            var fs = new BarkCloudFileSystem(gateway, temp.Path("write"));
            var expected = new List<string>();
            for (var i = 0; i < size; i++)
            {
                var name = $"local-{i}";
                Assert.True(fs.RegisterLocalFile(new LocalFile
                {
                    Path = "\\" + name, DirectoryId = "", Name = name, TempPath = "",
                    ExistingEntryId = i % 4 == 0 ? null : $"id-{i}",
                    ExistingNode = new ResolvedNode { Length = i },
                }));
            }
            for (var i = size - 1; i >= 0; i--)
            {
                var mode = i % 4;
                var id = mode is 1 or 2 ? $"id-{i}" : $"cloud-{i}";
                var name = mode switch { 0 => $"LOCAL-{i}", 1 => $"renamed-{i}", 2 => $"local-{i}", _ => $"remote-{i}" };
                directory.Files.Add(new FileEntryDetailed
                {
                    Entry = new FileEntryInfo { Id = id, Name = name }, File = new UploadFileInfo { FileSize = i },
                });
                expected.Add(mode == 3 ? name : $"local-{i}");
            }
            for (var i = 3; i < size; i += 4)
                expected.Add($"local-{i}");

            var handle = new FakeDokanFileInfo();
            Assert.Equal(DokanResult.Success, fs.FindFiles("\\", out var first, handle));
            Assert.Equal(expected, first.Select(x => x.FileName));
            if (!measure) continue;

            var repeats = size <= 100 ? 50 : size <= 1000 ? 5 : 1;
            double Sample()
            {
                var start = Stopwatch.GetTimestamp();
                for (var r = 0; r < repeats; r++)
                {
                    if (fs.FindFiles("\\", out var rows, handle) != DokanResult.Success || rows.Count != expected.Count)
                        throw new InvalidOperationException("Unexpected listing");
                }
                return Stopwatch.GetElapsedTime(start).TotalMilliseconds / repeats;
            }
            for (var i = 0; i < 2; i++) Sample();
            var samples = Enumerable.Range(0, 9).Select(_ => Sample()).Order().ToArray();
            output.WriteLine($"FindFiles({size} cloud + {size} local): median {samples[4]:F3} ms (9 samples)");
        }
    }
}
