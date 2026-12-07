# Backend — Account deletion outbox

Parent: [[Backend/Users]] · See also: [[Backend/Identity]], [[Backend/SessionRevocation]], [[Shared/SharedLibraries]]

## Назначение

Обеспечивает атомарное сохранение удаления профиля Users вместе с сообщением `UserDeleted` и профильных изменений вместе с `UserChanged*`, а также фиксирует локальные транзакционные границы связанных операций Identity.

## Источники

| Файл | Символ | Роль |
|---|---|---|
| `Backend/BarkCloud.Users/Features/DeleteAccount/DeleteAccountCommandHandler.cs` | `DeleteAccountCommandHandler` | Транзакция удаления и публикации |
| `Backend/BarkCloud.Users/Features/ChangeName/ChangeNameCommandHandler.cs` | `ChangeNameCommandHandler` | Транзакция изменения имени и события |
| `Backend/BarkCloud.Users/Features/ChangeUsername/ChangeUsernameCommandHandler.cs` | `ChangeUsernameCommandHandler` | Транзакция изменения username и события |
| `Backend/BarkCloud.Users/Features/ChangeBio/ChangeBioCommandHandler.cs` | `ChangeBioCommandHandler` | Транзакция изменения bio и события |
| `Backend/BarkCloud.Users/Features/SetProfilePicture/SetProfilePictureCommandHandler.cs`, `Backend/BarkCloud.Users/Features/SetProfilePictureServer/SetProfilePictureServerCommandHandler.cs` | `SetProfilePictureCommandHandler`, `SetProfilePictureServerCommandHandler` | Транзакция пользовательского и серверного изменения аватара с событием |
| `Backend/BarkCloud.Users/Infrastructure/UserInfoQueueSender.cs` | `UserDeletedEvent` | Публикация через MassTransit Bus Outbox |
| `Backend/BarkCloud.Users/Program.cs` | `AddEntityFrameworkOutbox` | PostgreSQL Bus Outbox |
| `Backend/BarkCloud.Users/Persistence/Contexts/UsersContext.cs` | `UsersContext` | Inbox/outbox модели и каскадные связи |
| `Backend/BarkCloud.Identity/Consumers/UserDeletedConsumer.cs` | `UserDeletedConsumer` | Очистка Identity |
| `Backend/BarkCloud.Identity/Features/ConfirmResetPassword/ConfirmResetPasswordCommandHandler.cs` | `ConfirmResetPassword` | Локальная транзакция смены пароля/сессий |

## Поведение

`DeleteAccountCommandHandler` открывает транзакцию `UsersContext`, удаляет пользователя с каскадными контактами, устройствами и privacy, публикует `UserDeleted` через scoped `IPublishEndpoint` и коммитит. Команды изменения имени, username, bio и аватара (включая серверный путь установки аватара) так же оборачивают сохранение профиля и запись соответствующего `UserChanged*` в одну транзакцию `UsersContext`. Bus Outbox сохраняет событие в PostgreSQL; доставку в RabbitMQ выполняет MassTransit. Ошибка сохранения события откатывает изменение профиля.

`UserDeleted` независимо обрабатывают Identity и Files. В Identity consumer в одной транзакции отзывает сессии и удаляет пароль, свойства аутентификации, reset-запросы и коды подтверждения. Очистка других сервисов происходит асинхронно после публикации события.

`ConfirmResetPassword` открывает транзакцию Identity: условно расходует reset, сохраняет новый хеш и создаёт новую пару токенов; при `revoke_other_sessions=true` также удаляет старые refresh и пишет отзывы. После commit ставится уведомление о смене пароля. Ошибка до commit откатывает изменения этой транзакции. Семантика порогов отзыва описана в [[Backend/SessionRevocation]].

## Ограничения и важные детали

Распределённой транзакции между Users, Identity и Files нет. Локальный outbox сохраняет сообщение рядом с изменением Users; обработка в потребителях происходит отдельно. При повторной доставке потребители должны учитывать повтор события.
