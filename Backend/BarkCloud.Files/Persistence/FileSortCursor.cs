using System.Buffers.Text;
using System.Globalization;
using System.Text.Json;

using BarkCloud.Files.Domain;
using BarkCloud.Shared.Exceptions.Files;

namespace BarkCloud.Files.Persistence;

/// <summary>Страница сортированного листинга; Next == null — страниц больше нет.</summary>
public sealed record SortedPage<T>(List<T> Items, FileSortCursor? Next);

/// <summary>
/// Непрозрачный для клиента курсор сортированного листинга: порядок и ключ последней строки.
/// Порядок хранится в самом курсоре, поэтому смена настроек папки в другой вкладке не ломает начатый обход.
/// </summary>
public sealed record FileSortCursor(FileSort Sort, bool Descending, string[] Keys, Guid Id)
{
    public static FileSortCursor ForDate(FileSort sort, bool descending, DateTime at, Guid id) =>
        new(sort, descending, [at.Ticks.ToString(CultureInfo.InvariantCulture)], id);

    public DateTime DateKey() => long.TryParse(Keys[0], CultureInfo.InvariantCulture, out var ticks)
        && ticks >= DateTime.MinValue.Ticks && ticks <= DateTime.MaxValue.Ticks
            ? new DateTime(ticks, DateTimeKind.Utc)
            : throw new FileSortInvalidException();

    public int IntKey() => int.TryParse(Keys[0], CultureInfo.InvariantCulture, out var value)
        ? value
        : throw new FileSortInvalidException();

    public string Encode() => Base64Url.EncodeToString(JsonSerializer.SerializeToUtf8Bytes(this));

    /// <summary>Разбирает курсор клиента; <paramref name="allowed"/> — сортировки, которые умеет листинг.</summary>
    public static FileSortCursor Decode(string value, params FileSort[] allowed)
    {
        FileSortCursor? cursor;
        try
        {
            cursor = JsonSerializer.Deserialize<FileSortCursor>(Base64Url.DecodeFromChars(value));
        }
        catch (Exception error) when (error is FormatException or JsonException)
        {
            throw new FileSortInvalidException();
        }

        if (cursor is null || !allowed.Contains(cursor.Sort) || cursor.Keys is null
            || cursor.Keys.Length != (cursor.Sort == FileSort.Type ? 3 : 1) || cursor.Keys.Any(key => key is null))
            throw new FileSortInvalidException();
        return cursor;
    }
}
