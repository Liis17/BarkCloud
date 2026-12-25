"""Tracks and playlists."""

import seed
from parity import seeded
from parity_sharing import at

ME = 5
OTHER = 6


def run(parity):
    def music(name, who=ME, /, **numbers):
        return parity.raw(who, "MusicApi", name, **numbers)

    seed.library(parity)
    text = ""
    for number in range(50, 58):
        meta = dict(AudioArtist="Кино", AudioTitle=" " if number == 51 else f"Трек {number}", DurationSeconds=number * 1.5, Bitrate=320000) if number % 3 else {}
        text += seed.file(parity, number, f"{number}. Мелодия.v1.MP3", 4, **meta)
        for width in (128, 512) if number % 2 else ():
            text += seed.preview(parity, number, width)
        if number < 56:
            text += seed.entry(parity, 200 + number, number, f"{number} Имя.flac", 105 if number == 53 else 0, deleted=number == 54)
    parity.run_sql(text)
    music("ListTracks")
    parity.pages(ME, "MusicApi", "ListTracks", (3, 4), f2=2)
    for query in ("КИНО", "группа 1", "мелодия", "трек 5", "нет", "альбом"):
        music("ListTracks", f1=query)
    music("ListTracks", OTHER)
    for number in (4, 1, 29, 40, 54, 999):
        music("GetTrackDownloadUrl", f1=seeded(number))
    one = music("CreatePlaylist", f1=" Мой ", f2=" d ")
    two = music("CreatePlaylist", f1="Второй")
    music("CreatePlaylist", f1="  ")
    music("AddPlaylistTracks", f1=one.at(1), f2=[seeded(n) for n in (4,)])
    for number in (51, 53, 54, 57, 50):
        music("AddPlaylistTracks", f1=one.at(1), f2=[seeded(number)])
    music("AddPlaylistTracks", f1=one.at(1), f2=[seeded(1), seeded(4)])
    music("AddPlaylistTracks", f1=one.at(1), f2=[seeded(4), seeded(999)])
    music("AddPlaylistTracks", f1=one.at(1), f2=[seeded(40)])
    music("AddPlaylistTracks", f1=one.at(1))
    music("AddPlaylistTracks", OTHER, f1=one.at(1))
    music("ListPlaylistTracks", f1=one.at(1))
    music("ListPlaylistTracks", OTHER, f1=one.at(1))
    music("ListPlaylistTracks", f1=seeded(999))
    parity.compare_tables("added", ["MusicPlaylistItems", "MusicPlaylists"])
    music("ReorderPlaylistTracks", f1=one.at(1), f2=[seeded(n) for n in (50, 57, 54, 53, 51, 4, 4)])
    music("ReorderPlaylistTracks", f1=one.at(1), f2=[seeded(n) for n in (50, 57)])
    music("ReorderPlaylistTracks", f1=one.at(1), f2=[seeded(n) for n in (50, 57, 54, 53, 51, 1)])
    music("RemovePlaylistTracks", f1=one.at(1), f2=[seeded(57), seeded(1)])
    music("RemovePlaylistTracks", f1=one.at(1))
    music("ListPlaylistTracks", f1=one.at(1))
    music("UpdatePlaylist", f1=one.at(1), f2="Новое", f3=" описание ", f4=seeded(1))
    music("UpdatePlaylist", f1=one.at(1), f4=seeded(2))
    music("UpdatePlaylist", f1=one.at(1), f4=seeded(29))
    music("UpdatePlaylist", f1=one.at(1), f2=" ")
    music("UpdatePlaylist", f1=one.at(1), f4="")
    music("UpdatePlaylist", OTHER, f1=one.at(1))
    parity.pages(ME, "MusicApi", "ListPlaylists", (2, 3), f1=1)
    share = music("CreatePlaylistShare", f1=one.at(1), f2=" имя ", f3=at(1))
    music("CreatePlaylistShare", f1=one.at(1), f2="x")
    music("CreatePlaylistShare", f1=one.at(1), f4=True)
    music("CreatePlaylistShare", f1=one.at(1), f3=at(-1))
    music("CreatePlaylistShare", f1=two.at(1))
    music("CreatePlaylistShare", f1=seeded(999))
    parity.pages(ME, "MusicApi", "ListMyPlaylistShares", (2, 3), f1=1)
    parity.raw("service", "FilesServerApi", "ResolveMusicPlaylistShare", f1=share.at(2))
    parity.raw("service", "FilesServerApi", "ResolveMusicPlaylistShare", f1="нет")
    music("SharePlaylistWithUser", f1=one.at(1), f2=OTHER)
    music("SharePlaylistWithUser", f1=one.at(1), f2=OTHER)
    music("SharePlaylistWithUser", f1=one.at(1), f2=ME)
    music("SharePlaylistWithUser", OTHER, f1=one.at(1), f2=ME)
    given = music("ListMyOutgoingPlaylistShares", f1=one.at(1))
    music("ListSharedPlaylistsWithMe", OTHER)
    music("ListPlaylistTracks", OTHER, f1=one.at(1))
    parity.compare_tables("shared", without=["ExpiresAt"])
    for index in (0, 1):
        music("RevokePlaylistUserShare", f1=given.at(1)[index].at(1))
    music("RevokePlaylistShare", f1=share.at(1))
    music("ListSharedPlaylistsWithMe", OTHER)
    music("DeletePlaylist", OTHER, f1=two.at(1))
    music("DeletePlaylist", f1=two.at(1))
    music("DeletePlaylist", f1=two.at(1))
    parity.compare_tables("deleted", without=["ExpiresAt"])
