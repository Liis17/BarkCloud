# Identity на Rattle

Локальная сборка для проверки переноса. Не подключать к рабочей БД и не подменять образ Identity. Доступны ResetPassword, SetPassword, GetRevokedSessions, ListOtpVerification, ListWebAuthnCredentials, GetActiveSessions, RemoveActiveSession, Logout, GetServiceToken, CreateToken, BeginWebAuthnAssertion, CompleteWebAuthnAssertion, BeginWebAuthnRegistration, CompleteWebAuthnRegistration и RemoveWebAuthnCredential. BeginReauthentication и CompleteReauthentication поддерживают подтверждение ключом и по почте. BeginReauthentication также принимает пароль с TOTP или без него. Остальные RPC возвращают UNIMPLEMENTED. Вход по паролю, регистрация учётной записи, изменение OTP и фоновые задания доставки уведомлений ещё не перенесены.

Хост слушает 127.0.0.1 и требует локальную базу с префиксом identity_test_. Он проверяет подпись JWT публичным ключом. Отзывы проверяются запросом в PostgreSQL на каждый пользовательский вызов, поэтому применяются сразу. В .NET они распространяются через кеш. В тесте локальный gRPC-сервер Users проверяет подпись и права служебного JWT, выпущенного для Identity.

Запросы к Crypto проходят через один канал. Пока выполняется BCrypt, другие криптооперации ждут. Задержку под нагрузкой ещё не измеряли.

Локальный процесс Crypto использует исходные JwtService, PasswordHasher и TotpVerificationService. Он сверяет секрет с реестром через FixedTimeEquals, подписывает JWT с правами из ServicePermissions и формирует параметры FIDO2 и проверяет аттестацию. Rattle проверяет разрешение на привязку или удаление ключа под блокировкой владельца. Уникальность CredentialId обеспечивает уникальный индекс PostgreSQL в транзакции регистрации. BCrypt и TOTP пока проверяются отдельно от входа. Rattle отвечает за маршрутизацию, проверку адресата, выбор refresh-токена и запись challenge. Лимит WebAuthn учитывает IP прямого TCP-подключения. За обратным прокси этот стенд не предназначен для использования.

run.sh принимает путь к бинарнику Rattle и путь к исполняемому файлу Identity.Crypto из автономной публикации linux-x64. Процессы обмениваются JSON по двум анонимным каналам. Не перенаправляйте stdout в журнал. JWT_PRIVATE_KEY_FILE задаёт путь к тестовому ключу RSA от 3072 бит, SERVICE_CREDENTIALS содержит реестр. До запуска Rattle скрипт ждёт подтверждения загрузки ключа. После старта Crypto скрипт убирает эти переменные из окружения Rattle. Процессы работают под одним пользователем. Если обновление JWT для Users не удалось, оставшийся срок действия предыдущего токена используется полностью. При остановке Crypto требуется перезапустить пару. У канала пока нет таймаута на зависание компонента.

В ответах на непредвиденные ошибки сохраняются статус UNKNOWN и x-error-code, а детали исключений остаются в журнале. Выход без идентификатора устройства отклоняется.

Вход по ключу проверяет подпись через FIDO2. В одной транзакции погашаются challenge, обновляется счётчик, заменяется refresh-токен устройства и при включённой почте создаётся PendingNotification. Устройство регистрируется в Users после коммита. На стенде геолокация обозначается «-», внешнего HTTP-запроса нет. Доставка из outbox пока не подключена. TraceParent и TraceState в записи уведомления остаются пустыми.

## Проверка в Windows с WSL1

Нужны дистрибутив rattle, готовый компилятор в папке Rattle на рабочем столе, PostgreSQL 17, protoc из Grpc.Tools, Python с grpcio, cbor2, cryptography и protobuf с GetPrototype. Сборка выполняется с --unproved. Из корня репозитория выполните в PowerShell

    dotnet build Backend/BarkCloud.Identity.Rattle/Crypto/Identity.Crypto.csproj -c Release
    wsl -d rattle --exec bash Backend/BarkCloud.Identity.Rattle/build.sh /mnt/c/Users/daske/Desktop/Rattle/rattle /tmp/bci-service -O3 --whole-program
    $env:PG_BIN = 'C:\Program Files\PostgreSQL\17\bin'
    python -B Backend/BarkCloud.Identity.Rattle/tests/contract.py "$HOME/.nuget/packages/grpc.tools/2.84.0/tools/windows_x64/protoc.exe" /tmp/bci-service

Тест создаёт отдельный временный кластер на 127.0.0.1:55836 и запускает сервис на 127.0.0.1:58236. Используются минимальные таблицы по снимку Identity и временная RSA-пара. Тест специально вызывает ошибку ограничения БД для проверки отката и останавливает Users для проверки ответа без имён устройств. Отдельно тестируются подписи обоих видов JWT, граница лимита WebAuthn и остановка Crypto. Для привязки первого ключа стенд получает разрешение через пароль и TOTP и имитирует ответ аутентификатора с форматом none. Разрешение на удаление выдаётся через API после повторного подтверждения ключом. Сравнение с запущенным полным сервисом .NET ещё не проводилось.

Для проверки Linux-запуска опубликуйте Crypto и повторите команду теста с переменной IDENTITY_LINUX_CRYPTO, содержащей абсолютный Linux-путь к исполняемому файлу Identity.Crypto. Обычная сборка для Windows остаётся необходимой для прямых тестов криптографии.

    dotnet publish Backend/BarkCloud.Identity.Rattle/Crypto/Identity.Crypto.csproj -c Release -r linux-x64 --self-contained true -o "$env:TEMP/identity-crypto"
    $env:IDENTITY_LINUX_CRYPTO = wsl -d rattle --exec wslpath -a "$env:TEMP/identity-crypto/Identity.Crypto"


ResetPassword сохраняет запрос и уведомление типа 4 в одной транзакции PostgreSQL. Ответ подтверждает постановку в очередь. Для доставки нужен NotificationOutboxWorker исходного Identity с доступом к той же БД, Users и RabbitMQ. Он получает актуальный адрес и геолокацию при обработке. Задержка доставки не продлевает пятиминутный срок кода. ConfirmResetPassword пока не перенесён.
