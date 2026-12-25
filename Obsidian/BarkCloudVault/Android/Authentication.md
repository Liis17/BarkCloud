# Android — авторизация и выбор сервера

Parent: [[Android/AndroidApp]] · Серверные контракты: [[Backend/Identity]] · [[Backend/Users]] · Общие proto: [[Shared/Proto]] · Метаданные клиентов: [[Shared/SharedLibraries]]

## Назначение

Compose-поток первого запуска, выбора сервера, входа, регистрации и сброса пароля. Навигацию и границу между обычной сессией и незавершённой регистрацией задаёт `RootNavGraph`; формы используют отдельные ViewModel и репозитории.

## Источники

| Файл | Символ | Роль |
|---|---|---|
| `Android/BarkCloud.Android/app/src/main/java/com/barkfluff/BarkCloud/ui/navigation/RootNavGraph.kt` | `RootNavGraph` | Выбор маршрута по серверу, сессии, onboarding и pending-регистрации |
| `Android/BarkCloud.Android/app/src/main/java/com/barkfluff/BarkCloud/ui/server/ServerViewModel.kt` | `ServerViewModel` | Проверка настроек и доступности сервисов |
| `Android/BarkCloud.Android/app/src/main/java/com/barkfluff/BarkCloud/grpc/ServerSettings.kt` | `ServerConfig`, `ServerSettings`, `validateServerConfig` | Валидация и сохранение сервера |
| `Android/BarkCloud.Android/app/src/main/java/com/barkfluff/BarkCloud/grpc/ServerConnectionProbe.kt` | `ReflectionServerConnectionProbe` | Проверка gRPC reflection на портах |
| `Android/BarkCloud.Android/app/src/main/java/com/barkfluff/BarkCloud/data/AuthRepository.kt` | `AuthRepository` | Вход, получение токенов и выход |
| `Android/BarkCloud.Android/app/src/main/java/com/barkfluff/BarkCloud/ui/login/LoginScreen.kt`, `LoginViewModel.kt` | `LoginScreen`, `LoginViewModel` | Выбор пароля или системного входа ключом доступа |
| `Android/BarkCloud.Android/app/src/main/java/com/barkfluff/BarkCloud/data/AuthFlowRepository.kt` | `AuthFlowRepository` | Регистрация, подтверждение и сброс пароля |
| `Android/BarkCloud.Android/app/src/main/java/com/barkfluff/BarkCloud/data/TokenStore.kt`, `TokenRefresher.kt` | `TokenStore`, `TokenRefresher` | Шифрование и обновление сессии |
| `Android/BarkCloud.Android/app/src/main/java/com/barkfluff/BarkCloud/grpc/GrpcManager.kt` | token-bound `usersStub` / `filesStub` | Стабы с заранее разрешённым access token |
| `Android/BarkCloud.Android/app/src/main/java/com/barkfluff/BarkCloud/grpc/AuthInterceptor.kt` | `FixedTokenInterceptor` | Передача fixed token без синхронного refresh |
| `Android/BarkCloud.Android/app/src/main/java/com/barkfluff/BarkCloud/data/PendingRegistrationStore.kt` | `PendingRegistrationStore` | Незавершённая регистрация отдельно от активной сессии |

## Публичные контракты

- Сервер задаётся хостом и отдельными портами Identity, Users и Files; начальные значения приходят из `BuildConfig`. Хост допускает схему HTTP/HTTPS, но не userinfo, порт или путь; каждый порт должен быть в диапазоне 1–65535.
- Перед сохранением настроек приложение параллельно проверяет gRPC reflection и ожидаемые сервисы Identity, Users и Files. Настройки принимаются только после успеха всех трёх проверок; наличие reflection не подтверждает доступность БД или файлового хранилища.
- Новый сервер по умолчанию использует штатную проверку TLS. Исключение цепочки сертификатов можно включить отдельно для выбранного хоста; при изменении хоста флаг сбрасывается.
- Вход принимает username либо email и пароль; если сервер требует OTP, форма переключается на ввод кода и допускает повторный запрос после cooldown. Подробная семантика OTP остаётся в [[Backend/Identity]].
- Регистрация при включённом подтверждении почты проходит через код подтверждения и установку пароля; если сервер сразу выдаёт registration refresh-token, шаг подтверждения пропускается.
- Новый пароль проверяется клиентом: минимум 8 Unicode code points и максимум 72 байта UTF-8. Код подтверждения фильтруется до шести ASCII-цифр.
- Сброс пароля завершается отправкой email-кода, нового пароля и двух независимых флагов. «Сбросить все passkey» и «Выйти с других устройств» включены по умолчанию; текст под ними объясняет удаление ключей и выход с устройств. Сброс passkey можно отключить, чтобы сохранить ключи, а отзыв сессий не удаляет их. Выбор сохраняется при ошибке подтверждения, неверном TOTP и повторной отправке email-кода. Если у аккаунта включён Authenticator, сервер после проверки email-кода требует TOTP: на шаге нового пароля появляется дополнительное поле, и повторная отправка передаёт оба кода (`AuthenticatorCode` в `ConfirmResetPasswordRequest`). Ошибка TOTP не возвращает к вводу email-кода; новый запрос письма сбрасывает требование и код TOTP. Сессия сохраняется только после полного успеха.

