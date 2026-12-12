package com.barkfluff.BarkCloud.data.cloud

import barkcloud.files.FilesApiOuterClass.AddMusicPlaylistTracksRequest
import barkcloud.files.FilesApiOuterClass.CreateMusicPlaylistRequest
import barkcloud.files.FilesApiOuterClass.ListMusicPlaylistsRequest
import barkcloud.files.FilesApiOuterClass.MusicPlaylistInfo
import com.barkfluff.BarkCloud.grpc.GrpcManager
import java.util.concurrent.TimeUnit

/** Плейлист пользователя для выбора назначения. */
data class PlaylistCard(val id: String, val name: String, val itemsCount: Int) {
    companion object {
        fun from(p: MusicPlaylistInfo) = PlaylistCard(p.id, p.name, p.itemsCount)
    }
}

/** Доступ к плейлистам (`MusicApi`). */
class MusicRepository(private val grpc: GrpcManager) {

    /** Все плейлисты владельца, страницами до конца списка. */
    suspend fun listAllPlaylists(): List<PlaylistCard> {
        val result = mutableListOf<PlaylistCard>()
        var request = ListMusicPlaylistsRequest.newBuilder().setLimit(PAGE_SIZE).build()
        while (true) {
            val resp = grpc.musicStub().withDeadlineAfter(10, TimeUnit.SECONDS).listPlaylists(request)
            resp.itemsList.mapTo(result, PlaylistCard::from)
            if (!resp.hasNextCursorUpdatedAt() || resp.itemsCount == 0) return result
            request = ListMusicPlaylistsRequest.newBuilder()
                .setLimit(PAGE_SIZE)
                .setCursorUpdatedAt(resp.nextCursorUpdatedAt)
                .setCursorPlaylistId(resp.nextCursorPlaylistId)
                .build()
        }
    }

    suspend fun createPlaylist(name: String): PlaylistCard =
        PlaylistCard.from(
            grpc.musicStub().withDeadlineAfter(10, TimeUnit.SECONDS)
                .createPlaylist(CreateMusicPlaylistRequest.newBuilder().setName(name).build()),
        )

    suspend fun addTracks(playlistId: String, fileIds: List<String>) {
        grpc.musicStub().withDeadlineAfter(30, TimeUnit.SECONDS).addPlaylistTracks(
            AddMusicPlaylistTracksRequest.newBuilder().setPlaylistId(playlistId).addAllFileIds(fileIds).build(),
        )
    }

    private companion object {
        const val PAGE_SIZE = 100
    }
}
