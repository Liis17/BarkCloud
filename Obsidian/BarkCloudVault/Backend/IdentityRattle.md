# Identity на Rattle

Parent: [[Index]] · See also: [[Backend/Identity]], [[Backend/IdentityNotificationOutbox]]

В Backend/BarkCloud.Identity.Rattle ведётся частичный перенос. Рабочим сервисом остаётся .NET. Локальный хост проверяет JWT, обращается к отдельной тестовой PostgreSQL и локальному Users. Рабочая схема, Compose и CI не менялись.

- src/revocations.rt реализует SessionRevocationApi.GetRevokedSessions и проверяет отзыв по времени или порогу идентификатора сессии перед пользовательским вызовом. В отличие от кеша .NET проверка идёт прямо в БД. Для GetRevokedSessions выделены отдельная очередь и поток, чтобы ожидание Users не задерживало распространение отзывов.
- src/profile.rt читает ListOtpVerification и ListWebAuthnCredentials.
- src/sessions.rt реализует GetActiveSessions, RemoveActiveSession и Logout. Удаление refresh-токенов и запись порога отзыва выполняются одним запросом. Сбой Users не отменяет отзыв.
- src/tokens.rt обслуживает GetServiceToken и CreateToken. Crypto/Program.cs работает через анонимные каналы, сверяет секреты, подписывает JWT исходным JwtService, поддерживает BCrypt и TOTP. Для Users выпускается служебный JWT Identity с кешированием.
- src/webauthn.rt резервирует попытку BeginWebAuthnAssertion по IP прямого подключения, запрашивает у Crypto параметры FIDO2 и сохраняет challenge на пять минут.
- src/passkeys.rt реализует BeginWebAuthnRegistration, CompleteWebAuthnRegistration и RemoveWebAuthnCredential с блокировкой владельца и проверкой одноразовых разрешений. Crypto проверяет аттестацию FIDO2. Выдача разрешений пока не перенесена, тест создаёт их в отдельной БД.
- tests/contract.py поднимает временный кластер PostgreSQL и проверяет двенадцать методов по исходным proto. Команды запуска приведены в README проекта.

Остальные методы, включая завершение входа по ключу, вход по паролю, регистрацию учётной записи и изменение OTP, пока не перенесены.
