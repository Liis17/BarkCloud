"""Rows that several cases of the comparison start with."""

from parity import seeded

ROOT = seeded(0)
DAY = "2024-03-{:02} 10:20:30.123456+00"


def file(parity, number, name, media, owner=5, day=None, size=None, width=None, height=None, etag="etag", kind=2, taken=None, **metadata):
    """A stored file, with metadata if there is any."""
    at = DAY.format(day or 1 + number % 28)
    text = parity.insert(
        "UploadedFiles",
        Id=seeded(number),
        Uploaders=[owner],
        CreatedAt=at,
        UploadedAt=at if etag else None,
        Etag=etag,
        Type=kind,
        Filename=name,
        Size=size or number * 1000,
        ImageWidth=width,
        ImageHeight=height,
        MediaKind=media,
        UploadDeviceName="Pixel" if number % 2 else None,
        StorageProfileId="universal-v1",
    )
    if taken or metadata:
        text += parity.insert("FileMetadata", FileId=seeded(number), CreatedAt=at, TakenAt=taken, **metadata)
    return text


def preview(parity, original, width, profile="previews-v1"):
    """A smaller picture of a file."""
    number = original * 10000 + width
    text = file(parity, number, f"{width}.jpg", 1, width=width, height=width // 2, size=width, day=1)
    text += parity.insert(
        "FilePreviews",
        Id=seeded(number + 5000),
        OriginalFileId=seeded(original),
        PreviewFileId=seeded(number),
        TargetWidth=width if width != 4000 else 0,
        ActualWidth=width,
        ActualHeight=width // 2,
        CreatedAt=DAY.format(1),
    )
    if width == 128:
        text += parity.insert("FilePlaceholders", FileId=seeded(original), SourceFilePreviewId=seeded(number + 5000), Colors=[0], AspectRatio=2.0).replace(
            "ARRAY[0]::bigint[]", "ARRAY[" + ",".join(str(1118481 * (i % 10)) for i in range(9)) + "]"
        )
    return text


def entry(parity, number, file, name, directory=0, owner=5, day=None, deleted=False):
    return parity.insert(
        "CloudFileEntries",
        Id=seeded(number),
        OwnerId=owner,
        DirectoryId=seeded(directory),
        FileId=seeded(file),
        Name=name,
        CreatedAt=DAY.format(day or 1 + number % 28),
        IsDeleted=deleted,
        DeletedAt=DAY.format(20) if deleted else None,
        PurgeAt="2095-01-01 00:00:00+00" if deleted else None,
    )


def directory(parity, number, name, parent=None, owner=5, **columns):
    return parity.insert(
        "CloudDirectories",
        Id=seeded(number),
        OwnerId=owner,
        ParentId=seeded(parent) if parent else None,
        Name=name,
        CreatedAt=DAY.format(1),
        UpdatedAt=DAY.format(2),
        **columns,
    )


def library(parity):
    """The files 1..30 of the user 5 and 40.. of the user 6, in folders 101.. and 140.., with entries 201.. and 240.."""
    text = directory(parity, 101, "Отпуск") + directory(parity, 102, "Море", 101) + directory(parity, 103, "Пляж", 102)
    text += directory(parity, 104, "Работа", IconKey="briefcase", IconColor="#AABBCC")
    text += directory(parity, 105, "Скрытая", InheritVisibility=False, HideFromGallery=True, EffectiveHideFromGallery=True)
    text += directory(parity, 140, "Чужая", owner=6) + directory(parity, 141, "Вложенная", 140, owner=6)
    names = ["photo.jpg", "clip.mp4", "Отчёт.pdf", "song.mp3", "archive.zip", "IMG_1.HEIC", "screenshot 1.png"]
    media = [1, 2, 3, 4, 0, 1, 1]
    for number in range(1, 29):
        kind = (number - 1) % 7
        is_picture = media[kind] in (1, 2)
        details = {}
        if is_picture:
            details = dict(
                taken=f"20{10 + number % 9}-07-{1 + number % 3:02} 23:30:00+00",
                Latitude=55.5 + number if number % 2 else None,
                Longitude=37.25 if number % 2 else None,
                CameraMake="Canon",
                CameraModel="R5",
                Iso=100,
                FNumber=2.8,
                ExposureTimeSeconds=0.01,
                Orientation=1,
                Flash=False,
            )
        if media[kind] == 2:
            details.update(DurationSeconds=12.5, VideoCodec="h264", AudioCodec="aac", Bitrate=5000000, FrameRate=29.97, IsHdr=False)
        if media[kind] == 3:
            details = dict(DocumentAuthor="Автор", DocumentTitle="Заголовок", DocumentPageCount=3)
        if media[kind] == 4:
            details = dict(AudioArtist=f"Группа {number % 2}", AudioAlbum="Альбом", AudioTitle=f"Песня {number}", AudioTrackNumber=number, DurationSeconds=200.0)
        size = (4000, 3000) if is_picture else (None, None)
        text += file(parity, number, f"{number} {names[kind]}", media[kind], width=size[0], height=size[1], **details)
        if is_picture and number % 3:
            for width in (128, 512, 1024) + ((4000,) if number % 2 else ()):
                text += preview(parity, number, width)
        folder = [0, 101, 102, 103, 104, 105][number % 6]
        if number % 9:
            text += entry(parity, 200 + number, number, f"{number} {names[kind]}", folder, deleted=number % 10 == 0)
    text += file(parity, 29, "unfinished.jpg", 1, etag=None) + entry(parity, 229, 29, "unfinished.jpg")
    text += file(parity, 30, "avatar.jpg", 1, kind=1)
    for number in (40, 41, 42):
        text += file(parity, number, f"{number} чужой.jpg", 1, owner=6, width=100, height=50) + entry(parity, 200 + number, number, f"{number}.jpg", 141 if number == 42 else 140, owner=6)
    parity.run_sql(text)
