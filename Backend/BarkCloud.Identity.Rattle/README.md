# Identity на Rattle

Локальная сборка для проверки переноса. Не подключать к рабочей БД и не подменять образ Identity. Доступны GetRevokedSessions, ListOtpVerification, ListWebAuthnCredentials, GetActiveSessions, RemoveActiveSession и Logout. Остальные вызовы возвращают UNIMPLEMENTED. Выпуска токенов, входа, регистрации, изменения факторов, outbox и фоновых заданий пока нет.

Хост слушает 127.0.0.1 и требует локальную базу с префиксом identity_test_. Он проверяет подпись JWT публичным ключом. Отзывы проверяются запросом в PostgreSQL на каждый пользовательский вызов, поэтому применяются сразу. В .NET они распространяются через кеш. В тесте Users заменён локальным gRPC-сервером и тестовым служебным токеном. Реальное получение служебного JWT ещё не подключено.

В ответах на непредвиденные ошибки сохраняются статус UNKNOWN и x-error-code, а детали исключений остаются в журнале. Выход без идентификатора устройства отклоняется.

## Проверка в Windows с WSL1

Нужны дистрибутив rattle, готовый компилятор в папке Rattle на рабочем столе, PostgreSQL 17, protoc из Grpc.Tools, Python с grpcio, cryptography и protobuf с GetPrototype. Сборка выполняется с --unproved. Из корня репозитория выполните в PowerShell

    wsl -d rattle --exec bash Backend/BarkCloud.Identity.Rattle/build.sh /mnt/c/Users/daske/Desktop/Rattle/rattle /tmp/bci-service -O3 --whole-program
    $env:PG_BIN = 'C:\Program Files\PostgreSQL\17\bin'
    python -B Backend/BarkCloud.Identity.Rattle/tests/contract.py "$HOME/.nuget/packages/grpc.tools/2.84.0/tools/windows_x64/protoc.exe" /tmp/bci-service

Тест создаёт отдельный временный кластер на 127.0.0.1:55836 и запускает сервис на 127.0.0.1:58236. Используются минимальные таблицы по снимку Identity и временная RSA-пара. Тест специально вызывает ошибку ограничения БД для проверки отката и останавливает Users для проверки ответа без имён устройств. Сравнение с запущенным .NET ещё не проводилось.
