using BarkCloud.GrpcServer.XAuth;
using BarkCloud.Users.Infrastructure;
using BarkCloud.Users.Persistence.Contexts;
using BarkCloud.Users.Persistence.Services;

using MediatR;

namespace BarkCloud.Users.Features.ChangeName;

public class ChangeNameCommandHandler : IRequestHandler<ChangeNameCommand>
{
    private readonly UserContext _userContext;
    private readonly IUsersStorage _usersStorage;
    private readonly UserInfoQueueSender _userInfoQueueSender;
    private readonly ILogger<ChangeNameCommandHandler> _logger;
    private readonly UsersContext _context;

    public ChangeNameCommandHandler(UserContext userContext, IUsersStorage usersStorage, UserInfoQueueSender userInfoQueueSender,
        ILogger<ChangeNameCommandHandler> logger, UsersContext context)
    {
        _userContext = userContext;
        _usersStorage = usersStorage;
        _userInfoQueueSender = userInfoQueueSender;
        _logger = logger;
        _context = context;
    }

    public async Task Handle(ChangeNameCommand request, CancellationToken cancellationToken)
    {
        var firstName = request.FirstName?.Trim();
        var lastName = request.LastName?.Trim();

        _logger.LogInformation(
            "Начало изменения имени для пользователя {UserId}: '{FirstName} {LastName}'",
            _userContext.UserId,
            firstName,
            lastName
        );

        await using var transaction = await _context.Database.BeginTransactionAsync(cancellationToken);
        await _usersStorage.ChangeName(_userContext.UserId, firstName, lastName);

        _logger.LogDebug(
            "Отправка события об изменении имени в очередь RabbitMQ для пользователя {UserId}",
            _userContext.UserId
        );

        await _userInfoQueueSender.NameChangedEvent(_userContext.UserId, firstName, lastName);
        await transaction.CommitAsync(cancellationToken);

        _logger.LogInformation(
            "Изменение имени успешно завершено для пользователя {UserId}",
            _userContext.UserId
        );
    }
}
