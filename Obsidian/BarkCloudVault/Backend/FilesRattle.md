# Files на Rattle

Parent: [[Index]] · See also: [[Backend/Files]] · [[Backend/VideoVariants]]

`Backend/BarkCloud.Files.Rattle/` — отдельный эксперимент для Linux x86-64. В основной стек не включён. `src/api.rt` сопоставляет RPC из `Shared/BarkCloud.Proto/files_api.proto` с обработчиками и политиками, `src/web.rt` обслуживает загрузку частей и скачивание. Сервис работает с PostgreSQL, S3 и RabbitMQ. При старте `src/main.rt` вызывает `db::migrate`, для сравнений нужны отдельные тестовые базы.

`src/pipeline.rt` обрабатывает загруженные оригиналы. Кодеки JPEG и PNG реализованы на Rattle. Для внешних программ ffprobe, ffmpeg и rsvg-convert нужен запущенный в том же окружении `tools.sh`. Обмен идёт через именованные каналы в `/tmp/barkcloud-tools`. `src/backfill.rt` обрабатывает старые файлы без превью, JPEG-варианта, метаданных, признака HDR или цветов.

`build.sh` использует готовый компилятор с флагом `--unproved`. `tests/parity.py` сравнивает ответы и состояние тестовых баз .NET и Rattle. Набор `media` запускается отдельно и требует ffmpeg. Чтение готовых AV1-вариантов и фоновое создание — разные операции. В Rattle нет аналога `VideoVariantWorker`.
