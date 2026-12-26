# BarkCloud.Users.Rattle

Экспериментальный сервис только для локальных тестов. Доступны два анонимных RPC из `Shared/BarkCloud.Proto/users_api.proto` — `CheckExistUsername` и `CheckExistEmail`. Остальные методы возвращают `UNIMPLEMENTED`. Сервис читает PostgreSQL, миграции не запускает. Заменять им Users в Compose пока нельзя.

## Сборка

Из этого каталога на Linux x86-64 с AVX2 выполните

```sh
bash build.sh /path/to/rattle /tmp/users -O3 --whole-program
```

В каталоге Rattle нужны `build/rattle` и `library`. Сборка с `--unproved` не проверяет доказательства. Скрипт берёт транспорт HTTP/2, protobuf, драйвер PostgreSQL и вспомогательные модули из соседнего проекта Configuration.Rattle во временный каталог.

## Проверка

Создайте пустую тестовую базу PostgreSQL и выполните в ней `tests/fixture.sql`. Укажите её параметры через `USERS_HOST`, `USERS_DBPORT` (по умолчанию 5432), `USERS_DATABASE`, `USERS_USERNAME`, `USERS_PASSWORD`. Для теста достаточно права SELECT на обе таблицы.

```sh
ReservedNames__Usernames=' Admin , , Owner ' SERVICE_PORT=57004 /tmp/users
```

Сервис слушает только 127.0.0.1. В другом терминале запустите проверку с Python, grpcio, protobuf с поддержкой MessageFactory.GetPrototype, cryptography и protoc из Grpc.Tools. Скрипт использует загрузчик контрактов из тестов Files.Rattle.

```sh
python tests/availability.py /path/to/grpc.tools/version/tools/linux_x64/protoc 57004
```
