# BarkCloud.Configuration.Rattle

Эксперимент: сервис `BarkCloud.Configuration`, переписанный на [Rattle](https://github.com/anthropics/rattle) — без Rust и без внешних библиотек. CI публикует отдельный образ. В Compose по умолчанию остаётся .NET. См. [переключение образов](../../Obsidian/BarkCloudVault/Platform/CI.md#образы-rattle).

Тот же контракт `Shared/BarkCloud.Proto/configuration_api.proto` (17 RPC), те же таблицы PostgreSQL и переменные окружения. HTTP/2, HPACK, protobuf, протокол PostgreSQL и SCRAM-SHA-256 написаны здесь же, в `src/`.

## Сборка

Нужен x86-64 Linux с AVX2 и компилятор, собранный из исходников Rattle через `./bootstrap.sh`:

```sh
./build.sh /path/to/rattle/rattle ./configuration -O3 --whole-program
```

Результат — один статический файл. Сборка идёт с `--unproved`: доказательства не проверяются, и Rattle не даёт гарантий даже для безопасного кода. Сам язык — research preview, не для production.

`src/schema.sql` — миграции EF Core одним идемпотентным скриптом. После новой миграции оригинала его нужно создать заново: `dotnet ef migrations script --idempotent`.

## Проверка соответствия

`tests/parity.py` отправляет одинаковые вызовы обоим сервисам и сравнивает ответы, ошибки и таблицы. Нужны две новые пустые базы и модули, созданные из `configuration_api.proto` через `grpcio-tools`:

```sh
PYTHONPATH=<generated> python tests/parity.py --a HOST:PORT --a-db DSN --b HOST:PORT --b-db DSN
```

## Отличия от оригинала

- Нет Seq и Lognara, gRPC reflection, сжатия сообщений, серверного `grpc-timeout`, trace id и плавной остановки.
- К PostgreSQL подключается без TLS, только через SCRAM-SHA-256; слушает только IPv4.
- 32 рабочих потока, у каждого одно соединение с базой. В оригинале — пул Npgsql до 100 соединений.
- Между запросами не отправляет `DISCARD ALL`, а при сохранении — `SAVEPOINT`.
- URL с путями Windows, `mailto:` и `file:` разбираются не так, как в `System.Uri`; `http` и `https` — одинаково.

## Производительность

Apple M4, оба сервиса в контейнерах linux/amd64 под Rosetta, 2 CPU и 512 МиБ, PostgreSQL 17, `ghz` с одним соединением. Медианы трёх повторов при 256 одновременных запросах:

| RPC | .NET, RPS | Rattle, RPS | .NET, p99 мс | Rattle, p99 мс |
|---|---:|---:|---:|---:|
| `GetReadiness` | 33 587 | 55 479 | 24,8 | 13,2 |
| `GetConfiguration` | 2 891 | 7 257 | 256,9 | 80,0 |
| `GetAllConfigurations` | 1 267 | 3 236 | 507,0 | 164,2 |
| `GetStorageProfiles` | 6 598 | 13 130 | 113,0 | 50,4 |
| `UpdateConfiguration` | 426 | 2 064 | 1 491,6 | 181,8 |

- На x86-64 без эмуляции сравнение не проводилось.
- При 300 000 строк `SettingsHistory` оба сервиса дают около 61 RPS на `GetConfiguration`: упираются в PostgreSQL.
- Компилятор резервирует 256 МиБ под таблицы обобщённого кода (`--table-space`). Под Rosetta этот резерв занят целиком, без эмуляции сервис занимает около 12 МБ.
