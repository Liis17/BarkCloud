# Files на Rattle

Отдельная экспериментальная реализация для Linux x86-64. Сервис написан на Rattle без вставок Rust. Контракты заданы в [files_api.proto](../../Shared/BarkCloud.Proto/files_api.proto) и [directory_sizes_api.proto](../../Shared/BarkCloud.Proto/directory_sizes_api.proto). Основной стек продолжает запускать .NET. См. [переключение образов](../../Obsidian/BarkCloudVault/Platform/CI.md#образы-rattle). В Docker процесс tools.sh уже запускается вместе с сервисом.

## Сборка и запуск

Из этой директории с готовым компилятором и стандартной библиотекой Rattle выполните

```sh
bash build.sh /path/to/rattle ./files -O3 --whole-program
```

Сборка использует `--unproved`. Доказательства корректности не проверяются.

Для запуска нужны Configuration, Identity, Users, PostgreSQL, RabbitMQ и S3. Передайте адрес и ключ Configuration через `CONFIGURATION_SERVICE_URL`, `CONFIGURATION_ACCESS_KEY`. Публичный ключ JWT и учётные данные сервиса можно передать через `JWT_PUBLIC_KEY_FILE`, `SERVICE_CREDENTIAL`. При старте применяются SQL-миграции. Используйте отдельную базу, бакеты и виртуальный хост RabbitMQ.

В одном окружении запустите `sh tools.sh`, затем `./files`. Процесс `tools.sh` запускает ffprobe, ffmpeg и rsvg-convert через именованные каналы. Запускайте оба процесса от одного непривилегированного пользователя. Для SVG нужны также prlimit и timeout. Поддержка HEIC зависит от сборки ffmpeg.

Для AV1 задайте `VideoVariants:Enabled=true`, адрес HTTP в `VideoVariants:TranscoderUrl`, общий с BarkCloud.Transcoder каталог `/mnt/transcode` и одинаковый `TRANSCODER_TOKEN`. При отключённой очереди сервис по-прежнему читает готовые варианты.

## Проверки

[tests/stubs.py](tests/stubs.py) имитирует Configuration, Identity и Users. Формат параметров стенда приведён в [tests/parity.py](tests/parity.py). Нужны Python, grpcio, protobuf, cryptography, protoc, psql и для тестов медиа ffmpeg. **Каждый сценарий очищает обе тестовые БД.**

```sh
cd tests
python parity.py SETTINGS
python parity.py SETTINGS media
python parity.py SETTINGS variants
```

В последнем сценарии на стороне Rattle должны работать очередь AV1 и отдельный транскодер. Тест сравнивает загрузку с .NET и проверяет результат фоновой обработки в БД Rattle. Основной набор сравнивает ответы и выбранные таблицы с нормализацией идентификаторов и времени. Он не доказывает совместимость всех входных данных или побайтовое совпадение JPEG с ImageSharp.

## Производительность

[Интерактивные графики](benchmark.html) показывают медианы трёх повторов для каждой операции и уровня параллелизма. Обе версии работали на Apple Silicon через Rosetta. На физическом x86-64 результаты могут отличаться. В замеры не вошли последующие изменения извлечения метаданных, восстановления старых файлов и генерации AV1.

Для HTTPS в S3 скрипт start.sh запускает tls.py (Python 3.12, системные CA) на случайном порту 127.0.0.1 и передаёт FILES_TLS_PORT процессу Files. Подпись SigV4 и HTTP остаются в Rattle. До передачи запроса проверяются цепочка сертификата и имя узла. HTTP-профили подключаются напрямую. Для локального запуска с HTTPS используйте start.sh с бинарником service. Проверка из Backend/BarkCloud.Files.Rattle — `bash tests/s3_tls.sh /path/to/rattle` (Linux, Python 3.12 и openssl).
