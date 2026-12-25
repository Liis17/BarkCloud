"""Folders, entries, the trash, favorites and the gallery."""

import seed
from parity import seeded

ME = 5


def run(parity):
    def raw(name, who=ME, /, **numbers):
        return parity.raw(who, "CloudApi", name, **numbers)

    def pages(name, *cursor, **numbers):
        parity.pages(ME, "CloudApi", name, cursor, **numbers)

    seed.library(parity)

    # Reading
    for directory in (None, 101, 102, 104, 105):
        fields = {"f1": seeded(directory)} if directory else {}
        for name in ("ListDirectory", "ListDirectoryDetailed"):
            raw(name, **fields)
            first = raw(name, **fields, f2=2)
            raw(name, **fields, f2=2, f3=first.at(3), f4=first.at(4))
    raw("ListDirectoryDetailed", f5=True)
    raw("ListDirectory", f1=seeded(140))
    raw("ListDirectory", f1=seeded(999))
    raw("ListDirectory", f1="junk")
    parity.raw(ME, "DirectorySizeApi", "GetSubdirectorySizes")
    parity.raw(ME, "DirectorySizeApi", "GetSubdirectorySizes", f1=seeded(101))
    parity.compare_tables("sizes", ["CloudDirectories"])
    for query in ("PHOTO", "отчёт", "", "  ", "%", "1"):
        raw("SearchFiles", f1=query)
    raw("SearchFiles", f1="1", f5=[1, 2])
    raw("SearchFiles", f1="1", f6=True)
    pages("SearchFiles", 3, 4, f1="1", f2=3)
    pages("ListUserImages", 2, 3, f1=4)
    for kind in range(5):
        pages("ListUserMedia", 3, 4, f1=kind, f2=3)
        raw("GetUserMediaStats", f1=kind)
    pages("ListMediaLocations", 2, 3, f1=2)
    raw("GetMemories", f1=7, f2=2)
    raw("GetMemories", f1=7, f2=1, f3=1)
    raw("GetMemories", f1=13, f2=40)
    for fields in ({}, {"f1": seeded(103)}, {"f2": seeded(203)}, {"f2": seeded(999)}, {"f1": seeded(140)}, {"f2": seeded(240)}, {"f1": "x"}):
        raw("GetPath", **fields)
    for number in (101, 104, 105, 140, 999):
        raw("GetDirectoryProperties", f1=seeded(number))
    raw("GetDirectoryProperties")

    # Folders
    made = raw("CreateDirectory", f2=" Новая ")
    raw("CreateDirectory", f2="Новая")
    raw("CreateDirectory", f2="  ")
    raw("CreateDirectory", f1=seeded(140), f2="x")
    raw("CreateDirectory", f1=seeded(999), f2="x")
    inner = raw("CreateDirectory", f1=seeded(105), f2="Внутри скрытой")
    raw("RenameDirectory", f1=made.id, f2="Отпуск")
    raw("RenameDirectory", f1=made.id, f2="Другая")
    raw("RenameDirectory", f1=made.id, f2="Другая")
    raw("RenameDirectory", f1=seeded(999), f2="Другая")
    for icon, color in (("star", "#aabbcc"), ("", ""), ("Star", ""), ("star-", ""), ("a-1", "#12345"), ("x" * 65, "")):
        raw("SetDirectoryAppearance", f1=made.id, f2=icon, f3=color)
    raw("SetDirectoryVisibility", f1=seeded(101), f2=False, f3=True, f4=True)
    raw("SetDirectoryVisibility", f1=seeded(103), f2=False, f3=False, f4=True)
    raw("SetDirectoryVisibility", f1=seeded(102), f2=True)
    raw("SetDirectoryVisibility", f1=seeded(104), f2=False)
    raw("SetDirectoryVisibility", f1=seeded(140), f2=False)
    parity.compare_tables("visibility", ["CloudDirectories"])
    raw("MoveDirectory", f1=seeded(101), f2=seeded(103))
    raw("MoveDirectory", f1=seeded(101), f2=seeded(101))
    raw("MoveDirectory", f1=seeded(103), f2=seeded(105))
    raw("MoveDirectory", f1=seeded(103), f2=seeded(140))
    raw("MoveDirectory", f1=inner.id)
    raw("MoveDirectory", f1=made.id, f2=seeded(104))
    raw("MoveDirectory", f1=made.id, f2=seeded(104))
    parity.raw(ME, "DirectorySizeApi", "GetSubdirectorySizes")
    parity.compare_tables("moved", ["CloudDirectories"])

    # Entries
    raw("AttachFile", f1=seeded(101), f2=seeded(9), f3="Файл.txt")
    raw("AttachFile", f1=seeded(101), f2=seeded(9), f3="Файл.txt")
    raw("AttachFile", f1=seeded(101), f2=seeded(18), f3="Файл.txt")
    raw("AttachFile", f2=seeded(27), f3="music", f4=True)
    raw("AttachFile", f2=seeded(40), f3="x")
    raw("AttachFile", f2=seeded(30), f3="x")
    raw("AttachFile", f2=seeded(29), f3="x")
    raw("AttachFile", f2=seeded(999), f3="x")
    raw("AttachFile", f2=seeded(9), f3="")
    raw("AttachFile", f2="x", f3="x")
    raw("RenameFileEntry", f1=seeded(201), f2="Имя.jpg")
    raw("RenameFileEntry", f1=seeded(201), f2="Имя.jpg")
    raw("RenameFileEntry", f1=seeded(207), f2="Имя.jpg")
    raw("RenameFileEntry", f1=seeded(210), f2="Имя.jpg")
    raw("RenameFileEntry", f1=seeded(240), f2="Имя.jpg")
    raw("MoveFileEntry", f1=seeded(201), f2=seeded(102))
    raw("MoveFileEntry", f1=seeded(201), f2=seeded(102))
    raw("MoveFileEntry", f1=seeded(201), f2=seeded(140))
    raw("MoveFileEntry", f1=seeded(201))
    raw("MoveFileEntries", f1=[seeded(n) for n in (201, 202, 203, 203, 210, 240, 999)] + ["junk"], f2=seeded(104))
    raw("MoveFileEntries", f1=[seeded(1)] * 101)
    raw("MoveFileEntries")
    raw("DeleteFileEntry", f1=seeded(202))
    raw("DeleteFileEntry", f1=seeded(202))
    raw("DeleteFileEntry", f1=seeded(240))
    raw("DeleteFileEntries", f1=[seeded(n) for n in (203, 204, 210, 240)])
    raw("DeleteFileEntries")
    raw("DeleteUserMedia", f1=seeded(9))
    raw("DeleteUserMedia", f1=seeded(9))
    raw("DeleteUserMedia", f1=seeded(18))
    raw("DeleteUserMedia", f1=seeded(40))
    raw("DeleteUserMedia", f1=seeded(999))
    parity.raw(ME, "DirectorySizeApi", "GetSubdirectorySizes")
    raw("DeleteDirectory", f1=seeded(101))
    raw("DeleteDirectory", f1=seeded(101))
    raw("DeleteDirectory", f1=seeded(140))
    parity.compare_tables("changed")

    # Favorites
    raw("AddFavorite", f1=seeded(1))
    raw("AddFavorite", f1=seeded(1))
    raw("AddFavorite", f1=seeded(2))
    raw("AddFavorite", f1=seeded(7))
    raw("AddFavorite", f1=seeded(29))
    raw("AddFavorite", f1=seeded(40))
    raw("AddFavorite", f1=seeded(999))
    pages("ListFavorites", 2, 3, f1=1)
    raw("RemoveFavorite", f1=seeded(1))
    raw("RemoveFavorite", f1=seeded(1))
    raw("RemoveFavorite", f1=seeded(40))
    pages("ListFileActivity", 3, 4, f1=seeded(1), f2=1)
    raw("ListFileActivity", f1=seeded(1))
    raw("ListFileActivity", f1=seeded(40))
    raw("ListFileActivity", f1=seeded(999))

    # The trash
    raw("GetTrashSummary")
    raw("GetTrashSummary", 77)
    raw("RestoreFromTrash", f1=seeded(202))
    raw("RestoreFromTrash", f1=seeded(202))
    raw("RestoreFromTrash", f1=seeded(203))
    raw("DeleteFromTrash", f1=seeded(204))
    raw("DeleteFromTrash", f1=seeded(204))
    raw("DeleteFromTrash", f1=seeded(201))
    parity.compare_tables("restored")
    raw("EmptyTrash")
    raw("GetTrashSummary")
    raw("ListTrash")
    parity.compare_tables("emptied")
