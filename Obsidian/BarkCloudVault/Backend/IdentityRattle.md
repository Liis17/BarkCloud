# Identity на Rattle

Parent: [[Index]] · See also: [[Backend/Identity]], [[Backend/IdentityNotificationOutbox]]

Backend/BarkCloud.Identity.Rattle реализует 26 методов трёх gRPC-сервисов. FastAuth остаётся UNIMPLEMENTED, как в .NET. CI собирает отдельный образ barkcloud-identity-rattle. Схема БД и Compose прежние. При запуске проверяется наличие миграции 20261207063658_EnforceUniqueAuthUserPropertiesUserId в подготовленной БД. Миграции не применяются. Настройки загружаются из Configuration, флаг регистрации проверяется при запросе.

- src/accounts.rt обрабатывает обе пары создания и подтверждения аккаунта, src/auth.rt проверяет пароль и второй фактор, src/otp.rt управляет email и Authenticator.
- src/outbox.rt доставляет записи [[Backend/IdentityNotificationOutbox]] через RabbitMQ с повтором публикации. src/consumers.rt обрабатывает UserDeleted.
- src/reset.rt реализует запрос и подтверждение сброса, включая отзыв сессий по sid и удаление ключей. Запрос и уведомление сохраняются атомарно по решению владельца. Успех означает постановку в очередь.
- src/location.rt запрашивает геолокацию только при запуске в production. Локальный тест использует имитатор.
- src/revocations.rt реализует SessionRevocationApi.GetRevokedSessions и проверяет отзыв по времени или порогу идентификатора сессии перед пользовательским вызовом. В отличие от кеша .NET проверка идёт прямо в БД. Для GetRevokedSessions выделены отдельная очередь и поток, чтобы ожидание Users не задерживало распространение отзывов.
- src/profile.rt читает ListOtpVerification и ListWebAuthnCredentials.
- src/sessions.rt реализует GetActiveSessions, RemoveActiveSession и Logout. Удаление refresh-токенов и запись порога отзыва выполняются одним запросом. Сбой Users не отменяет отзыв.
- Для лимитов используется X-Real-IP от доверенного прокси с резервным адресом TCP. IPv4-mapped приводится к IPv4, IPv6 к /64. Прямой внешний доступ в обход nginx должен быть закрыт.
- При обрыве канала Crypto следующий обмен завершает сервис с ошибкой для перезапуска контейнера.
- src/tokens.rt обслуживает GetServiceToken и CreateToken. Crypto/Program.cs работает через анонимные каналы, сверяет секреты, подписывает JWT исходным JwtService, поддерживает BCrypt и TOTP. Для Users выпускается служебный JWT Identity с кешированием.
- src/webauthn.rt резервирует попытку BeginWebAuthnAssertion по IP прямого подключения, запрашивает у Crypto параметры FIDO2 и сохраняет challenge на пять минут.
- src/passkeys.rt реализует BeginWebAuthnRegistration, CompleteWebAuthnRegistration и RemoveWebAuthnCredential с блокировкой владельца и проверкой одноразовых разрешений. Crypto проверяет аттестацию FIDO2. Для первой привязки тест получает разрешение через пароль и TOTP.
- src/reauth.rt реализует подтверждение ключом через BeginReauthentication и CompleteReauthentication. Разрешение на пять минут связано с владельцем, сессией, версией безопасности, действием и при удалении с идентификатором ключа. В БД попадает только хеш токена.
- src/email.rt проверяет адрес через Users, сохраняет код вместе с записью в PendingNotifications и привязывает его к запросу. Повторная отправка разрешена через 60 секунд. После пяти попыток код перестаёт приниматься. Доставка на стенде включается отдельно.
- src/password.rt проверяет пароль через Crypto. За 15 минут допускаются пять попыток пароля и десять попыток TOTP на аккаунт. Успешная проверка пароля сбрасывает счётчик пароля. Шаг TOTP расходуется в транзакции выдачи разрешения.
- CompleteWebAuthnAssertion проверяет подпись и владельца ключа через Crypto. src/sessions.rt создаёт сессию и запись [[Backend/IdentityNotificationOutbox]] в транзакции погашения challenge. Регистрация устройства в Users выполняется после коммита. Стенд не отправляет письма и не вызывает внешнюю геолокацию.
- SetPassword в src/password.rt проверяет старый пароль или разрешение на первую установку при наличии ключей. Смена пароля увеличивает версию безопасности и сбрасывает незавершённые операции. Для существующей записи пароля уведомление создаётся в той же транзакции.
- tests/contract.py проверяет исходные proto на временной PostgreSQL с локальными Users и Configuration. При IDENTITY_TEST_OUTBOX=1 дополнительно используется имитатор AMQP. Команды запуска приведены в README проекта.
