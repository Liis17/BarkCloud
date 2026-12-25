"""Public links, and access for other users."""

import datetime

import seed
from parity import seeded

ME = 5
OTHER = 6


def at(days):
    return datetime.datetime.utcnow() + datetime.timedelta(days=days)


def run(parity):
    def raw(name, who=ME, /, **numbers):
        return parity.raw(who, "CloudApi", name, **numbers)

    def public(name, /, **numbers):
        return parity.raw("service", "FilesServerApi", name, **numbers)

    seed.library(parity)
    text = ""
    for number, name in ((301, "Альбом"), (302, "Пустой")):
        text += parity.insert(
            "Albums", Id=seeded(number), OwnerId=ME, Name=name, Description="Описание" if number == 301 else None,
            CoverFileId=seeded(1) if number == 301 else None, CreatedAt=seed.DAY.format(1), UpdatedAt=seed.DAY.format(1)
        )
    for number in range(1, 13):
        text += parity.insert("AlbumItems", Id=seeded(400 + number), AlbumId=seeded(301), FileId=seeded(number), OwnerId=ME, AddedAt=seed.DAY.format(1 + number // 3))
    parity.run_sql(text)

    # Links to files
    one = raw("CreateShare", f1=seeded(1), f2="Фото")
    two = raw("CreateShare", f1=seeded(2), f2="", f3=at(2))
    raw("CreateShare", f1=seeded(3), f2="Отчёт")
    raw("CreateShare", f1=seeded(3), f2="x", f3=at(-1))
    for number in (29, 30, 40, 999):
        raw("CreateShare", f1=seeded(number), f2="x")
    raw("ListMyShares")
    parity.pages(ME, "CloudApi", "ListMyShares", (2, 3), f1=1)
    public("ResolveShare", f1=one.at(2))
    public("ResolveShare", f1=two.at(2))
    public("ResolveShare", f1="нет")
    public("ResolveShare")
    parity.raw(ME, "FilesServerApi", "ResolveShare", f1="x")
    parity.raw("service", "CloudApi", "ListMyShares")
    raw("ListMyShares")
    raw("RevokeShare", f1=one.at(1))
    raw("RevokeShare", f1=one.at(1))
    raw("RevokeShare", OTHER, f1=two.at(1))
    raw("ListFileActivity", f1=seeded(1))

    # Links to folders
    folder = raw("CreateFolderShare", f1=seeded(101))
    raw("CreateFolderShare", f1=seeded(101), f2="Имя", f3=at(3))
    raw("CreateFolderShare", f1=seeded(101), f2="Имя", f3=at(3), f4=True)
    raw("CreateFolderShare", f1=seeded(101), f4=True)
    raw("CreateFolderShare", f1=seeded(104), f2="Имя", f3=at(3))
    raw("CreateFolderShare", f1=seeded(104), f3=at(-3))
    raw("CreateFolderShare", f1=seeded(140))
    raw("CreateFolderShare", f1=seeded(999))
    parity.run_sql("""UPDATE "FolderShareLinks" SET "ExpiresAt" = '2024-01-01', "ClickCount" = 4 WHERE "Name" = 'Имя';""")
    raw("ListMyFolderShares")
    raw("CreateFolderShare", f1=seeded(104))
    parity.pages(ME, "CloudApi", "ListMyFolderShares", (2, 3), f1=1)
    public("ResolveFolderShare", f1=folder.at(2))
    public("ResolveFolderShare", f1=folder.at(2), f2=seeded(101))
    public("ResolveFolderShare", f1=folder.at(2), f2=seeded(103))
    public("ResolveFolderShare", f1=folder.at(2), f2=seeded(104))
    public("ResolveFolderShare", f1=folder.at(2), f2="junk")
    public("ResolveFolderShare", f1="junk")
    raw("RevokeFolderShare", f1=folder.at(1))
    raw("RevokeFolderShare", f1=folder.at(1))

    # Links to albums
    album = raw("CreateAlbumShare", f1=seeded(301), f3=at(1))
    raw("CreateAlbumShare", f1=seeded(301), f2="другое")
    raw("CreateAlbumShare", f1=seeded(302), f2="Имя")
    raw("CreateAlbumShare", f1=seeded(999))
    raw("CreateAlbumShare", OTHER, f1=seeded(301))
    raw("ListMyAlbumShares")
    parity.pages("service", "FilesServerApi", "ResolveAlbumShare", (3, 4), (5, 6), f1=album.at(2), f2=5)
    public("ResolveAlbumShare", f1=album.at(2))
    public("ResolveAlbumShare", f1="нет")
    raw("RevokeAlbumShare", f1=album.at(1))
    raw("RevokeAlbumShare", f1=album.at(1))
    parity.compare_tables("links", ["ShareLinks", "FolderShareLinks", "AlbumShareLinks", "FileActivityEvents"])

    # Access for users
    for number in (1, 2, 10, 29, 40, 999):
        raw("ShareFileWithUser", f1=seeded(number), f2=OTHER)
    raw("ShareFileWithUser", f1=seeded(1), f2=OTHER)
    raw("ShareFileWithUser", f1=seeded(1), f2=ME)
    raw("ShareFileWithUser", f1=seeded(1), f2=8)
    given = raw("ListMyOutgoingShares", f1=seeded(1))
    raw("ListMyOutgoingShares", f1=seeded(3))
    parity.pages(ME, "CloudApi", "ListMyOutgoingSharesAll", (2, 3), f1=2)
    parity.pages(OTHER, "CloudApi", "ListSharedWithMe", (2, 3), f1=2)
    for number in (1, 2, 3, 8, 10, 29, 40, 999):
        raw("GetSharedFileDownloadUrl", OTHER, f1=seeded(number))
    raw("DeleteFileEntry", f1=seeded(201))
    raw("ListSharedWithMe", OTHER)
    raw("GetSharedFileDownloadUrl", OTHER, f1=seeded(1))
    raw("RevokeUserShare", f1=given.map(lambda answer: answer and answer.ListFields()[0][1][0]).at(1))
    raw("RevokeUserShare", f1=seeded(5))
    raw("ListMyOutgoingShares", f1=seeded(1))

    raw("ShareFolderWithUser", f1=seeded(102), f2=OTHER)
    raw("ShareFolderWithUser", f1=seeded(102), f2=OTHER)
    raw("ShareFolderWithUser", f1=seeded(104), f2=OTHER)
    raw("ShareFolderWithUser", f1=seeded(104), f2=ME)
    raw("ShareFolderWithUser", f1=seeded(140), f2=8)
    raw("ShareFolderWithUser", f1=seeded(999), f2=8)
    folders = raw("ListMyOutgoingFolderShares")
    raw("ListSharedFoldersWithMe", OTHER)
    for number in (101, 102, 103, 104, 140, 999):
        raw("ListSharedDirectory", OTHER, f1=seeded(number))
    for number in range(1, 12):
        raw("GetSharedFileDownloadUrl", OTHER, f1=seeded(number))
    raw("RevokeFolderUserShare", f1=folders.map(lambda answer: answer and answer.ListFields()[0][1][0]).at(1))
    raw("ListSharedFoldersWithMe", OTHER)
    raw("DeleteDirectory", f1=seeded(101))
    raw("ListSharedFoldersWithMe", OTHER)
    parity.compare_tables("access", without=["ExpiresAt"])
