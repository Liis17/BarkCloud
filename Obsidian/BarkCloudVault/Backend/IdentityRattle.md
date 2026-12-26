# Identity на Rattle

Parent: [[Index]] · See also: [[Backend/Identity]], [[Backend/IdentityNotificationOutbox]]

В Backend/BarkCloud.Identity.Rattle ведётся частичный перенос. Рабочим сервисом остаётся .NET. Локальный хост проверяет JWT, обращается к отдельной тестовой PostgreSQL и локальному Users. Рабочая схема, Compose и CI не менялись.

- src/revocations.rt реализует SessionRevocationApi.GetRevokedSessions и проверяет отзыв по времени или порогу идентификатора сессии перед пользовательским вызовом. В отличие от кеша .NET проверка идёт прямо в БД. Для GetRevokedSessions выделены отдельная очередь и поток, чтобы ожидание Users не задерживало распространение отзывов.
- src/profile.rt читает ListOtpVerification и ListWebAuthnCredentials.
- src/sessions.rt реализует GetActiveSessions, RemoveActiveSession и Logout. Удаление refresh-токенов и запись порога отзыва выполняются одним запросом. Сбой Users не отменяет отзыв.
- src/tokens.rt обслуживает GetServiceToken и CreateToken. Crypto/Program.cs работает через анонимные каналы, сверяет секреты, подписывает JWT исходным JwtService, поддерживает BCrypt и TOTP. Для Users выпускается служебный JWT Identity с кешированием.
- src/webauthn.rt резервирует попытку BeginWebAuthnAssertion по IP прямого подключения, запрашивает у Crypto параметры FIDO2 и сохраняет challenge на пять минут.
- tests/contract.py поднимает временный кластер PostgreSQL и проверяет девять методов по исходным proto. Команды запуска приведены в README проекта.

Остальные методы, включая завершение WebAuthn, вход, регистрацию и изменение факторов, пока не перенесены.
