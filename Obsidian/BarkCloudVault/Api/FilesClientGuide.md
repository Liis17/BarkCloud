# Files API — практический гайд клиента

Parent: [[Backend/Files]]
See also: [[Backend/ResumableUpload]] · [[Backend/FilesCloud]] · [[Backend/DynamicFolders]] · [[Backend/ImagePlaceholders]]

## Назначение

Практические шаги клиента для загрузки, просмотра галереи и работы с облачными папками. Полные серверные детали находятся в профильных заметках; источник контрактов — `Shared/BarkCloud.Proto/files_api.proto` (`package barkcloud.files`, C# namespace `BarkCloud.Proto.Files`).

## Источники

| Файл | Символ | Роль |
|---|---|---|
| `Shared/BarkCloud.Proto/files_api.proto` | Files-сервисы и сообщения | gRPC-контракт |
| `Backend/BarkCloud.Files/Host/FilesApiService.cs` | `FilesApiService` | RPC управления загрузкой |
| `Backend/BarkCloud.Files/Host/FilesController.cs` | upload/download routes | HTTP-контракт передачи байтов |
| `Backend/BarkCloud.Files/Features/Cloud/AttachFile/AttachFileCommandHandler.cs` | `AttachFile` | требования к привязке в облако |
| `Backend/BarkCloud.Files/Host/CloudApiService.cs` | `CloudApiService` | дерево и галерея |
| `Backend/BarkCloud.Files/Services/UnifiedSearchService.cs` | `UnifiedSearchService` | единый поиск и разрешение хита |

## Публичные контракты

### Загрузка

Для resumable-передачи вызовите `FilesApi.CreateUploadSession` с уникальным для операции `idempotency_key`, именем, размером, MIME-типом и SHA-256. `file_type` необязателен и по умолчанию равен `CLOUD_FILE`; для аватара передайте `USER_AVATAR`. Сервер вернёт `session_id`, `file_id`, состояние и размер части.

1. Отправляйте части по `PUT /file-upload/{session_id}/parts/{part_number}`.
2. Для каждой части передайте `Content-Type: application/octet-stream`, точный `Content-Range: bytes start-end/total`, соответствующий диапазону `Content-Length` и `X-Upload-Token` из ответа. В запрос части не передавайте access token.
3. При прерывании вызовите `ResumeUploadSession`: используйте новый токен и список `uploaded_parts`; пропускайте только части с `has_etag=true` и ожидаемым размером, остальные отправьте повторно.
4. Вызовите `CompleteUploadSession`, затем опрашивайте `GetUploadSession`, пока статус не станет `READY`.
5. Для появления файла в облачной папке вызовите `CloudApi.AttachFile` с `file_id`.

Для аватара размер ограничен 20 MiB. Дождитесь `READY`, затем передайте `file_id` в `UsersApi.SetProfilePicture`; `AttachFile` для аватара не вызывается. Сервер хранит исходный объект, его размер и SHA-256 без отдельного avatar-resize pipeline. Явный `UNKNOWN` или неподдерживаемое значение `file_type` отклоняется.

Полный протокол, расчёт размеров частей и состояния — [[Backend/ResumableUpload]].

`FilesApi.GetUploadUrl` остаётся в gRPC-контракте и продолжает возвращать URL внутреннего Files, но `POST /upload/{uploadId}` всегда отвечает HTTP 418 (`legacy_upload_removed`) и не принимает multipart. Для загрузок используйте только Upload 2.0: `CreateUploadSession`, части и `CompleteUploadSession`.

### Скачивание и карточка файла

- Для собственных файлов запрашивайте `FilesApi.GetTempDownloadUrl(file_ids)`; используйте возвращённые `file_urls[].url` и `preview_url`, не конструируйте URL самостоятельно. Чужой ID отклоняет весь пакет. Для файла, которым поделились с пользователем, используйте `CloudApi.GetSharedFileDownloadUrl`.
- Для видео эти ответы также содержат `video_qualities`: `VideoQualityInfo` задаёт `height`, `width`, `file_size`, `is_original` и временный `url`. Для доступа через пользовательский grant поле возвращает `GetSharedFileDownloadUrl`; публичные `ResolveShare`, `ResolveFolderShare`, `ResolveAlbumShare` и списки общей директории передают его внутри `PublicFileEntry`. Используйте URL из записи; blob-id варианта не выдаётся и напрямую анонимно не скачивается.
- `UploadFileInfo.previews` содержит размеры и URL отдельных миниатюр. `preview_url` верхнего уровня deprecated.
- Для полного просмотра JPEG-варианта используйте `jpeg_view_url`; оригинал скачивается отдельно по обычной download-ссылке.
- `GetFileMetadata(file_id)` для готового собственного файла возвращает `has_metadata`; показывайте только заданные optional поля.

### Галерея

- Используйте `CloudApi.ListUserMedia` с `kind=PHOTO` или `VIDEO`; продолжайте выдачу парой `(next_cursor_created_at, next_cursor_file_id)`.
- `sort` = `FILE_SORT_UPLOADED_AT` или `FILE_SORT_TAKEN_AT` с `sort_descending` меняет порядок; тогда продолжайте выдачу полем `cursor` из `next_cursor`. Без `sort` действует прежний порядок и пара курсора. `UserImageItem.taken_at` приходит при сортировке по дате создания: для фото из EXIF это местное время съёмки, помеченное как UTC, поэтому показывайте его без сдвига пояса; у видео и документов это настоящий UTC, отличить их можно по типу файла.
- `ListUserImages` помечен deprecated.
- Действие удаления из галереи — `DeleteUserMedia(file_id)`; API принимает ID блоба, а не ID записи папки.
- `placeholder.colors` и `placeholder.aspect_ratio` можно передать карточке до декодирования превью — [[Backend/ImagePlaceholders]].
- `UploadFileInfo.video_meta` (длительность, кодеки, битрейт, HDR) заполняется для видео в `ListUserMedia`, полном (не compact) `ListDirectoryDetailed`, `ListAlbumItems` и `ListDynamicFolderItems`, если метаданные уже извлечены; остальные листинги его не передают.

### Облачные папки и альбомы

- Пустой `directory_id` в запросах дерева означает корень, если не задан `route_by_media_kind=true`. `ListDirectory` возвращает метаданные, `ListDirectoryDetailed` также содержит `UploadFileInfo`.
- `ListDirectoryDetailed` с `use_saved_view=true` применяет сохранённую сортировку папки и возвращает `view` (вид и сортировка; `DEFAULT` значит «не настроено»). Изменяет их `SetDirectoryView`, пустой `directory_id` означает корень. Клиент должен поддерживать оба вида курсора: `next_cursor` и, для порядка по имени от А до Я, `next_cursor_name`/`next_cursor_entry_id`.
- `file_id` обозначает загруженный блоб; `entry_id` — запись этого блоба в дереве. Для переименования, перемещения и удаления записи используйте `entry_id`; для `AttachFile` — `file_id`.
- Для массового переноса используйте `MoveFileEntries` (до 100 записей в одну папку, результат по каждой записи); для полного обхода большой папки — `ListDirectoryDetailed` с `compact=true`.
- `AttachFile` вызывайте только после статуса `READY`. Параметр `route_by_media_kind=true` позволяет серверу выбрать системную папку по типу файла.
- Фото и видео добавляются в альбомы через `AlbumApi.AddItemsToAlbum`; страница альбома использует `ListAlbums` и `ListAlbumItems`. Курсор альбомов — пара `(cursor_updated_at, cursor_album_id)`, элементов — `(cursor_added_at, cursor_file_id)`.

Публичные ссылки (`CreateShare`, `CreateFolderShare`, `CreateAlbumShare`, `MusicApi.CreatePlaylistShare`) принимают необязательный `expires_at` — момент в будущем, иначе `ShareExpiryInvalidException`; без него ссылка бессрочная. `*ShareInfo.expires_at` возвращает срок, пустой — бессрочно. У папки, альбома и плейлиста ссылка одна на объект: повторное создание меняет срок активной ссылки только при `replace_expiry=true`, а истёкшую заменяет новой ссылкой с новым токеном и сброшенным счётчиком. Истёкшую ссылку `Resolve*` возвращает как `found=false`, как и отозванную.

`CloudApi.GetDirectoryProperties(directory_id)` возвращает свойства папки, рекурсивные счётчики живых файлов и вложенных папок, суммарный размер и собственные/effective-настройки видимости. `CloudApi.SetDirectoryVisibility` сохраняет `inherit`, `hide_from_gallery` и `hide_from_search`; для верхнеуровневой папки сервер рассчитывает `inherit` по её собственным флагам. Скрытие из галереи не убирает файл из папок, альбомов и плейлистов.

`DirectoryInfo.icon_key` и `icon_color` задают значок папки: ключ иконки из пака `FolderIcons/` ([[Shared/FolderIcons]]) и цвет подложки `#RRGGBB`. Пустое значение — стандартная папка и цвет темы; неизвестный клиенту ключ тоже показывается как обычная папка. `CloudApi.SetDirectoryAppearance(directory_id, icon_key, icon_color)` сохраняет оба поля разом и возвращает обновлённый `DirectoryInfo`; пустые строки сбрасывают значок.

В `CloudApi.SearchFilesRequest` передавайте `exclude_hidden_from_gallery=true`, если поиск обслуживает галерею и должен исключать файлы из папок, скрытых из галереи. Без этого флага обычный поиск Files включает их. Этот параметр не управляет `SearchApi.Search`, который применяет отдельную настройку скрытия из поиска.

### Поиск

Личный каталог доступен через `SearchApi.ListUserTags(Empty)` → `UserTagList.items[{id,name,color}]`, `SaveUserTag({id?,name,color})` → `UserTagData` и `DeleteUserTag({id})` → `Empty`. Пустой id создаёт тег, цвет задаётся как `#RRGGBB`, имя — 1–50 символов. Дубликаты после нормализации запрещены (`AlreadyExists`); чужой id недоступен (`NotFound`). Переименование меняет назначения на файлах владельца, удаление снимает их. `ReplaceFileSearchMetadata` по-прежнему принимает строки (до 20 тегов); новые имена автоматически добавляются в каталог, поэтому старые клиенты совместимы. Цвет не влияет на поиск. Подробности хранения — [[Backend/Files#Поиск]].

`GetSearchFilterOptions(Empty)` возвращает личные теги с `file_count` — количеством различных готовых оригиналов, видимых владельцу в обычном поиске; сортировка: популярность, нормализованное имя, UUID, нулевые значения в конце. `ReplaceFileSearchMetadataRequest.rating` — additive optional `int32`: отсутствие сохраняет текущий рейтинг, `0` сбрасывает, `1..5` задаёт личную оценку владельца оригинала. `FileSearchMetadata.rating` возвращает `0`, если оценки нет. В `SearchRequest` можно передать до 20 уникальных `tag_ids` и optional рейтинг только `1..5`; все выбранные условия и текст соединяются через AND. Неизвестный или чужой UUID даёт пустую выборку без раскрытия каталога. При активных фильтрах используйте только секции photos, videos, files и tracks; пустой запрос поддерживается. `SearchResponse.filters_applied` позволяет Web проверить, что сервер применил новые условия.

`SearchApi.Search` возвращает секции с рангом, сходством и курсором, рассчитанными PostgreSQL. `match_field` называет поле, определившее совпадение (`name`, `alias`, `tag`, `title`, `artist`, `album`, `documentTitle`, `documentAuthor`, `documentSubject` или `description`); `match_value` содержит отображаемое исходное значение. У системных и пользовательских динамических папок, папок и shared-объектов поле называется `name`. Для алиаса и тега `match_value` сохраняет исходный регистр и пробелы.

Поиск учитывает длинный текст целиком: например, короткое значение поля `report` может совпасть с запросом `quarterly report finances`. Порог опечаток — `word_similarity >= 0.45`, и триграммы используются только при длине нормализованного запроса от четырёх символов. Страницы без курсора сначала ищут точное совпадение, префикс и подстроку; нечёткий поиск включается только если ни одна из них не нашла результата. Страница с курсором продолжает режим по его рангу: 2 и выше — строгий поиск, 1 и ниже — нечёткий. Запрос нормализуется в NFKC, lowercase и схлопывается по пробелам; алиасы и теги сравниваются с сохранённой нормализованной формой, а имена и метаданные — в исходной форме средствами PostgreSQL. Поэтому визуально эквивалентные Unicode-строки в сырых именах могут вести себя по правилам `lower`/`ILIKE`/`pg_trgm`.

При нескольких совпавших полях сначала учитываются ранг и сходство, затем приоритет поля, после него — `COLLATE "C"` PostgreSQL. Для `ResolveHit` без поискового запроса `match_field` и `match_value` пусты.

`SearchHit.jpeg_view_url` (поле 16, обратно совместимое) содержит ссылку на полноразмерный JPEG-вид для просмотра — заполняется для хитов файлов владельца из `UploadFile.JpegViewFileId` и пустая у альбомов, папок, shared-объектов и legacy-файлов без JPEG-вида; выбор `preview_url` при этом не меняется. Веб-прокси `/api/search` и `/api/search/hit` отдаёт её как `jpegViewUrl`.

## Ограничения и важные детали

- `CheckFileHash` и `CheckFileHashes` — read-only проверки SHA-256 для UX дубликатов; ответ включает `exists` и `existing_locations`. `CheckFileHashes` дополнительно отдаёт `file_ids` по каждому хешу (пригодные ID владельца); клиент выбирает наименьший, а при `exists=true` без ID действие по хешу не выполняет. Совпадающее содержимое не объединяет блобы, и отдельная загрузка создаст отдельный файл.
- `FileNotReadyException` означает, что обработка ещё не завершена; повторите чтение состояния сессии. `FileAlreadyAttachedException` означает, что у владельца уже есть живая запись этого файла в дереве.
- Обновление критериев и получение содержимого динамических папок описаны в [[Backend/DynamicFolders]].

### Проверка вхождения файлов в альбомы

AlbumApi.ListFileAlbumMemberships принимает file_ids (не более 200) и page_token. Ответ содержит memberships (file_id, album_id) и next_page_token; непустой токен передаётся со следующим запросом для того же набора файлов. Страница содержит до 500 связей, доступных текущему владельцу. Старый сервер возвращает UNIMPLEMENTED.
