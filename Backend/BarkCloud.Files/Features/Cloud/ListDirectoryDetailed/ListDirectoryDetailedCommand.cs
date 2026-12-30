using BarkCloud.Proto.Files;

using MediatR;

using FileSort = BarkCloud.Files.Domain.FileSort;

namespace BarkCloud.Files.Features.Cloud.ListDirectoryDetailed;

public class ListDirectoryDetailedCommand : IRequest<DirectoryListingDetailed>
{
    /// <summary>
    /// Идентификатор директории. null означает корень владельца.
    /// </summary>
    public Guid? DirectoryId { get; set; }

    /// <summary>
    /// Размер страницы. Ноль означает значение по умолчанию.
    /// </summary>
    public int Limit { get; set; }

    /// <summary>
    /// Имя последнего элемента предыдущей страницы.
    /// </summary>
    public string? CursorName { get; set; }

    /// <summary>
    /// Идентификатор записи последнего элемента предыдущей страницы.
    /// </summary>
    public Guid? CursorEntryId { get; set; }

    /// <summary>
    /// Облегчённые страницы для полного обхода папки: больший лимит, без превью и ссылок,
    /// подпапки только на первой странице.
    /// </summary>
    public bool Compact { get; set; }

    public FileSort Sort { get; set; }

    public bool SortDescending { get; set; }

    /// <summary>Взять сортировку из сохранённых настроек папки и вернуть их в ответе.</summary>
    public bool UseSavedView { get; set; }

    /// <summary>Курсор сортированного листинга. Хранит порядок, поэтому важнее остальных полей сортировки.</summary>
    public string? Cursor { get; set; }
}
