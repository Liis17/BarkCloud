# Backend — Files: облачная иерархия

Parent: [[Backend/Files]]
See also: [[Backend/OriginalLifetime]] · [[Backend/DynamicFolders]] · [[Api/FilesClientGuide]]

## Назначение

Иерархия файлов — PostgreSQL-дерево папок и записей, которые ссылаются на блобы `UploadFile`. Сами объекты хранятся отдельно в S3; эта модель задаёт имена, расположение, корзину и пользовательский доступ.

## Источники

| Файл | Символ | Роль |
|---|---|---|
| `Backend/BarkCloud.Files/Domain/CloudDirectory.cs` | `CloudDirectory` | Папка и ссылка на родителя |
| `Backend/BarkCloud.Files/Domain/CloudFileEntry.cs` | `CloudFileEntry` | Запись о блобе в дереве |
| `Backend/BarkCloud.Files/Persistence/CloudHierarchyStorage.cs` | `CloudHierarchyStorage` | Чтение и изменение дерева |
| `Backend/BarkCloud.Files/Persistence/FilesContext.cs` | индексы и FK | Уникальность и целостность ссылок |
| `Backend/BarkCloud.Files/Persistence/CloudTreeLocks.cs` | `LockCloudTreesAsync` | PostgreSQL advisory locks по владельцам |
| `Backend/BarkCloud.Files/Services/TrashPurgeService.cs` | окончательная очистка | Освобождение владельца и удаление сирот |
| `Shared/BarkCloud.Proto/files_api.proto` | `CloudApi` | gRPC-контракт |

## Публичные контракты

`CloudApi` требует пользовательскую авторизацию. Основные группы RPC:

| Группа | RPC |
|---|---|
| Дерево | `CreateDirectory`, `RenameDirectory`, `MoveDirectory`, `DeleteDirectory`, `ListDirectory`, `ListDirectoryDetailed`, `GetPath`, `SearchFiles` |
| Свойства, видимость и значок | `GetDirectoryProperties`, `SetDirectoryVisibility`, `SetDirectoryAppearance` |
| Записи | `AttachFile`, `RenameFileEntry`, `MoveFileEntry`, `MoveFileEntries`, `DeleteFileEntry`, `DeleteFileEntries` |
| Галерея | `ListUserMedia`, `GetUserMediaStats`, `DeleteUserMedia`, `SetVideoThumbnail` |
| Корзина | `ListTrash`, `GetTrashSummary`, `RestoreFromTrash`, `DeleteFromTrash`, `EmptyTrash` |
| Избранное и ссылки | `AddFavorite`, `RemoveFavorite`, `ListFavorites`, `CreateShare`, `ListMyShares`, `RevokeShare` |
| Дополнительные данные | `CreateArchive`, `ListFileActivity`, `GetMemories`, `ListMediaLocations` |
| Публичные папки/альбомы | `CreateFolderShare`, `ListMyFolderShares`, `RevokeFolderShare`; соответствующие RPC `CreateAlbumShare`, `ListMyAlbumShares`, `RevokeAlbumShare` |
| Доступ пользователям | Файлы: `ShareFileWithUser`, `RevokeUserShare`, `ListMyOutgoingShares`, `ListMyOutgoingSharesAll`, `ListSharedWithMe`, `GetSharedFileDownloadUrl`; папки: `ShareFolderWithUser`, `RevokeFolderUserShare`, `ListMyOutgoingFolderShares`, `ListSharedFoldersWithMe`, `ListSharedDirectory` |

Полный контракт с сообщениями находится в `Shared/BarkCloud.Proto/files_api.proto`. Практические шаги клиента собраны в [[Api/FilesClientGuide]].

### Массовые операции и компактный листинг

- `MoveFileEntries` переносит до 100 записей (больше — `InvalidArgument`) в одну папку под одним `LockTree` с той же семантикой, что `MoveFileEntry`. Ошибка целевой папки (нет, чужая) отклоняет весь пакет; не найденные записи и конфликты имени (в том числе внутри пакета) возвращаются по каждой записи в `failed` с кодом ошибки сервера и не отменяют остальные. Запись, уже лежащая в целевой папке, считается перенесённой, поэтому повтор пакета безопасен. Обработчик — `Features/Cloud/MoveFileEntries`; имена в папке проверяются одним запросом `GetLiveFileEntryNames`.
- `ListDirectoryRequest.compact` (только `ListDirectoryDetailed`) — облегчённые страницы для полного обхода папки: лимит до 1000, без превью и ссылок, подпапки только на странице без курсора. Остальные клиенты флаг не передают и получают прежний ответ; страницы без флага по-прежнему содержат подпапки на каждой странице.

