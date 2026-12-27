# Identity на Rattle

Вариант сервиса для Linux x86-64. Поддерживает IdentityApi, ServiceCredentialsApi и SessionRevocationApi по исходным proto. Из 27 RPC 26 имеют обработчики. FastAuth возвращает UNIMPLEMENTED, как в .NET. Включены reflection v1 и v1alpha и gRPC-Web поверх HTTP/2 для IdentityApi. После правки proto обновите дескрипторы командой `python -B Backend/BarkCloud.Identity.Rattle/tests/reflection.py <protoc> --write`. Схема PostgreSQL должна быть заранее подготовлена под ту же версию Identity. При запуске проверяется наличие 20261207063658_EnforceUniqueAuthUserPropertiesUserId в __EFMigrationsHistory. Сервис не применяет миграции.

## Запуск

Образ barkcloud-identity-rattle использует IDENTITY_PRODUCTION=true и слушает HTTP/2 на SERVICE_PORT. Нужны те же Configuration, Users, PostgreSQL, RabbitMQ и пара ключей, что в Backend/docker-compose.yml. Реестр служебных секретов передаётся через SERVICE_CREDENTIALS. Для подписи нужен JwtSettings__PrivateKeyFile или JWT_PRIVATE_KEY_FILE, для проверки JwtSettings__PublicKeyFile. Секреты и файлы ключей в образ не включаются.

run.sh запускает локальный процесс Identity.Crypto и передаёт Rattle два анонимных канала. Через них передаются параметры JWT и WebAuthn, отдельные запросы подписи, BCrypt, TOTP, генерации QR и FIDO2. Не перенаправляйте stdout сервисного процесса в журнал. Процессы работают под одним пользователем. Запросы и ответы сопоставляются по идентификатору. Обновляйте оба процесса вместе. Crypto выносит хеширование и проверку паролей в отдельный пул от одного до четырёх потоков в зависимости от числа доступных процессоров. Подпись JWT не ждёт освобождения этого пула. При обрыве канала Crypto сервис завершается с ошибкой. Для автоматического восстановления нужна политика перезапуска контейнера. Таймаута на зависание Crypto пока нет.

Четыре потока обслуживают пользовательские RPC. GetServiceToken и GetRevokedSessions имеют отдельные очереди и по одному потоку. Перед началом обработки сервис пропускает закрытые потоки HTTP/2 и проверяет grpc-timeout с момента постановки в очередь. Уже начатые операции продолжаются. При потере соединения PostgreSQL текущий запрос может завершиться ошибкой. Остальные обработчики перед следующим RPC сбрасывают соединения предыдущего поколения. Сервис не повторяет записи автоматически.

По умолчанию вне образа сервер привязан к 127.0.0.1, принимает только локальную БД с префиксом identity_test_ и не вызывает внешний сервис геолокации. Проверки отзыва обращаются к БД при каждом пользовательском RPC. В production геолокация использует тот же внешний сервис, что .NET. Лимиты по IP используют X-Real-IP от доверенного nginx или Web, затем адрес TCP-соединения. IPv4-mapped приводится к IPv4, IPv6 группируется по /64. Закройте прямой внешний доступ к сервису.

## Доставка

ResetPassword и регистрация сохраняют запрос и письмо в одной транзакции. Ответ подтверждает постановку в очередь. Воркер в src/outbox.rt получает адрес из Users, публикует в RabbitMQ и удаляет запись после подтверждения. При повторе сохраняется messageId. Недоступность брокера не продлевает пятиминутный срок кода. ConfirmResetPassword проверяет код и активный второй фактор, меняет пароль и выдаёт новую сессию атомарно. По умолчанию старые сессии отзываются и ключи удаляются. TraceParent и TraceState для новых записей не заполняются.

src/consumers.rt обрабатывает UserDeleted. Удаление данных Identity и отзыв сессий завершаются перед ACK.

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

Для дополнительного теста подтверждений AMQP, повторной доставки и UserDeleted задайте $env:IDENTITY_TEST_OUTBOX = '1' перед запуском contract.py. Используется локальный имитатор брокера. Проверка не отправляет письма и не требует рабочего RabbitMQ.
