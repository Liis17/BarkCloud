# Users на Rattle

Parent: [[Index]] · See also: [[Backend/Users]], [[Api/UsersClientGuide]]

В `Backend/BarkCloud.Users.Rattle/` реализованы 16 методов UsersApi и 11 методов UsersServerApi из `Shared/BarkCloud.Proto/users_api.proto`. `src/api.rt` выбирает обработчик и политику доступа. `src/service.rt` проверяет JWT, тип токена, целевой сервис и права. `src/access.rt` получает служебные токены и синхронизирует отзывы сессий с Identity.

- `profile.rt` отвечает за поиск, профиль, контакты, видимость полей и настройки приватности.
- `edits.rt` обрабатывает регистрацию, черновики, подтверждение, правки профиля, аватар через Files и удаление аккаунта.
- `devices.rt` обслуживает устройства и Firebase-токены.
- `bus.rt` записывает события профиля в таблицы outbox в транзакции бизнес-операции. Отправитель удаляет записи после подтверждения RabbitMQ. Возможны повторы.
- `reflection.rt` обслуживает v1 и v1alpha по описаниям .NET из `descriptors.txt`.

При старте сервис загружает Configuration и выполняет `src/schema.sql` с проверкой истории семи миграций .NET. Новых таблиц относительно .NET нет. Общие модули транспорта и драйверов берутся из Files.Rattle. В Compose сохраняется .NET. Образы и переключение описаны в [[Platform/CI]].

Процедура проверки приведена в `Backend/BarkCloud.Users.Rattle/README.md`. Сценарий `tests/compare_windows.py` сравнивает оба сервиса с раздельными PostgreSQL и виртуальными хостами RabbitMQ, временными ключами и тестовыми реализациями Configuration, Identity, Files. Режим `USERS_TEST_LOCAL=1` предназначен только для отдельных проверок на `fixture.sql`.
