using BarkCloud.Proto.Files;

using MediatR;

using DirectoryViewMode = BarkCloud.Files.Domain.DirectoryViewMode;
using FileSort = BarkCloud.Files.Domain.FileSort;

namespace BarkCloud.Files.Features.Cloud.SetDirectoryView;

public class SetDirectoryViewCommand : IRequest<DirectoryView>
{
    /// <summary>null — корень владельца.</summary>
    public Guid? DirectoryId { get; set; }

    public DirectoryViewMode Mode { get; set; }

    public FileSort Sort { get; set; }

    public bool SortDescending { get; set; }
}
