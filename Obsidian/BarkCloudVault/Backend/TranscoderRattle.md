# Transcoder на Rattle

Parent: [[Index]] · See also: [[Backend/VideoVariants]], [[Platform/CI]]

Экспериментальная замена cloud-transcoder в Backend/BarkCloud.Transcoder.Rattle. Оба варианта Files используют HTTP на 8080, X-Transcoder-Token и общий том /mnt/transcode. Compose по умолчанию запускает .NET.

В src/web.rt реализованы POST и GET /jobs, GET и DELETE /jobs/{id}. Проверяется TRANSCODER_TOKEN. В src/main.rt хранится последнее задание с generation, проверяются относительные пути и исключается одновременная обработка двух заданий. Очередью и очисткой файлов управляет Files.

src/runner.rt запрашивает длительность через ffprobe, задаёт параметры AV1/Opus, обновляет прогресс и обрабатывает результат. Для вызова программ нужен run.sh, поскольку используемая библиотека Rattle не запускает дочерние процессы. TRANSCODER_THREADS по умолчанию равен 2. Доступ к рабочему тому требуется пользователю 1654. БД и миграций у сервиса нет.

Инструкции сборки и сравнения с .NET находятся в Backend/BarkCloud.Transcoder.Rattle/README.md.
