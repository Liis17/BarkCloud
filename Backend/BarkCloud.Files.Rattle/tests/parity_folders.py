"""Albums and dynamic folders."""

import seed
from parity import seeded

ME = 5
OTHER = 6


def run(parity):
    def album(name, who=ME, /, **numbers):
        return parity.raw(who, "AlbumApi", name, **numbers)

    def dynamic(name, who=ME, /, **numbers):
        return parity.raw(who, "DynamicFolderApi", name, **numbers)

    seed.library(parity)
    one = album("CreateAlbum", f1=" Лето ", f2=" описание ")
    album("CreateAlbum", f1="Лето")
    album("CreateAlbum", f1=" ")
    two = album("CreateAlbum", f1="Зима")
    album("ListAlbums")
    album("AddItemsToAlbum", f1=one.at(1), f2=[seeded(1)])
    album("AddItemsToAlbum", f1=one.at(1), f2=[seeded(n) for n in (1, 2, 3, 6, 7, 7, 10, 20, 29, 999)])
    album("AddItemsToAlbum", f1=one.at(1), f2=[seeded(2)])
    album("AddItemsToAlbum", f1=one.at(1), f2=[seeded(4)])
    album("AddItemsToAlbum", f1=one.at(1))
    album("AddItemsToAlbum", f1=one.at(1), f2=[seeded(2), seeded(40)])
    album("AddItemsToAlbum", f1=one.at(1), f2=["x"])
    album("AddItemsToAlbum", f1=seeded(999), f2=[seeded(2)])
    album("AddItemsToAlbum", OTHER, f1=one.at(1), f2=[seeded(40)])
    album("AddItemsToAlbum", f1=two.at(1), f2=[seeded(9)])
    album("ListAlbumItems", f1=one.at(1))
    parity.pages(ME, "AlbumApi", "ListAlbumItems", (3, 4), f1=one.at(1), f2=2)
    album("ListAlbumItems", f1=one.at(1), f5=2)
    album("ListAlbumItems", f1=seeded(999))
    album("ListAlbumItems", OTHER, f1=one.at(1))
    parity.pages(ME, "AlbumApi", "ListAlbums", (2, 3), f1=1)
    album("UpdateAlbum", f1=one.at(1), f2="Зима")
    album("UpdateAlbum", f1=one.at(1), f2=" ")
    album("UpdateAlbum", f1=one.at(1), f2="Осень", f3="", f4=seeded(2))
    album("UpdateAlbum", f1=one.at(1), f4=seeded(40))
    album("UpdateAlbum", f1=one.at(1), f4=seeded(29))
    album("UpdateAlbum", f1=one.at(1), f4="")
    album("UpdateAlbum", f1=one.at(1), f4=seeded(1))
    album("UpdateAlbum", f1=one.at(1))
    ids = [seeded(n) for n in range(1, 29)]
    album("ListFileAlbumMemberships", f1=ids)
    album("ListFileAlbumMemberships", f1=ids, f2=one.at(1).map(lambda id: f"1:{2:032x}:{id.replace('-', '')}"))
    for page in ("1", "1:" + "0" * 32 + ":" + "1" * 32, "2:" + f"{2:032x}" + ":" + "1" * 32, "x" * 67):
        album("ListFileAlbumMemberships", f1=ids, f2=page)
    album("ListFileAlbumMemberships")
    album("ListFileAlbumMemberships", f1=["x"])
    album("ListFileAlbumMemberships", f1=[seeded(0)])
    album("ListFileAlbumMemberships", f1=[f"{1:032x}"])
    album("ListFileAlbumMemberships", f1=ids * 10)
    album("RemoveItemsFromAlbum", f1=one.at(1), f2=[seeded(1), seeded(5)])
    album("RemoveItemsFromAlbum", f1=one.at(1), f2=[seeded(1)])
    album("RemoveItemsFromAlbum", f1=one.at(1))
    parity.compare_tables("albums", ["Albums", "AlbumItems", "FileActivityEvents"])
    parity.raw(ME, "CloudApi", "CreateAlbumShare", f1=one.at(1))
    album("DeleteAlbum", OTHER, f1=one.at(1))
    album("DeleteAlbum", f1=one.at(1))
    album("DeleteAlbum", f1=one.at(1))
    parity.compare_tables("albums deleted")

    # Dynamic folders
    text = ""
    for number in range(1, 29):
        text += parity.insert("FileHashes", FileId=seeded(number), Hash=f"hash{number % 5 if number % 7 in (1, 2, 5) else number}")
    parity.run_sql(text + """UPDATE "UploadedFiles" SET "CreatedAt" = date_trunc('hour', now()) - interval '1 hour' WHERE "Filename" LIKE '1%' AND "Type" = 2;""")
    dynamic("ListDynamicFolders")
    for key in ("recent-media", "recent-docs", "large", "screenshots", "duplicate-media", "duplicate-files", "unattached-files", "unattached-media", "none"):
        parity.pages(ME, "DynamicFolderApi", "ListDynamicFolderItems", (3, 4), f1="sys-" + key, f2=3)
    dynamic("ListDynamicFolderItems", f1="sys-duplicate-media", f5=2)
    rules = [
        (1, 1, "3"), (1, 1, "-3"), (1, 1, "x"), (1, 2, "2024-03-10"), (1, 3, "2024-03-10T10:20:30.1234567Z"), (1, 3, "03/12/2024 05:00"),
        (1, 3, "2024-03-10T12:00:00+03:00"), (1, 3, "2024-02-30"), (1, 7, "3"), (2, 1, "4000"), (2, 2, "2015-01-01"), (2, 3, "2015-01-01"),
        (3, 4, "5000"), (3, 5, "5000"), (3, 7, "5000"), (3, 0, "5000"), (3, 4, "x"), (4, 6, "PHOTO"), (4, 9, "1 "), (4, 8, "Pdf"), (4, 7, "3 отчёт.PDF"),
        (4, 0, "%"), (4, 6, " "), (5, 7, "1, 2, 9,x"), (5, 7, "9"), (6, 0, ".JPG"), (6, 0, "mp4"), (7, 4, "100"), (7, 5, "100"), (8, 7, "3000"),
        (9, 6, "pix"), (9, 7, "pixel"), (10, 6, "canon r"), (10, 7, "Canon R5"), (10, 8, "5"), (10, 9, "x"), (0, 0, "x"), (11, 1, "3"),
    ]
    for number, (field, operator, value) in enumerate(rules):
        folder = dynamic("CreateDynamicFolder", f1=f"Папка {number}", f3=[{"field": field, "operator": operator, "value": value}], f4="star", f6=number % 2)
        if folder.values[0]:
            dynamic("ListDynamicFolderItems", f1=folder.at(1), f2=5)
    both = [{"field": 5, "operator": 7, "value": "1"}, {"field": 3, "operator": 4, "value": "9000"}]
    dynamic("CreateDynamicFolder", f1="Все", f3=both, f5=" #123 ")
    any_of = dynamic("CreateDynamicFolder", f1="Любое", f2=1, f3=both)
    nothing = dynamic("CreateDynamicFolder", f1="Пустая")
    parity.pages(ME, "DynamicFolderApi", "ListDynamicFolderItems", (3, 4), f1=any_of.at(1), f2=9)
    dynamic("ListDynamicFolderItems", f1=nothing.at(1), f2=2)
    dynamic("CreateDynamicFolder", f1="Пустая")
    dynamic("CreateDynamicFolder", f1=" ")
    dynamic("UpdateDynamicFolder", f1=nothing.at(1), f2="Любое")
    dynamic("UpdateDynamicFolder", f1=nothing.at(1), f2="Новая", f3=1, f4=both, f5="", f6="#1", f7=1)
    dynamic("UpdateDynamicFolder", f1=nothing.at(1), f4=[{"field": 1, "operator": 1, "value": ""}])
    dynamic("UpdateDynamicFolder", f1=nothing.at(1))
    dynamic("UpdateDynamicFolder", f1="sys-large")
    dynamic("UpdateDynamicFolder", f1="x")
    dynamic("UpdateDynamicFolder", OTHER, f1=nothing.at(1))
    dynamic("ListDynamicFolderItems", OTHER, f1=nothing.at(1))
    dynamic("ListDynamicFolderItems", f1="x")
    dynamic("ListDynamicFolderItems", f1=seeded(999))
    dynamic("DeleteDynamicFolder", f1="sys-large")
    dynamic("DeleteDynamicFolder", OTHER, f1=nothing.at(1))
    dynamic("DeleteDynamicFolder", f1=nothing.at(1))
    dynamic("DeleteDynamicFolder", f1=nothing.at(1))
    dynamic("ListDynamicFolders")
    parity.compare_tables("dynamic folders", ["DynamicFolders"])