### История файла

`ListFileActivity` при чтении добавляет в `details_json` текущие пути папок рядом с их id: `directoryPath`, `oldDirectoryPath`, `newDirectoryPath`. Корень передаётся как `/`, удалённая папка как `null`. В базе хранятся только id, поэтому пути есть и у старых событий, а после переименования папки история показывает её новое имя.

### Сортировка и вид папок

- `ListDirectoryRequest.sort`/`sort_descending` задают порядок полного `ListDirectoryDetailed`: имя, дата загрузки (`CloudFileEntry.CreatedAt`), дата создания (`FileMetadata.TakenAt`, без неё дата загрузки) или тип. Тип означает категорию в порядке подписей (аудио, видео, документ, файл, фото), затем расширение и имя. Подпапки всегда стоят перед файлами: для дат по `CreatedAt`, для типа по имени от А до Я.
- Без новых полей ответ прежний: имя от А до Я и пара `next_cursor_name`/`next_cursor_entry_id`. Для остальных порядков страница отдаёт непрозрачный `next_cursor` (`Persistence/FileSortCursor.cs`): он сам хранит сортировку, поэтому следующему запросу она не нужна. Повреждённый курсор даёт `FileSortInvalidException`.
- `DirectoryViewSettings` (ключ `OwnerId` + `DirectoryId`) хранит вид (список или сетка) и сортировку каждой папки владельца; корень записан как `Guid.Empty`, поэтому внешнего ключа нет. Пишет `SetDirectoryView`, читает `ListDirectoryDetailed` с `use_saved_view`: применяет сохранённый порядок и возвращает `view`. Строки удаляются вместе с папкой и при удалении пользователя.
- `ListUserMedia` принимает только даты загрузки и создания, `MusicApi.ListTracks` только дату загрузки и имя (показанное название трека). [[Backend/FilesRattle]] сортировку и `SetDirectoryView` не поддерживает.

### Видимость папок

`CloudDirectory.HideFromGallery` и `HideFromSearch` — собственные настройки папки; `EffectiveHideFromGallery` и `EffectiveHideFromSearch` — итоговые значения с учётом предков. Для каждого признака действует правило:

```text
effective = (InheritVisibility && ParentId != null) ? parent.effective : own
```

Корневая папка владельца не материализована и всегда видима. Верхнеуровневая папка (`ParentId=null`) не наследует виртуальный корень. При включении наследования сервер сбрасывает собственные `HideFromGallery` и `HideFromSearch` в `false`, так как они не участвуют в итоговой видимости. При сохранении настроек верхнеуровневой папки сервер устанавливает `InheritVisibility = !(HideFromGallery || HideFromSearch)`: если включено хотя бы одно скрытие, папка сохранит собственные настройки при переносе; если оба флага выключены, она сможет унаследовать настройки нового родителя. Перенос папки в корень применяет то же правило к её собственным флагам.

### Значок папки

`CloudDirectory.IconKey` (ключ из [[Shared/FolderIcons]], ≤ 64) и `IconColor` (`#RRGGBB`) — оформление папки; null — стандартная иконка и цвет темы. Поля приходят в `DirectoryInfo.icon_key`/`icon_color` из `ListDirectory`, `ListDirectoryDetailed` и `GetDirectoryProperties`. `SetDirectoryAppearance` (только владелец) проверяет лишь формат: пак серверу неизвестен; пустые поля сбрасывают значок. Некорректный ввод — `DirectoryAppearanceInvalidException`. Изменение значка не меняет `UpdatedAt`.

`SetDirectoryVisibility` и `MoveDirectory` выполняют изменение и пересчёт поддерева сверху вниз под `CloudHierarchyStorage.LockTree`. `CreateDirectory` также использует этот lock и инициализирует итоговые флаги новой папки значениями родителя. `DirectoryVisibility.RecomputeSubtreeAsync` пересчитывает effective-флаги перемещённого поддерева и поддерева после смены настроек.

`GetDirectoryProperties` возвращает собственные и итоговые флаги, наличие родителя, а также количество живых записей, вложенных папок и суммарный размер живых файлов во всём поддереве. Записи корзины в эти счётчики не входят. Счётчики пересчитываются при каждом запросе; размер поддерева из кеша в этом RPC пока не используется.

