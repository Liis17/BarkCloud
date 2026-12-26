# BarkCloud — База знаний

Самохостируемое облако файлов и медиа: .NET 10 gRPC-микросервисы, веб-клиент (ASP.NET Core + React), клиенты Android, iOS, Windows и macOS.

## Архитектура

- [[Architecture|Архитектура]] — компоненты, стек, основные потоки, соглашения
- [[Glossary|Словарь терминов]] — понятия предметной области и их основные названия
- [[Platform/Infrastructure|Инфраструктура]] — docker-compose, nginx, PostgreSQL, RabbitMQ, MinIO, Seq
- [[Platform/Testing|Тестирование]] — тестовые проекты, стек, CI
- [[Platform/CI|CI/CD]] — ci.yml, выбор тестов, сборка, перенос образов, релизы, защита веток

## Backend

| Заметка | Назначение |
|---------|------------|
| [[Backend/Configuration]] | Настройки всех сервисов, зарезервированные юзернеймы |
| [[Backend/ConfigurationRattle]] | Эксперимент: порт Configuration на языке Rattle |
| [[Backend/Identity]] | Вход, токены, 2FA, сессии |
| [[Backend/IdentityRattle]] | Identity на Rattle, криптокомпонент, регистрация, OTP, WebAuthn и доставка уведомлений |
| [[Backend/IdentityNotificationOutbox]] | Outbox писем Identity и воркер доставки |
| [[Backend/SessionRevocation]] | Долговечный отзыв сессий и синхронизация реплик |
| [[Backend/Notification]] | RabbitMQ → SMTP |
| [[Backend/NotificationRattle]] | Доставка писем на Rattle, RabbitMQ и SMTP |
| [[Backend/Users]] | Профили, устройства, контакты |
| [[Backend/UsersRattle]] | Users на Rattle, UsersApi и UsersServerApi, миграции и события |
| [[Backend/AccountDeletionOutbox]] | Атомарность профиля и доставка удаления аккаунта |
| [[Backend/GrpcServer]] | Общий хостинг gRPC-сервисов |
| [[Backend/Files]] | Файлы, медиа, альбомы, API Files |
| [[Backend/FilesRattle]] | Экспериментальный перенос Files на Rattle |
| [[Backend/VideoVariants]] | AV1/WebM-варианты, очередь транскодирования и выбор качества |
| [[Backend/TranscoderRattle]] | Transcoder на Rattle, HTTP и запуск FFmpeg |
| [[Backend/FilesCloud]] | Облачная иерархия папок |
| [[Backend/DynamicFolders]] | Динамические папки |
| [[Backend/ResumableUpload]] | Upload 2.0 — загрузка частями с возобновлением |
| [[Backend/OriginalLifetime]] | Жизнь оригинала и облачные ссылки |
| [[Backend/ImagePlaceholders]] | Цветовые плейсхолдеры превью |
| [[Backend/Torrent]] | Торренты на хост-диск, стриминг, импорт |

## Web

| Заметка | Назначение |
|---------|------------|
| [[Web/WebApp]] | Веб-клиент: страницы, вход, SPA, версия |
| [[Web/Settings]] | Раздел настроек |
| [[Web/SystemUpdates]] | Обслуживание: обновление и перезапуск бэкенда |
| [[Web/S3Migration]] | Миграция бакетов S3 |
| [[Web/TextViewer]] | Просмотр текстовых файлов |

## Shared и клиентские API

| Заметка | Назначение |
|---------|------------|
| [[Shared/Proto]] | gRPC-контракты |
| [[Shared/SharedLibraries]] | Auth, Exceptions, Identity, Queue, SecurityUtilities |
| [[Shared/FolderIcons]] | Общий пак иконок папок и типов файлов (`FolderIcons/`) |
| [[Api/UsersClientGuide]] | Гайд по Users API для клиентов |
| [[Api/FilesClientGuide]] | Гайд по Files API для клиентов |

## Клиенты

| Заметка | Назначение |
|---------|------------|
| [[Android/AndroidApp]] | Android-приложение |
| [[Android/Authentication]] | Первый запуск и авторизация на Android |
| [[Android/ResumableUpload]] | Upload 2.0 на Android |
| [[Android/Offline]] | «Доступно офлайн» на Android: хранение, обновление и смена сессии |
| [[Android/Widgets]] | Виджеты хранилища, корзины и фото из альбома |
| [[Ios/IosApp]] | iOS-приложение |
| [[Ios/BackgroundUpload]] | Фоновая загрузка и Live Activity |
| [[Ios/Widgets]] | Виджеты и deep links |
| [[Ios/FileCache]] | Файловый кеш iOS |
| [[Desktop/WindowsDrive]] | Облако как диск Windows (Dokany) |
| [[Desktop/MacDrive]] | Облако в Finder (File Provider) |
| [[Tools/Builder]] | Генератор `docker-compose.yml` и `.env` |

## Документы вне vault

- `Docs/audit/` — планы и отчёты аудитов безопасности и производительности.
- `Docs/` — бриф продукта, планы фич, гайдлайны Material 3, бренд, прототипы (`Docs/prototypes/`).

## Обновление памяти

Заметки отражают текущее состояние проекта. Обновляй затронутые контракты, потоки, зависимости, ограничения и основания решений; удаляй неверные сведения. Имена файлов и папок — на английском. Changelog и дневники задач не ведутся.
