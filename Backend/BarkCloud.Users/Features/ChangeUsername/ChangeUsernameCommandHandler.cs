using BarkCloud.GrpcServer.XAuth;
using BarkCloud.Shared.Exceptions.Identity;
using BarkCloud.Users.Infrastructure;
using BarkCloud.Users.Persistence.Contexts;
using BarkCloud.Users.Persistence.Services;
using BarkCloud.Users.Services;

using MediatR;

namespace BarkCloud.Users.Features.ChangeUsername;

public class ChangeUsernameCommandHandler : IRequestHandler<ChangeUsernameCommand>
{

    private readonly UserContext _userContext;
    private readonly IUsersStorage _usersStorage;
    private readonly ReservedUsernamesService _reservedUsernamesService;
    private readonly UserInfoQueueSender _userInfoQueueSender;
    private readonly ILogger<ChangeUsernameCommandHandler> _logger;
    private readonly UsersContext _context;


    public ChangeUsernameCommandHandler(UserContext userContext, IUsersStorage usersStorage, ReservedUsernamesService reservedUsernamesService,
        UserInfoQueueSender userInfoQueueSender, ILogger<ChangeUsernameCommandHandler> logger, UsersContext context)
    {
        _userContext = userContext;
        _usersStorage = usersStorage;
        _reservedUsernamesService = reservedUsernamesService;
        _userInfoQueueSender = userInfoQueueSender;
        _logger = logger;
        _context = context;
    }

    public async Task Handle(ChangeUsernameCommand request, CancellationToken cancellationToken)
    {
        var username = request.Username?.Trim();

        _logger.LogInformation(
            "Начало изменения username для пользователя {UserId}: '{Username}'",
            _userContext.UserId,
            username
        );

        if (_reservedUsernamesService.IsReserved(username))
        {
            _logger.LogWarning("Username {Username} является зарезервированным именем", username);
            throw new UsernameReservedException();
        }

        await using var transaction = await _context.Database.BeginTransactionAsync(cancellationToken);
        await _usersStorage.ChangeUsername(_userContext.UserId, username);

        _logger.LogDebug(
            "Отправка события об изменении username в очередь RabbitMQ для пользователя {UserId}",
            _userContext.UserId
        );

        await _userInfoQueueSender.UsernameChangedEvent(_userContext.UserId, username);
        await transaction.CommitAsync(cancellationToken);

        _logger.LogInformation(
            "Username успешно изменен для пользователя {UserId}",
            _userContext.UserId
        );
    }
}
