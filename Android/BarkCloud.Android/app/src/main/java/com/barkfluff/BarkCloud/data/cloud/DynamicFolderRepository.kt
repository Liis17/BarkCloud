package com.barkfluff.BarkCloud.data.cloud

import barkcloud.files.FilesApiOuterClass.ListDynamicFoldersResponse
import barkcloud.files.FilesApiOuterClass.ListDynamicFolderItemsResponse
import com.barkfluff.BarkCloud.data.cache.CloudListingCache
import com.barkfluff.BarkCloud.data.cache.ListingChange
import com.barkfluff.BarkCloud.data.cache.ListingGroup
import com.barkfluff.BarkCloud.data.cache.applying
import com.barkfluff.BarkCloud.data.cache.readPage
import java.util.concurrent.TimeUnit

import barkcloud.files.FilesApiOuterClass.CreateDynamicFolderRequest
import barkcloud.files.FilesApiOuterClass.DeleteDynamicFolderRequest
import barkcloud.files.FilesApiOuterClass.DfCombinator
import barkcloud.files.FilesApiOuterClass.DfViewMode
import barkcloud.files.FilesApiOuterClass.ListDynamicFolderItemsRequest
import barkcloud.files.FilesApiOuterClass.ListDynamicFoldersRequest
import barkcloud.files.FilesApiOuterClass.MediaKind
import barkcloud.files.FilesApiOuterClass.UpdateDynamicFolderRequest
import com.barkfluff.BarkCloud.grpc.GrpcManager

class DynamicFolderRepository(
    private val grpc: GrpcManager,
    private val listings: CloudListingCache? = null,
) {

    suspend fun listFolders(): DynamicFoldersPage {
        val request = ListDynamicFoldersRequest.getDefaultInstance()
        val (resp, savedAtMillis) = listings.readPage(ListingGroup.DYNAMIC, null, request, ListDynamicFoldersResponse::parseFrom) {
            grpc.dynamicFolderStub().withDeadlineAfter(10, TimeUnit.SECONDS).listDynamicFolders(request)
        }
        return DynamicFoldersPage(resp.foldersList.map(DynamicFolderCard::from), savedAtMillis)
    }

    suspend fun listItems(
        folderId: String,
        limit: Int = 60,
        cursorCreatedAtMillis: Long? = null,
        cursorFileId: String = "",
    ): DynamicFolderItemsPage {
        val req = ListDynamicFolderItemsRequest.newBuilder()
            .setFolderId(folderId)
            .setLimit(limit)
            .setCursorFileId(cursorFileId)
        if (cursorCreatedAtMillis != null) req.setCursorCreatedAt(cursorCreatedAtMillis.toTimestamp())
        val request = req.build()
        val (resp, savedAtMillis) = listings.readPage(ListingGroup.DYNAMIC, null, request, ListDynamicFolderItemsResponse::parseFrom, ListDynamicFolderItemsResponse::without) {
            grpc.dynamicFolderStub().withDeadlineAfter(10, TimeUnit.SECONDS).listDynamicFolderItems(request)
        }
        return DynamicFolderItemsPage(
            items = resp.itemsList.map { MediaAsset.from(it.file) },
            nextCursorCreatedAtMillis = if (resp.hasNextCursorCreatedAt()) resp.nextCursorCreatedAt.toEpochMillis() else null,
            nextCursorFileId = resp.nextCursorFileId,
            savedAtMillis = savedAtMillis,
        )
    }

    suspend fun create(
        name: String,
        combinator: DfCombinator,
        rules: List<DynamicFolderRule>,
        viewMode: DfViewMode,
    ): DynamicFolderCard {
        val resp = listings.applying(ListingChange.dynamicFolders()) {
            grpc.dynamicFolderStub().createDynamicFolder(
                CreateDynamicFolderRequest.newBuilder()
                    .setName(name)
                    .setCombinator(combinator)
                    .addAllRules(rules.map { it.toProto() })
                    .setViewMode(viewMode)
                    .build()
            )
        }
        return DynamicFolderCard.from(resp)
    }

    suspend fun update(
        folderId: String,
        name: String,
        combinator: DfCombinator,
        rules: List<DynamicFolderRule>,
        viewMode: DfViewMode,
    ): DynamicFolderCard {
        val resp = listings.applying(ListingChange.dynamicFolders()) {
            grpc.dynamicFolderStub().updateDynamicFolder(
                UpdateDynamicFolderRequest.newBuilder()
                    .setFolderId(folderId)
                    .setName(name)
                    .setCombinator(combinator)
                    .addAllRules(rules.map { it.toProto() })
                    .setViewMode(viewMode)
                    .build()
            )
        }
        return DynamicFolderCard.from(resp)
    }

    suspend fun delete(folderId: String) {
        listings.applying(ListingChange.dynamicFolders()) {
            grpc.dynamicFolderStub().deleteDynamicFolder(
                DeleteDynamicFolderRequest.newBuilder().setFolderId(folderId).build()
            )
        }
    }
}

private fun ListDynamicFolderItemsResponse.without(hidden: Set<String>): ListDynamicFolderItemsResponse =
    if (hidden.isEmpty()) this
    else toBuilder().clearItems().addAllItems(itemsList.filterNot { it.isHidden(hidden) }).build()
