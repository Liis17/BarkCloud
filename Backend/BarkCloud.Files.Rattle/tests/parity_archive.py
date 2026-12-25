"""Archives of files, folders and albums."""

import io
import os
import urllib.request
import zipfile

import seed
from parity import seeded
from parity_uploads import upload

ME = 5
OTHER = 6


def contents(url):
    archive = zipfile.ZipFile(io.BytesIO(urllib.request.urlopen(url, timeout=60).read()))
    assert archive.testzip() is None
    # The rows of a folder come from the database without an order.
    return [[item.filename, item.CRC, item.file_size, item.is_dir()] for item in sorted(archive.infolist(), key=lambda item: item.filename)]


def run(parity):
    def archive(who=ME, /, **numbers):
        made = parity.raw(who, "CloudApi", "CreateArchive", **numbers)
        if None not in made.values:
            parity.check(f"contents {parity.of(numbers, 1)}", [contents(side["http"] + url[url.index("/download/"):]) for side, url in zip(parity.sides, made.at(2).values)])
        return made

    bodies = [
        b"abc", "повтор ".encode() * 60000, os.urandom(400000), bytes(300000), bytes(range(256)) * 1200,
        b"".join(b"%d, " % (number * number) for number in range(90000)), b"a", b"ab" * 40, os.urandom(200) * 900,
    ]
    names = ["a.txt", "A.txt", "данные.bin", "zero", "a.b.c", "папка/числа.csv", ".hidden", "a (1).txt", "много.dat"]
    sent = [upload(parity, name, body) for name, body in zip(names, bodies)]
    files = [session.at(2) for session in sent]
    theirs = upload(parity, "чужой.txt", b"theirs", OTHER).at(2)

    # Folders 1 / 2 / 3 with the files in them.
    text = seed.directory(parity, 501, "Отчёты", None) + seed.directory(parity, 502, "Год", 501) + seed.directory(parity, 503, "Месяц", 502)
    text += seed.directory(parity, 504, "Пустая", None) + seed.directory(parity, 505, "Чужая", None, owner=OTHER)
    text += parity.insert("Albums", Id=seeded(601), OwnerId=ME, Name="Мой / альбом", Description="", CreatedAt="2024-01-01Z", UpdatedAt="2024-01-01Z")
    text += parity.insert("Albums", Id=seeded(602), OwnerId=OTHER, Name="Их", Description="", CreatedAt="2024-01-01Z", UpdatedAt="2024-01-01Z")
    parity.run_sql(text)
    for side in (0, 1):
        ids = [file.values[side] for file in files]
        text = ""
        for number, (folder, file, name) in enumerate(
            [(0, 0, "a.txt"), (501, 1, "A.txt"), (501, 2, "данные.bin"), (502, 3, "x.txt"), (502, 4, "X.txt"), (503, 5, "\\w\\q"), (503, 6, ".hidden"), (503, 7, ".Hidden")]
        ):
            text += seed.entry(parity, 701 + number, 1, name, folder).replace(seeded(1), ids[file])
        for number in (0, 2, 4, 8):
            text += parity.insert("AlbumItems", Id=seeded(800 + number), AlbumId=seeded(601), FileId=ids[number], OwnerId=ME, AddedAt=f"2024-01-0{1 + number % 5}Z")
        parity.sql(side, text)

    archive()
    archive(f3=seeded(504))
    archive(f3=seeded(505))
    archive(f3=seeded(506))
    archive(f3="x")
    archive(f4=seeded(602))
    archive(f4=seeded(603))
    archive(f1=[seeded(701)], f5="  имя ")
    archive(f1=[seeded(702)], f5="Имя.ZIP")
    archive(OTHER, f1=[seeded(702)])
    archive(f1=["x", seeded(799)])
    archive(f3=seeded(501))
    archive(f3=seeded(501), f5="как/назвать")
    archive(f4=seeded(601))
    archive(f3=seeded(501), f4=seeded(601), f1=[seeded(708)], f2=[files[0]])
    archive(f2=[files[5]])
    archive(f2=[files[5], theirs])
    archive(f2=[theirs])
    archive(OTHER, f2=[theirs], f5="   ")
    parity.compare_tables("archives", ["CloudFileEntries"])
    parity.compare_tables("archives", ["UploadedFiles"], without=["Size", "Etag"])
