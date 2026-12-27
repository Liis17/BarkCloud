# BarkCloud.Notification.Rattle

Потребитель EmailNotification для Identity. Внешнего HTTP или gRPC API нет. Compose по умолчанию запускает .NET. В тестовом окружении после публикации можно заменить образ на docker.barkfluff.com/barkcloud-notification-dev-rattle:latest.

## Запуск

Сборка из корня на Linux amd64 с AVX2, Bash 5, idn2 и curl с SMTP, SMTPS и поддержкой TLS и num_certs (проверено с curl 8.5.0 и OpenSSL в Ubuntu 24.04). Требуются CONFIGURATION_SERVICE_URL и CONFIGURATION_ACCESS_KEY сервиса Notification. Сборка использует готовый компилятор с --unproved.

    bash Backend/BarkCloud.Notification.Rattle/build.sh /path/to/rattle /tmp/notification -O3 --whole-program
    cd Backend/BarkCloud.Notification
    bash ../BarkCloud.Notification.Rattle/run.sh /tmp/notification

Рабочий каталог должен содержать Templates. В контейнер копируются исходные шаблоны .NET. Rattle получает настройки Configuration для ServiceId 3, читает RabbitMQ, подставляет и экранирует payload, формирует MIME и подтверждает сообщение. run.sh запускает curl для SMTP. Данные письма и пароль передаются по каналам, журнал Rattle идёт в stderr. Для 465 используется SMTPS. На других портах обязателен STARTTLS, кроме режима Email:AllowInsecure=true, в котором отключена проверка сертификата. Если сервер не объявил STARTTLS, этот режим разрешает повторное соединение без шифрования. Если сервер объявил STARTTLS и отказал в нём, письмо и пароль не отправляются.

Поддерживаются SMTP без авторизации и механизмы AUTH PLAIN и LOGIN. После отказа PLAIN сервис один раз повторяет авторизацию через LOGIN с теми же требованиями к TLS. При отказе от EHLO переход на HELO без TLS разрешён только с Email:AllowInsecure=true. Домены IDN в SMTP-конверте и заголовках From и To преобразуются в Punycode. Перед переключением проверьте, что сервер не требует исключительно NTLM, GSSAPI или CRAM-MD5.

Таймаут одной попытки curl составляет 120 секунд. После итогового ответа 250 на DATA сервис ждёт завершения QUIT не более секунды. При SIGTERM run.sh дожидается результата текущей отправки и записи ACK либо закрытия соединения с RabbitMQ. При настройке времени остановки контейнера учитывайте возможные повторные подключения SMTP. Принудительное завершение до ACK может привести к повторной доставке.

За один раз обрабатывается одно сообщение на экземпляр. При потере соединения между доставкой SMTP и подтверждением RabbitMQ возможен повтор. В штатные очереди notifications-email-handler_error и notifications-email-handler_skipped сообщения попадают через два служебных обменника в разрешённом пространстве имён Notification. Формат диагностических полей Fault, журналов, MIME-заголовков и набор способов SMTP-аутентификации отличаются от MailKit. Используйте обычные адреса вида name@example.org.

## Сравнение с .NET

Только на изолированном RabbitMQ по адресу 127.0.0.1:5672. Создайте пустой vhost bcn_test с полными правами для локального guest и тестовой учётной записью bcn_test с паролем fixture-only и тремя регулярными выражениями прав barkcloud_notification из Backend/provision-rabbitmq.sh. Не запускайте этот скрипт подготовки на рабочем брокере. Тест оставляет топологию очередей на тестовом брокере.

Нужны Python с grpcio, protobuf с MessageFactory.GetPrototype, cryptography и pika 1.x, OpenSSL в PATH, свободные порты 465 и 58227. В Windows используется дистрибутив WSL1 rattle. Путь к бинарнику внутри него указывается в формате Linux. Из корня репозитория выполните

    dotnet build Backend/BarkCloud.Notification -c Release
    python -B Backend/BarkCloud.Notification.Rattle/tests/contract.py /tmp/notification /path/to/grpc.tools/2.84.0/tools/linux_x64/protoc

Сценарий запускает локальные Configuration и SMTP, сравнивает декодированные HTML всех десяти шаблонов с .NET, проверяет STARTTLS, SMTPS, AUTH, HELO, IDN, отказ при ошибках TLS и маршрутизацию ошибок. Отдельно проверяются остановка до ответа на DATA и молчание сервера на QUIT. Не используйте настоящие адреса, ключи или пароли.
