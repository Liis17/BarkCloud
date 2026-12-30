using BarkCloud.Files.Domain;
using BarkCloud.Files.Mapping;
using BarkCloud.Files.Persistence;
using BarkCloud.GrpcServer.XAuth;
using BarkCloud.Shared.Exceptions.Files;

using MediatR;

using DirectoryNotFoundException = BarkCloud.Shared.Exceptions.Files.DirectoryNotFoundException;
using DirectoryView = BarkCloud.Proto.Files.DirectoryView;

namespace BarkCloud.Files.Features.Cloud.SetDirectoryView;

/// <summary>Сохраняет вид и сортировку одной папки владельца. Подпапки настройку не наследуют.</summary>
public class SetDirectoryViewCommandHandler : IRequestHandler<SetDirectoryViewCommand, DirectoryView>
{
    private readonly ICloudHierarchyStorage _storage;
    private readonly UserContext _userContext;

    public SetDirectoryViewCommandHandler(ICloudHierarchyStorage storage, UserContext userContext)
    {
        _storage = storage;
        _userContext = userContext;
    }

    public async Task<DirectoryView> Handle(SetDirectoryViewCommand request, CancellationToken cancellationToken)
    {
        if (!Enum.IsDefined(request.Mode) || !Enum.IsDefined(request.Sort))
            throw new FileSortInvalidException();

        if (request.DirectoryId.HasValue)
        {
            var directory = await _storage.GetDirectoryAsNoTracking(request.DirectoryId.Value, cancellationToken);
            if (directory is null)
                throw new DirectoryNotFoundException();
            if (directory.OwnerId != _userContext.UserId)
                throw new CloudAccessDeniedException();
        }

        var settings = new DirectoryViewSettings
        {
            OwnerId = _userContext.UserId,
            DirectoryId = request.DirectoryId ?? CloudHierarchyStorage.RootDirectoryId,
            Mode = request.Mode,
            Sort = request.Sort,
            SortDescending = request.SortDescending
        };
        await _storage.SaveDirectoryView(settings, cancellationToken);
        return settings.ToGrpc();
    }
}
