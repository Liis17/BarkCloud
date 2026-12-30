using BarkCloud.Files.Persistence;
using BarkCloud.GrpcServer.Metrics;
using BarkCloud.Shared.Queue.Users;

using MassTransit;

using Microsoft.EntityFrameworkCore;

namespace BarkCloud.Files.Consumers;

/// <summary>
/// Реагирует на удаление аккаунта (событие из сервиса Users): очищает облачные данные
/// пользователя — снимает его из Uploaders всех блобов (освобождает квоту) и удаляет
/// каталоги, файловые записи, альбомы и их элементы.
/// </summary>
/// <remarks>
/// Физическое удаление осиротевших блобов из S3 здесь не выполняется — это соответствует
/// поведению ручного удаления (DeleteFileEntry/DeleteDirectory), которое тоже только
/// декрементит Uploaders. Очистку orphan-блобов делает фоновый
/// <see cref="Services.OrphanBlobCleanupService"/>.
/// </remarks>
public class UserDeletedConsumer(
    FilesContext context,
    MetricsCollector metrics,
    ILogger<UserDeletedConsumer> logger)
    : IConsumer<UserDeleted>
{
    public async Task Consume(ConsumeContext<UserDeleted> consumeContext)
    {
        var userId = consumeContext.Message.UserId;

        metrics.Increment("rabbitmq_events_consumed");
        metrics.Increment("user_deleted_received");

        logger.LogInformation("Получено событие удаления аккаунта: UserId={UserId}", userId);

        // Снимаем пользователя из Uploaders всех его блобов (оригиналы, превью, аватары) одним
        // атомарным оператором: целиком записанный список затёр бы параллельно добавленных владельцев.
        var files = await context.RemoveUploaderFromAllAsync(userId);

        // Удаляем владельческие данные иерархии, альбомов и избранного.
        var entries = await context.CloudFileEntries.Where(x => x.OwnerId == userId).ExecuteDeleteAsync();
        var dirs = await context.CloudDirectories.Where(x => x.OwnerId == userId).ExecuteDeleteAsync();
        await context.DirectoryViewSettings.Where(x => x.OwnerId == userId).ExecuteDeleteAsync();
        var albumItems = await context.AlbumItems.Where(x => x.OwnerId == userId).ExecuteDeleteAsync();
        var albums = await context.Albums.Where(x => x.OwnerId == userId).ExecuteDeleteAsync();
        var musicItems = await context.MusicPlaylistItems.Where(x => x.OwnerId == userId).ExecuteDeleteAsync();
        var musicPlaylists = await context.MusicPlaylists.Where(x => x.OwnerId == userId).ExecuteDeleteAsync();
        var musicShares = await context.MusicPlaylistShareLinks.Where(x => x.OwnerId == userId).ExecuteDeleteAsync();
        var musicGrants = await context.MusicPlaylistGrants.Where(x => x.OwnerId == userId || x.RecipientId == userId).ExecuteDeleteAsync();
        var favorites = await context.FavoriteFiles.Where(x => x.OwnerId == userId).ExecuteDeleteAsync();
        var aliases = await context.FileSearchAliases.Where(x => x.OwnerId == userId).ExecuteDeleteAsync();
        var tags = await context.FileTags.Where(x => x.OwnerId == userId).ExecuteDeleteAsync();
        var ratings = await context.FileRatings.Where(x => x.OwnerId == userId).ExecuteDeleteAsync();
        await context.UserTags.Where(x => x.OwnerId == userId).ExecuteDeleteAsync();
        var shares = await context.ShareLinks.Where(x => x.OwnerId == userId).ExecuteDeleteAsync();
        var folderShares = await context.FolderShareLinks.Where(x => x.OwnerId == userId).ExecuteDeleteAsync();
        // Гранты доступа, где пользователь — владелец ИЛИ получатель (не оставляем висящие доступы на/от удалённого).
        var grants = await context.FileGrants.Where(x => x.OwnerId == userId || x.RecipientId == userId).ExecuteDeleteAsync();
        var dirGrants = await context.DirectoryGrants.Where(x => x.OwnerId == userId || x.RecipientId == userId).ExecuteDeleteAsync();

        metrics.Increment("accounts_cleaned_files");

        logger.LogInformation(
            "Данные Files для пользователя {UserId} очищены: блобов откреплено {Files}, записей {Entries}, папок {Dirs}, альбомов {Albums} (элементов {AlbumItems}), избранного {Favorites}, алиасов {Aliases}, тегов {Tags}, оценок {Ratings}, ссылок {Shares}, публичных папок {FolderShares}, грантов файлов {Grants}, грантов папок {DirGrants}",
            userId, files, entries, dirs, albums + musicPlaylists, albumItems + musicItems, favorites, aliases, tags, ratings, shares + musicShares, folderShares, grants + musicGrants, dirGrants);
    }
}
