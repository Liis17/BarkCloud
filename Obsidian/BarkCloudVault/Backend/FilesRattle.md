# Files на Rattle

Parent: [[Index]] · See also: [[Backend/Files]] · [[Backend/VideoVariants]]

Общий клиент `src/rpc.rt` завершает вызов по HTTP/2 `END_STREAM`, в том числе при разделении заголовков на несколько кадров. Если `grpc-status` отсутствует, клиент преобразует HTTP-статус в ошибку gRPC. Очередь Files пропускает отменённые запросы перед запуском обработчика. Эти сценарии проверяет `tests/rpc_transport.sh`.

Общий клиент RabbitMQ в `src/amqp.rt` используют Files, Users, Identity и Notification на Rattle. При согласовании AMQP он выбирает меньший из лимитов каналов брокера и клиента (2047). Если брокер передал 0, действует лимит клиента. Проверка в `Backend/BarkCloud.Identity.Rattle/tests/outbox.py` воспроизводит предложение 256 каналов.

`Backend/BarkCloud.Files.Rattle/` — отдельный эксперимент для Linux x86-64. В Compose по умолчанию работает .NET. Отдельный образ публикует [[Platform/CI#Образы Rattle|CI]]. Контейнер запускает сервис и tools.sh под tini от UID 1654. `src/api.rt` сопоставляет RPC из `Shared/BarkCloud.Proto/files_api.proto` с обработчиками и политиками, `src/web.rt` обслуживает загрузку частей и скачивание. Сервис работает с PostgreSQL, S3 и RabbitMQ. При старте `src/main.rt` вызывает `db::migrate`, для сравнений нужны отдельные тестовые базы.

`src/pipeline.rt` обрабатывает загруженные оригиналы. Кодеки JPEG и PNG реализованы на Rattle. Для внешних программ ffprobe, ffmpeg и rsvg-convert нужен запущенный в том же окружении `tools.sh`. Обмен идёт через именованные каналы в `/tmp/barkcloud-tools`. `src/backfill.rt` обрабатывает старые файлы без превью, JPEG-варианта, метаданных, признака HDR или цветов.

`src/variants.rt` при включённом `VideoVariants:Enabled` получает аренду в PostgreSQL, вызывает `cloud-transcoder` через HTTP и сохраняет AV1-варианты. Поколение аренды проверяется перед записью. Незавершённая загрузка остаётся в `VideoTranscodeStates` до сверки регистрации блоба и очистки в S3. Нужны общий каталог с транскодером и `TRANSCODER_TOKEN`.

`build.sh` использует готовый компилятор с флагом `--unproved`. `tests/parity.py` сравнивает ответы и состояние тестовых баз .NET и Rattle. Набор `media` запускается отдельно и требует ffmpeg.

Для HTTPS в S3 скрипт start.sh запускает tls.py (Python 3.12, системные CA) на случайном порту 127.0.0.1 и передаёт FILES_TLS_PORT процессу Files. Подпись SigV4 и HTTP остаются в Rattle. До передачи запроса проверяются цепочка сертификата и имя узла. HTTP-профили подключаются напрямую. Для локального запуска с HTTPS используйте start.sh с бинарником service. Проверка из Backend/BarkCloud.Files.Rattle — `bash tests/s3_tls.sh /path/to/rattle` (Linux, Python 3.12 и openssl).

Тест S3 в CI проверяет PUT из памяти и файла, GET, частичный ответ с chunked-кодированием, multipart и проверку сертификатов. При завершении multipart ответ HTTP 200 без ETag или с XML-ошибкой требует сверки объекта перед подтверждением загрузки.
