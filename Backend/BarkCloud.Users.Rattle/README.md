# BarkCloud.Users.Rattle

Экспериментальный сервис только для локальных тестов. Анонимно доступны `CheckExistUsername` и `CheckExistEmail`. С пользовательским JWT доступны `GetUser`, `GetPrivacySettings` и `UpdatePrivacySettings`. Остальные методы возвращают `UNIMPLEMENTED`. Миграции не запускаются. Получение настроек создаёт отсутствующую строку, обновление заменяет все четыре значения. Синхронизации отзыва сессий с Identity пока нет. Заменять этим сервисом Users в Compose нельзя.

## Сборка

Из этого каталога на Linux x86-64 с AVX2 выполните

```sh
bash build.sh /path/to/rattle /tmp/users -O3 --whole-program
```

В каталоге Rattle нужны `build/rattle` и `library`. Сборка с `--unproved` не проверяет доказательства. Скрипт берёт транспорт HTTP/2, protobuf, драйвер PostgreSQL и вспомогательные модули из Configuration.Rattle, а проверку JWT, криптографию, JSON и HPACK из Files.Rattle во временный каталог.

## Проверка

Создайте пустую тестовую базу PostgreSQL и выполните в ней `tests/fixture.sql`. Укажите её параметры через `USERS_HOST`, `USERS_DBPORT` (по умолчанию 5432), `USERS_DATABASE`, `USERS_USERNAME`, `USERS_PASSWORD`. Нужен SELECT на все три таблицы и INSERT, UPDATE на UserPrivacies.

```sh
ReservedNames__Usernames=' Admin , , Owner ' SERVICE_PORT=57004 /tmp/users
```

Сервис слушает только 127.0.0.1. В другом терминале запустите проверку с Python, grpcio, protobuf с поддержкой MessageFactory.GetPrototype, cryptography и protoc из Grpc.Tools. Скрипт использует загрузчик контрактов из тестов Files.Rattle.

```sh
python tests/availability.py /path/to/grpc.tools/version/tools/linux_x64/protoc 57004
```

Для проверки профиля и приватности остановите предыдущий процесс сервиса и создайте временную пару ключей. Запустите из этого каталога в отдельном скрипте Bash на Linux с установленными переменными PostgreSQL и укажите путь к protoc в PROTOC.

```sh
keys=$(mktemp -d)
python -c 'import sys; sys.path.insert(0, "tests"); from profile import Signer; Signer(sys.argv[1])' "$keys"
export JWT_PUBLIC_KEY_FILE="$keys/jwt.pub" JwtSettings__Issuer=test-issuer JwtSettings__Audience=test-audience
ReservedNames__Usernames=' Admin , , Owner ' SERVICE_PORT=57004 /tmp/users &
pid=$!
trap 'kill "$pid"; rm -f "$keys/jwt.key" "$keys/jwt.pub"; rmdir "$keys"' EXIT
python tests/availability.py "$PROTOC" 57004 && python tests/profile.py "$PROTOC" 57004 "$keys"
```

Без JWT_PUBLIC_KEY_FILE защищённые методы отклоняют все запросы. Не используйте рабочие ключи или базу данных.
