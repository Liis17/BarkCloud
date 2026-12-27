# BarkCloud.Users.Rattle

Реализация 16 методов UsersApi и 11 методов UsersServerApi из `Shared/BarkCloud.Proto/users_api.proto`. Оба маршрута gRPC Reflection (v1 и v1alpha) поддерживают несколько запросов на одном потоке. Транспорт использует HTTP/2 без TLS в закрытой сети.

## Запуск в составе BarkCloud

Параметры запуска совпадают с `cloud-users` в `Backend/docker-compose.yml`. Сервис получает настройки через `CONFIGURATION_SERVICE_URL` с ключом `CONFIGURATION_ACCESS_KEY`. Нужны `SERVICE_CREDENTIAL`, `SERVICE_PORT`, доступный для чтения публичный ключ JWT, настройки UsersDb, Identity, Files и RabbitMQ. До начала обслуживания загружается снимок отозванных сессий. Изменения профиля и события записываются в одной транзакции PostgreSQL. Повторная доставка после сбоя возможна.

При старте выполняется идемпотентный скрипт `src/schema.sql`, полученный из семи миграций Users. Применённые миграции учитываются по `__EFMigrationsHistory`. Новых миграций у порта нет. При добавлении миграций в .NET обновляйте скрипт. Перед переключением проверьте образ на отдельной копии БД. Смена образа не отменяет миграции.

Для dev предусмотрен `docker.barkfluff.com/barkcloud-users-dev-rattle:latest`, для master `docker.barkfluff.com/barkcloud-users-rattle:latest`. В Compose по умолчанию остаётся .NET. Для переключения после публикации добавьте `-rattle` перед тегом. Вывод диагностических сообщений и отправка телеметрии в Seq и Lognara отличаются от .NET.

Если клиент отменил запрос в очереди или закрыл соединение, обработчик пропускает задание. Перед повторным использованием соединения с PostgreSQL обработчик проверяет сокет без сетевого запроса. Уже отправленную операцию при обрыве не повторяет. После SIGTERM сервис отклоняет новые запросы с HTTP 503 и до 8 секунд ждёт завершения принятых запросов, включая отправку ответов, ожидающих расширения окна HTTP/2. События, оставшиеся в outbox, доставляются после запуска.

## Сборка

Из этого каталога на Linux x86-64 с AVX2 выполните

```sh
bash build.sh /path/to/rattle /tmp/users -O3 --whole-program
```

В каталоге Rattle нужны `build/rattle` и `library`. Сборка с `--unproved` не проверяет доказательства. Скрипт копирует общие модули HTTP/2, protobuf, JWT, PostgreSQL и AMQP из Files.Rattle во временный каталог. Вставок Rust нет.

## Сравнение с .NET

В Windows с WSL1 (дистрибутив `rattle`) соберите .NET Users в Release и бинарник Rattle по инструкции выше. Установите PostgreSQL 17, Python с grpcio, protobuf с MessageFactory.GetPrototype, cryptography и pika 1.x. В отдельном тестовом RabbitMQ на 127.0.0.1:5672 нужны два пустых виртуальных хоста `users_test_net` и `users_test_rt` с правами локального пользователя guest. Скрипт объявляет обменники в этих хостах. Зарезервируйте локальные порты 55826, 57004, 57005, 57111 и 57112. Из корня репозитория выполните в PowerShell

```powershell
dotnet build Backend/BarkCloud.Users -c Release
$env:PG_BIN = 'C:/Program Files/PostgreSQL/17/bin'
python -B Backend/BarkCloud.Users.Rattle/tests/compare_windows.py "$HOME/.nuget/packages/grpc.tools/2.84.0/tools/windows_x64/protoc.exe" /tmp/users
```

Сценарий создаёт временный кластер PostgreSQL, две базы, ключи и тестовые реализации Configuration, Identity, Files. Проверяет ответы и ошибки всех методов, Reflection, метрики, состояние таблиц, события RabbitMQ, откат при сбое outbox и запуск Rattle поверх БД .NET. Затем перезапускает временный кластер, проверяет восстановление соединений, отсутствие повторной записи при обрыве и завершение активного запроса при SIGTERM. При сравнении исключает значения генерируемых дат и версию EF. Для событий сравнивает тип и полезную нагрузку. При изменении proto обновите `src/descriptors.txt` по данным Reflection сервера .NET и повторите сравнение.

## Локальная проверка без внешних сервисов

Только для изолированных тестов задайте `USERS_TEST_LOCAL=1`. В этом режиме сервис слушает loopback, пропускает Configuration, миграции, синхронизацию отзывов и отправку событий. Вызовы Files недоступны.

Создайте пустую тестовую базу PostgreSQL и выполните в ней `tests/fixture.sql`. Укажите её параметры через `USERS_HOST`, `USERS_DBPORT` (по умолчанию 5432), `USERS_DATABASE`, `USERS_USERNAME`, `USERS_PASSWORD`. Нужен SELECT на все три таблицы и INSERT, UPDATE на UserPrivacies.

```sh
USERS_TEST_LOCAL=1 ReservedNames__Usernames=' Admin , , Owner ' SERVICE_PORT=57004 /tmp/users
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
USERS_TEST_LOCAL=1 ReservedNames__Usernames=' Admin , , Owner ' SERVICE_PORT=57004 /tmp/users &
pid=$!
trap 'kill "$pid"; rm -f "$keys/jwt.key" "$keys/jwt.pub"; rmdir "$keys"' EXIT
python tests/availability.py "$PROTOC" 57004 && python tests/profile.py "$PROTOC" 57004 "$keys"
```

Без JWT_PUBLIC_KEY_FILE защищённые методы отклоняют все запросы. Не используйте рабочие ключи или базу данных.