`DirectorySizeApi.GetSubdirectorySizes` (отдельный файл `directory_sizes_api.proto`, `files_api.proto` не меняется) возвращает размеры подпапок заданной папки. Веб вызывает его параллельно с `ListDirectoryDetailed` внутри одного HTTP-запроса `/api/cloud/list` и выводит результат как `sizeLabel` папки.

**Кеш размера поддерева.** Колонки `CloudDirectory.SubtreeSizeBytes` (null — не посчитано или устарело) и `SizeVersion`. Пересчёт выполняется лениво при чтении: устаревшие папки считаются через обход поддерева и сохраняются с условием по версии, поэтому параллельная инвалидация не оставляет устаревшее значение. Инвалидация идёт в `FilesContext.SaveChangesAsync` в той же транзакции, что и изменение: затрагиваются старая и новая папка записи, родители удалённой или перенесённой папки и папки живых записей изменённого файла, а также все их предки. Переименование и видимость кеш не сбрасывают.

Правило для будущего кода: прямой `ExecuteUpdate`/SQL, меняющий принадлежность живых записей, `IsDeleted` или `UploadFile.Size`, обходит перехват и должен инвалидировать кеш сам. Синхронный `SaveChanges` запрещён и бросает исключение.

`HideFromGallery` исключает файл из `ListUserMedia`, `GetUserMediaStats`, устаревшего `ListUserImages`, `GetMemories`, `ListMediaLocations` и `MusicApi.ListTracks`. `SearchFiles` применяет этот фильтр только при `exclude_hidden_from_gallery=true` (веб передаёт флаг для поиска фото и видео). `SearchApi.Search` использует `HideFromSearch` для принадлежащих владельцу файловых секций и обычных результатов-папок.

Остальные пути сохраняют содержимое: `ListDirectory*`, динамические папки, альбомы и их элементы, плейлисты и их треки, `ListSharedDirectory`, корзина и `ResolveHit`. Секция Shared глобального поиска также не использует настройки видимости владельца. В том числе скрытые файлы остаются доступными в альбомах и плейлистах.

## Ограничения и важные детали

- `CloudDirectory.ParentId=null` представляет корень; запись корневого файла хранит `DirectoryId=Guid.Empty`. В RPC пустой `directory_id` также означает корень.
- `CloudFileEntry` связывает `OwnerId`, папку и `FileId`; её `Name` — отображаемое имя в дереве, оно не меняет имя/метаданные блоба. Идентификатор записи (`entry_id`) отличается от идентификатора блоба (`file_id`).
- Корневая папка владельца не материализуется. Системные папки помечены `CloudDirectory.SystemKind`: фото, видео, музыка и прочие документы. `AttachFile.route_by_media_kind` направляет файл в одну из них.
- PostgreSQL обеспечивает уникальность имени папки в пределах владельца и родителя, а также имени живой записи в папке. Частичный уникальный индекс `(OwnerId, FileId)` с `IsDeleted=false` не допускает двух живых записей одного блоба у владельца; записи корзины не участвуют в этом индексе.
- `AttachFile` принимает только готовый файл, загруженный этим владельцем. При уже существующей живой записи повторная привязка отклоняется. Конфликт имени разрешается суффиксом.
- Удаление записи — мягкое: она получает `IsDeleted`, `DeletedAt` и `PurgeAt`. Блоб и владение сохраняются до окончательной очистки. Срок хранения в корзине — 14 дней.
- `DeleteUserMedia(file_id)` переносит все живые записи этого блоба в корзину. Если записей ещё не было, создаёт запись сразу в корзине, чтобы удаление оставалось восстановимым.
- `DeleteFromTrash`, `EmptyTrash` и фоновый `TrashCleanupService` передают записи в `TrashPurgeService`; окончательное удаление блоба и инварианты владения описаны в [[Backend/OriginalLifetime]].
- `ListUserImages` в proto помечен deprecated; для фото и видео предназначен `ListUserMedia`. Листинг использует пару курсора `(cursor_created_at, cursor_file_id)`.
- Динамические папки рассчитываются отдельно и не являются каталогами дерева — [[Backend/DynamicFolders]].

## Зависимости и взаимодействия

Дерево хранится через EF Core в PostgreSQL. Операции записи используют `CloudHierarchyStorage.LockTree`: транзакция и advisory lock владельца сериализуют структурные изменения. S3 вызывается при окончательной очистке блобов, а не при переименовании и перемещении записей.
