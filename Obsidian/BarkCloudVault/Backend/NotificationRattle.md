# Notification на Rattle

Parent: [[Index]] · See also: [[Backend/Notification]], [[Backend/IdentityNotificationOutbox]], [[Platform/CI]]

При SIGTERM во время отправки run.sh ждёт, пока сервис отправит ACK или закроет соединение с RabbitMQ. Принудительная остановка всё ещё допускает повторную доставку. После ответа 250 на DATA ожидание QUIT ограничено секундой. Для международных доменов используется idn2. При отказе PLAIN сервис пробует LOGIN с той же политикой TLS.

Backend/BarkCloud.Notification.Rattle обрабатывает EmailNotification из очереди notifications-email-handler. Отдельного API и БД нет. При старте библиотека Configuration из Users.Rattle получает настройки для ServiceId 3. Транспорт AMQP и gRPC-клиент используют модули Files.Rattle.

src/mail.rt загружает исходные HTML из Backend/BarkCloud.Notification/Templates, экранирует подстановки и формирует MIME. run.sh передаёт письмо curl через канал. Для порта 465 используется SMTPS, для других портов STARTTLS. Email:AllowInsecure разрешает недоверенный сертификат и передачу без TLS только если сервер не объявил STARTTLS. При отказе в объявленном STARTTLS отправка прекращается. Поддерживаются AUTH PLAIN, LOGIN и отправка без AUTH.

src/main.rt подтверждает доставку после SMTP или подтверждения публикации ошибки брокером. При повторной доставке возможен дубль письма. Из-за ограничений ACL два постоянных обменника с префиксом bark-notification-bus- направляют сообщения в штатные очереди с суффиксами _error и _skipped. При ошибке отправки публикуется Fault<EmailNotification>. За один раз экземпляр обрабатывает одно письмо.

В Compose сохраняется .NET. Сборка и сравнение с .NET описаны в Backend/BarkCloud.Notification.Rattle/README.md.
