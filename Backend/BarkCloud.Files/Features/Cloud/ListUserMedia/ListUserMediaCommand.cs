using BarkCloud.Proto.Files;

using MediatR;

using DomainMediaKind = BarkCloud.Files.Domain.MediaKind;
using FileSort = BarkCloud.Files.Domain.FileSort;

namespace BarkCloud.Files.Features.Cloud.ListUserMedia;

public class ListUserMediaCommand : IRequest<ListUserMediaResponse>
{
    /// <summary>
    /// Категория медиа для листинга (Photo / Video).
    /// </summary>
    public DomainMediaKind Kind { get; set; }

    public int Limit { get; set; }

    /// <summary>
    /// Курсор по дате создания (exclusive). null означает «с самых новых».
    /// </summary>
    public DateTime? CursorCreatedAt { get; set; }

    /// <summary>
    /// Tie-breaker для записей с одинаковым CreatedAt. null если курсор не задан.
    /// </summary>
    public Guid? CursorFileId { get; set; }

    /// <summary>Default — прежний порядок от новых загрузок к старым.</summary>
    public FileSort Sort { get; set; }

    public bool SortDescending { get; set; }

    /// <summary>Курсор явной сортировки. Хранит порядок, поэтому важнее Sort и SortDescending.</summary>
    public string? Cursor { get; set; }
}
