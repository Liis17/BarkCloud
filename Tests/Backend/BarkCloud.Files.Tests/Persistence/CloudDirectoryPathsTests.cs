using BarkCloud.Files.Domain;
using BarkCloud.Files.Persistence;
using BarkCloud.Files.Tests._Helpers;

namespace BarkCloud.Files.Tests.Persistence;

public sealed class CloudDirectoryPathsTests
{
    private const long OwnerId = 42;

    [Fact]
    public async Task GetDirectoryPaths_BuildsPathsFromRoot()
    {
        using var database = new SqliteFilesContext();
        var music = Directory("Музыка");
        var games = Directory("Игры", music.Id);
        var deep = Directory("OST", games.Id);
        var foreign = Directory("Чужая", ownerId: 999);
        database.Context.CloudDirectories.AddRange(music, games, deep, foreign);
        await database.Context.SaveChangesAsync();

        var paths = await new CloudHierarchyStorage(database.Context).GetDirectoryPaths(
            OwnerId, [CloudHierarchyStorage.RootDirectoryId, music.Id, deep.Id, foreign.Id]);

        paths.Should().BeEquivalentTo(new Dictionary<Guid, string>
        {
            [CloudHierarchyStorage.RootDirectoryId] = "/",
            [music.Id] = "/Музыка",
            [deep.Id] = "/Музыка/Игры/OST",
            // Чужая папка не читается и не раскрывает имя.
            [foreign.Id] = "/"
        });
    }

    private static CloudDirectory Directory(string name, Guid? parentId = null, long ownerId = OwnerId) => new()
    {
        Id = Guid.NewGuid(), OwnerId = ownerId, ParentId = parentId, Name = name,
        CreatedAt = DateTime.UtcNow, UpdatedAt = DateTime.UtcNow
    };
}
