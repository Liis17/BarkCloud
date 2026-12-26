# Identity на Rattle

Parent: [[Index]] · See also: [[Backend/Identity]], [[Backend/IdentityNotificationOutbox]]

В Backend/BarkCloud.Identity.Rattle ведётся частичный перенос. Рабочим сервисом остаётся .NET. Локальный хост проверяет JWT, обращается к отдельной тестовой PostgreSQL и локальному Users. Рабочая схема, Compose и CI не менялись.

- src/revocations.rt реализует SessionRevocationApi.GetRevokedSessions и проверяет отзыв по времени или порогу идентификатора сессии перед пользовательским вызовом. В отличие от кеша .NET проверка идёт прямо в БД. Для GetRevokedSessions выделены отдельная очередь и поток, чтобы ожидание Users не задерживало распространение отзывов.
- src/profile.rt читает ListOtpVerification и ListWebAuthnCredentials.
- src/sessions.rt реализует GetActiveSessions, RemoveActiveSession и Logout. Удаление refresh-токенов и запись порога отзыва выполняются одним запросом. Сбой Users не отменяет отзыв.
- src/tokens.rt обслуживает GetServiceToken и CreateToken. Crypto/Program.cs работает через анонимные каналы, сверяет секреты, подписывает JWT исходным JwtService, поддерживает BCrypt и TOTP. Для Users выпускается служебный JWT Identity с кешированием.
- src/webauthn.rt резервирует попытку BeginWebAuthnAssertion по IP прямого подключения, запрашивает у Crypto параметры FIDO2 и сохраняет challenge на пять минут.
- src/passkeys.rt реализует BeginWebAuthnRegistration, CompleteWebAuthnRegistration и RemoveWebAuthnCredential с блокировкой владельца и проверкой одноразовых разрешений. Crypto проверяет аттестацию FIDO2. Для первой привязки тест получает разрешение через пароль и TOTP.
- src/reauth.rt реализует подтверждение ключом через BeginReauthentication и CompleteReauthentication. Разрешение на пять минут связано с владельцем, сессией, версией безопасности, действием и при удалении с идентификатором ключа. В БД попадает только хеш токена.
- src/email.rt проверяет адрес через Users, сохраняет код вместе с записью в PendingNotifications и привязывает его к запросу. Повторная отправка разрешена через 60 секунд. После пяти попыток код перестаёт приниматься. Доставка на стенде отключена.
- src/password.rt проверяет пароль через Crypto. За 15 минут допускаются пять попыток пароля и десять попыток TOTP на аккаунт. Успешная проверка пароля сбрасывает счётчик пароля. Шаг TOTP расходуется в транзакции выдачи разрешения.
- CompleteWebAuthnAssertion проверяет подпись и владельца ключа через Crypto. src/sessions.rt создаёт сессию и запись [[Backend/IdentityNotificationOutbox]] в транзакции погашения challenge. Регистрация устройства в Users выполняется после коммита. Стенд не отправляет письма и не вызывает внешнюю геолокацию.
- SetPassword в src/password.rt проверяет старый пароль или разрешение на первую установку при наличии ключей. Смена пароля увеличивает версию безопасности и сбрасывает незавершённые операции. Для существующей записи пароля уведомление создаётся в той же транзакции.
- src/reset.rt реализует ResetPassword. По решению владельца запрос и письмо типа 4 записываются атомарно. Сбой RabbitMQ не отменяет запрос. Доставляет .NET NotificationOutboxWorker, срок кода остаётся пять минут. ConfirmResetPassword пока не перенесён.
- tests/contract.py поднимает временный кластер PostgreSQL и проверяет семнадцать методов по исходным proto. Команды запуска приведены в README проекта.

Остальные методы, включая вход по паролю, регистрацию учётной записи и изменение OTP, пока не перенесены.
