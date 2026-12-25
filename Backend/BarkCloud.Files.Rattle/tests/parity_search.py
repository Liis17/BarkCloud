"""The search over everything, tags, names and ratings."""

import seed
from parity import seeded

ME = 5
OTHER = 6


def run(parity):
    def search(name, who=ME, /, **numbers):
        return parity.raw(who, "SearchApi", name, **numbers)

    seed.library(parity)
    text = seed.directory(parity, 106, "Тайник отпуск", EffectiveHideFromSearch=True, HideFromSearch=True)
    text += seed.file(parity, 60, "тайное фото.jpg", 1) + seed.entry(parity, 260, 60, "тайное фото.jpg", 106)
    text += seed.file(parity, 61, "100%_готово\\.txt", 0) + seed.entry(parity, 261, 61, "100%_готово\\.txt")
    text += seed.file(parity, 62, None, 0)
    text += seed.file(parity, 63, "Договор аренды.docx", 3, DocumentTitle="Договор", DocumentAuthor="Иванов", DocumentSubject="аренда")
    text += seed.entry(parity, 263, 63, "Договор аренды.docx", deleted=True)
    text += seed.file(parity, 64, "Kino - Gruppa krovi.mp3", 4, AudioTitle="Группа крови", AudioArtist="Kino")
    text += seed.entry(parity, 264, 64, "Kino - Gruppa krovi.mp3", deleted=True)
    parity.run_sql(text)
    for number, name, details in ((1, "Отпуск на море", "лето 2024"), (2, "Работа", None)):
        parity.raw(ME, "AlbumApi", "CreateAlbum", f1=name, f2=details or "")
        parity.raw(ME, "MusicApi", "CreatePlaylist", f1=name + " музыка", f2=details or "")
    parity.raw(ME, "DynamicFolderApi", "CreateDynamicFolder", f1="Отпускные", f3=[{"field": 4, "operator": 6, "value": "photo"}])
    for number in (40, 41):
        parity.raw(OTHER, "CloudApi", "ShareFileWithUser", f1=seeded(number), f2=ME)
    parity.raw(OTHER, "CloudApi", "ShareFolderWithUser", f1=seeded(140), f2=ME)
    given = parity.raw(OTHER, "MusicApi", "CreatePlaylist", f1="Чужой плейлист")
    parity.raw(OTHER, "MusicApi", "SharePlaylistWithUser", f1=given.at(1), f2=ME)
    parity.raw(ME, "CloudApi", "AddFavorite", f1=seeded(1))

    for color, name in (("#aabbcc", "  Море   и солнце "), ("#112233", "море И солнце"), ("#12345", "a"), ("red", "a"), ("#000000", ""), ("#000000", "x" * 51)):
        search("SaveUserTag", f2=name, f3=color)
    search("SaveUserTag", f2="ﬁnal ①", f3="#ABCDEF")
    search("SaveUserTag", f1="нет", f2="a", f3="#ABCDEF")
    search("SaveUserTag", f1=seeded(999), f2="a", f3="#ABCDEF")
    search("ReplaceFileSearchMetadata", f1=seeded(1), f2="  Лучший  кадр ", f3=["МОРЕ и солнце", "Новый", "новый", " ", "Ёлка", "ель", "zebra", "Abc", "abd"], f4=5)
    search("ReplaceFileSearchMetadata", f1=seeded(3), f3=["новый", "ﬁnal 1"], f4=4)
    search("ReplaceFileSearchMetadata", f1=seeded(2), f2="клип", f3=["Новый"])
    search("ReplaceFileSearchMetadata", f1=seeded(4), f4=6)
    search("ReplaceFileSearchMetadata", f1=seeded(4), f3=["x" * 51])
    search("ReplaceFileSearchMetadata", f1=seeded(4), f3=[f"t{n}" for n in range(21)])
    search("ReplaceFileSearchMetadata", f1=seeded(4), f2="й" * 121)
    search("ReplaceFileSearchMetadata", f1=seeded(29))
    search("ReplaceFileSearchMetadata", f1="x")
    search("ReplaceFileSearchMetadata", OTHER, f1=seeded(1))
    search("GetFileSearchMetadata", f1=seeded(1))
    search("GetFileSearchMetadata", f1=seeded(5))
    search("GetFileSearchMetadata", f1="")
    parity.compare_tables("tags", ["UserTags", "FileTags", "FileRatings", "FileSearchAliases"], without=["Id", "UpdatedAt", "CreatedAt"])
    tags = search("ListUserTags")
    search("GetSearchFilterOptions")
    search("GetSearchFilterOptions", OTHER)

    queries = ["", "а", "отпуск", "ОТПУСК", "photo", "1 photo.jpg", "море", "песня", "группа 1", "автор", "заголовок", "договор", "kino", "чужой"]
    queries += ["100%_", "\\.", "_", "новый", "лучший", "клип", "тайн", "скриншоты", "дубликаты", "скриншотц", "фотографи", "догавор", "плэйлист", "ﬁnal", "x" * 201]
    for query in queries:
        search("Search", f1=query)
    for query in ("photo", "отпуск", "скриншоты", "догавор", "screenshat"):
        for section in range(1, 11):
            page, cursor = 0, ""
            while page < 6:
                found = search("Search", f1=query, f2=[{"section": section, "limit": 1 + section % 2, "cursor": cursor}] if not page else cursor.map(lambda c: [{"section": section, "limit": 1 + section % 2, "cursor": c}]))
                part = found.at(1)[0]
                page += 1
                cursor = part.at(3)
                if not any(cursor.values if hasattr(cursor, "values") else [cursor]):
                    break
    search("Search", f1="photo", f2=[{"section": 1, "cursor": "мусор"}])
    search("Search", f1="photo", f2=[{"section": 1, "cursor": "YWJj"}])
    search("Search", f1="photo", f2=[{"section": 0}, {"section": 3, "limit": 500}, {"section": 77}])
    for number in (1, 4, 5):
        search("Search", f4=number)
        search("Search", f1="photo", f4=number)
    search("Search", f4=0)
    search("Search", f1="а", f4=5)
    for index in range(3):
        chosen = tags.at(1)[index].at(1)
        search("Search", f3=chosen.map(lambda tag: [tag]))
        search("Search", f3=chosen.map(lambda tag: [tag, tag]), f4=5, f2=[{"section": 1}, {"section": 9}])
    search("Search", f3=[seeded(999)])
    search("Search", f3=["нет"])

    for kind in range(0, 14):
        for number in (1, 2, 3, 4, 5, 10, 60, 62, 63, 101, 106, 140, 40, 201, 203, 204, 205, 210, 260, 263, 999):
            search("ResolveHit", f1=kind, f2=seeded(number))
    search("ResolveHit", f1=8, f2="sys-large")
    search("ResolveHit", f1=7, f2="sys-large")
    search("ResolveHit", f1=1, f2=" ")
    search("ResolveHit", f1=1, f2="x")

    one, two = tags.at(1)[0].at(1), tags.at(1)[1].at(1)
    search("SaveUserTag", f1=one, f2="Переименован", f3="#010203")
    search("SaveUserTag", f1=two, f2="переименован", f3="#010203")
    search("DeleteUserTag", f1=two)
    search("DeleteUserTag", f1=two)
    search("DeleteUserTag", OTHER, f1=one)
    search("DeleteUserTag", f1="нет")
    search("ReplaceFileSearchMetadata", f1=seeded(1), f4=0)
    search("GetFileSearchMetadata", f1=seeded(1))
    parity.compare_tables("changed", ["UserTags", "FileTags", "FileRatings", "FileSearchAliases"], without=["Id", "UpdatedAt", "CreatedAt"])
