# Backend — Configuration на Rattle (эксперимент)

Parent: [[Index]] · See also: [[Backend/Configuration]]

## Назначение

Проверка языка Rattle на одном микросервисе: порт `BarkCloud.Configuration` с тем же gRPC API, таблицами и переменными окружения. В Compose по умолчанию работает [[Backend/Configuration]]. Отдельный образ публикует [[Platform/CI#Образы Rattle|CI]].

## Источники

| Файл | Роль |
|---|---|
| `Backend/BarkCloud.Configuration.Rattle/README.md` | Сборка, проверка соответствия, отличия от оригинала |
| `Backend/BarkCloud.Configuration.Rattle/src/api.rt` | Обработчики 17 RPC |
| `Backend/BarkCloud.Configuration.Rattle/src/service.rt` | Рабочие потоки, права доступа, метрики |
| `Backend/BarkCloud.Configuration.Rattle/src/{http2,hpack,proto,pg,crypto}.rt` | Собственные HTTP/2, protobuf, протокол PostgreSQL и SCRAM |
| `Backend/BarkCloud.Configuration.Rattle/src/schema.sql` | Миграции EF Core одним идемпотентным скриптом |
| `Backend/BarkCloud.Configuration.Rattle/tests/parity.py` | Сравнение ответов и таблиц с оригиналом |
| `Backend/BarkCloud.Configuration.Rattle/tests/startup.py` | Проверка портов, настроек логирования, скрытия ключей, перезапуска PostgreSQL и обрыва записи на отдельном кластере |

Перед повторным использованием соединения рабочий поток проверяет состояние сокета PostgreSQL. Если сервер закрыл соединение, поток открывает новое до отправки команды. Уже отправленные команды автоматически не повторяются. При `CONFIGURATION_PORT=0` порт назначает ОС.

## Ограничения

- Только x86-64 Linux; компилятор собирается из исходников.
- Сборка с `--unproved`: доказательства безопасности не проверяются. Сам Rattle — research preview, не для production.
- Изменения контракта, каталога настроек и миграций оригинала сюда не переносятся автоматически.