## Зависимости и взаимодействия

- `AuthRepository` вызывает Identity для входа и выхода; `AuthFlowRepository` обращается к Identity для регистрации/сброса и к Users для проверки доступности username. Ошибки gRPC отображаются по error code и trailer `x-retry-after-seconds`.
- `ClientMetadataInterceptor` добавляет device/app metadata к gRPC-вызовам; `AuthInterceptor` добавляет актуальный `x-auth-token`, кроме методов `Auth` и `CreateToken`.
- Avatar control RPC и `SetProfilePicture` сначала асинхронно разрешают access token, затем используют `GrpcManager` stubs с фиксированным токеном и deadline. Общий предел на разрешение токена и один RPC — 15 секунд; этот путь не попадает в синхронный `runBlocking` refresh внутри обычного `AuthInterceptor`.
- Best-effort отмена avatar-сессии использует последний известный access token (даже если он истёк), fixed-token stub и предел 5 секунд. Она не запускает refresh; сервер может отклонить просроченный токен.
- `TokenStore` хранит один AES-GCM-шифротекст токенов и локального user ID в credential-protected SharedPreferences; ключ AES-256 создаётся в Android Keystore. User ID заполняется при загрузке собственного профиля и очищается вместе с сессией. Смена идентичности инвалидирует активные загрузки файлового кеша. При первом чтении `TokenStore` переносит старые значения из `EncryptedSharedPreferences`.
- При запуске наличие сохранённого refresh-токена открывает основной экран и локальные данные даже после истечения его срока по часам устройства. Сетевой сбой сохраняет сессию. Серверный отказ при обновлении токена и явный выход закрывают доступ к кешу этой сессии.
- `TokenRefresher` выполняет одно обновление access-token на всех ожидающих и начинает его за 60 секунд до истечения. Обновление идёт в собственном scope: отмена или дедлайн одного вызова прекращает только его ожидание. Недействительный refresh очищает сессию; если за время запроса пользователь вышел или вошёл заново, результат к новой сессии не применяется. Вызов `CreateToken` ограничен дедлайном 20 секунд (`GrpcManager`), иначе обновление, зависшее на мёртвом соединении, задерживало бы все авторизованные вызовы. `AuthInterceptor` ждёт токен через `runBlocking` не дольше дедлайна самого вызова.
- Если сервер отвечает UNAUTHENTICATED на обычный вызов, `AuthInterceptor` сообщает отправленный токен в `TokenRefresher.invalidate`, а `GlobalParam.expireAccessToken` помечает истёкшим только его (уже обновлённый токен не трогается). Следующий вызов выполняет refresh. Так клиент восстанавливается, когда локальный срок ещё не истёк, а сервер токен уже не принимает (сервер проверяет срок без `ClockSkew`, отзыв сессии). Токен, выпущенный меньше 30 секунд назад, не сбрасывается — защита от шторма refresh.
- `GlobalParam.sessionActive` общий для процесса: воркеры создают собственные `GlobalParam`, и очистка сессии в воркере сразу переводит UI на вход.
- `SessionForegroundObserver`, зарегистрированный в `BarkCloudApplication` через `ProcessLifecycleOwner`, проверяет access-token при запуске и возврате из фона. Проверка выполняется в IO scope с пределом 15 секунд через общий `TokenRefresher`; действующий токен не вызывает сетевого запроса. Временная ошибка сохраняет сессию, следующий запрос или возврат из фона повторяет попытку.
- `PendingRegistrationStore` хранит отдельную AES-GCM-запись с ключом сервера, профилем, registration refresh-token и сроком действия. Пароль туда не записывается, а pending-токен не включает основную сессию.
- После успешной установки пароля токены сохраняются в обычную сессию, затем pending-запись удаляется. При повторном продолжении сначала проверяется, не был ли пароль уже принят сервером. Серверные контракты описаны в [[Backend/Identity]].

## Вход по ключу доступа

- Android получает `PublicKeyCredentialRequestOptions` и challenge через `BeginWebAuthnAssertion`, запускает Credential Manager, затем передаёт assertion и challenge ID в `CompleteWebAuthnAssertion`. Успешный `AuthResponse` сохраняется в обычную сессию.
- Запрос discoverable credential не требует логина. Отмена системного диалога оставляет пользователя на форме входа.
- Release APK подписывается из Base64-переменных окружения; сертификат задаётся для self-hosted Identity и связывается с доменом через `/.well-known/assetlinks.json`. Builder предзаполняет отпечаток сертификатом официального APK; при собственной подписи значение меняют, пустое отключает Android passkeys.
- Asset links должны использовать отношение `delegate_permission/common.get_login_creds`; серверные настройки описаны в [[Backend/Identity]] и [[Web/WebApp]].

## Ограничения и важные детали

- Смена сервера отбрасывает pending-регистрацию, привязанную к предыдущей конфигурации.
- Пароль и коды подтверждения не попадают в `SavedStateHandle`; для восстановления регистрации сохраняются только несекретные поля профиля. В сбросе через `SavedStateHandle` сохраняется логин, а reset ID и секретные поля остаются состоянием текущего ViewModel.
- `AppLock` отображается поверх основного графа только при активной сессии; выход из сессии уводит из main на login.
