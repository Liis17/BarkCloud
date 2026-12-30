using BarkCloud.Files.Domain;

using ProtoDirectoryView = BarkCloud.Proto.Files.DirectoryView;
using ProtoFileSort = BarkCloud.Proto.Files.FileSort;
using ProtoViewMode = BarkCloud.Proto.Files.DirectoryViewMode;

namespace BarkCloud.Files.Mapping;

public static class DirectoryViewMapping
{
    public static ProtoDirectoryView ToGrpc(this DirectoryViewSettings settings) => new()
    {
        Mode = (ProtoViewMode)(int)settings.Mode,
        Sort = (ProtoFileSort)(int)settings.Sort,
        SortDescending = settings.SortDescending
    };
}
