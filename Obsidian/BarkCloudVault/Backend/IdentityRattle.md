# Identity на Rattle

Parent: [[Index]] · See also: [[Backend/Identity]], [[Backend/IdentityNotificationOutbox]]

В Backend/BarkCloud.Identity.Rattle ведётся частичный перенос. Рабочим сервисом остаётся .NET. Локальный хост проверяет JWT, обращается к отдельной тестовой PostgreSQL и локальному Users. Схема, Compose, CI и выпуск токенов не менялись.

- src/revocations.rt реализует SessionRevocationApi.GetRevokedSessions и проверяет отзыв по времени или порогу идентификатора сессии перед пользовательским вызовом. В отличие от кеша .NET проверка идёт прямо в БД. Для GetRevokedSessions выделены отдельная очередь и поток, чтобы ожидание Users не задерживало распространение отзывов.
- src/profile.rt читает ListOtpVerification и ListWebAuthnCredentials.
- src/sessions.rt реализует GetActiveSessions, RemoveActiveSession и Logout. Удаление refresh-токенов и запись порога отзыва выполняются одним запросом. Сбой Users не отменяет отзыв.
- tests/contract.py поднимает временный кластер PostgreSQL и проверяет шесть методов по исходным proto. Команды запуска приведены в README проекта.

Остальные методы, включая выпуск токенов, вход, регистрацию и изменение факторов, пока не перенесены. В тестовой конфигурации токен для Users задан стендом.
