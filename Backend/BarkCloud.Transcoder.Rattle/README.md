# BarkCloud.Transcoder.Rattle

Сервис для обработки одного видео за раз. Реализует HTTP-контракт Transcoder для Files. Внешних БД и очередей нет. В памяти хранится только последнее задание, после перезапуска GET /jobs возвращает 404.

## Сборка и запуск

Нужны Linux amd64 с AVX2, Bash 5, coreutils, ffprobe и ffmpeg с libsvtav1 и libopus. Из корня репозитория при заданном TRANSCODER_TOKEN и доступном на запись томе /mnt/transcode выполните

```bash
bash Backend/BarkCloud.Transcoder.Rattle/build.sh /path/to/rattle /tmp/transcoder -O3 --whole-program
bash Backend/BarkCloud.Transcoder.Rattle/run.sh /tmp/transcoder
```

Сборка с --unproved использует пять модулей Files.Rattle. Сервис слушает HTTP на порту 8080, для нескольких портов задайте ASPNETCORE_HTTP_PORTS через точку с запятой. TRANSCODER_THREADS принимает 1–64, по умолчанию 2. Все запросы требуют X-Transcoder-Token. Сервис предназначен для внутренней сети. Подключайте только доверенный рабочий том Files.

- POST /jobs принимает input, output, height и generation. Возвращает 202 и Location, при занятом исполнителе 409.
- GET /jobs и GET /jobs/{id} возвращают снимок с полями id, generation, status, progress, error.
- DELETE /jobs/{id} ждёт остановки процесса и возвращает итоговый снимок. Если не удалось создать файл отмены, возвращает 503. Запрос можно повторить.

HTTP, проверка путей, жизненный цикл задания, аргументы программ и обработка прогресса написаны на Rattle. В стандартной библиотеке текущего компилятора нет запуска процессов. Поэтому run.sh передаёт аргументы из закрытого канала в ffprobe или ffmpeg массивом, ограничивает сохраняемый stderr и останавливает процесс при отмене. Запуск бинарника отдельно от run.sh не поддерживается. Соединение HTTP закрывается после ответа.

## Проверка

Запустите отдельный чистый экземпляр на пустом тестовом томе. В другом терминале с тем же тестовым TRANSCODER_TOKEN выполните

```bash
python3 Backend/BarkCloud.Transcoder.Rattle/tests/contract.py 8080 /mnt/transcode
```

Тест создаёт короткий ролик во временном подкаталоге, проверяет авторизацию, ошибки путей, запрет параллельного запуска, отмену, обработку некорректного файла и результат AV1/Opus. Для сравнения повторите с чистым .NET Transcoder. Не запускайте на рабочем сервисе.

Для проверки отказов записи stderr и отмены, а также очистки временных папок Files выполните из корня репозитория

```bash
python3 Backend/BarkCloud.Transcoder.Rattle/tests/runtime.py /tmp/transcoder
bash Backend/BarkCloud.Transcoder.Rattle/tests/workspace.sh /path/to/rattle
```

Первый тест сам запускает сервис с подставными ffprobe и ffmpeg. Второй собирает тестовую копию Files без подключения к БД. Files помечает собственные рабочие папки файлом `.barkcloud-variants` и удерживает на нём блокировку во время обработки. Для общего тома нужны файловые блокировки между экземплярами Files. После смены поколения папки без маркера сохраняются.
