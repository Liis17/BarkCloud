# BarkCloud.Configuration.Rattle

Эксперимент: сервис `BarkCloud.Configuration`, переписанный на [Rattle](https://github.com/anthropics/rattle) — без Rust и без внешних библиотек. Не входит в compose, CI и релизы.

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
