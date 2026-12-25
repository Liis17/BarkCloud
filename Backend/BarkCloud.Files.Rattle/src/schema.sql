CREATE TABLE IF NOT EXISTS "__EFMigrationsHistory" (
    "MigrationId" character varying(150) NOT NULL,
    "ProductVersion" character varying(32) NOT NULL,
    CONSTRAINT "PK___EFMigrationsHistory" PRIMARY KEY ("MigrationId")
);

START TRANSACTION;
CREATE TABLE "FileHashes" (
    "FileId" uuid NOT NULL,
    "Hash" character varying(64) NOT NULL,
    CONSTRAINT "PK_FileHashes" PRIMARY KEY ("FileId")
);

CREATE TABLE "TempFiles" (
    "Id" uuid NOT NULL,
    "OriginalFileId" uuid NOT NULL,
    "ExpiresAt" timestamp with time zone NOT NULL,
    CONSTRAINT "PK_TempFiles" PRIMARY KEY ("Id")
);

CREATE TABLE "UploadedFiles" (
    "Id" uuid NOT NULL,
    "Uploaders" bigint[] NOT NULL,
    "CreatedAt" timestamp with time zone NOT NULL,
    "UploadedAt" timestamp with time zone,
    "Etag" text,
    "Type" integer NOT NULL,
    "Filename" text,
    "PreviewId" uuid,
    "Size" bigint NOT NULL,
    "ImageWidth" integer,
    "ImageHeight" integer,
    CONSTRAINT "PK_UploadedFiles" PRIMARY KEY ("Id")
);

CREATE INDEX "IX_FileHashes_Hash" ON "FileHashes" ("Hash");

CREATE INDEX "IX_TempFiles_OriginalFileId" ON "TempFiles" ("OriginalFileId");

INSERT INTO "__EFMigrationsHistory" ("MigrationId", "ProductVersion")
VALUES ('20260518172338_InitialCreate', '10.0.12');

COMMIT;

START TRANSACTION;
CREATE TABLE "CloudDirectories" (
    "Id" uuid NOT NULL,
    "OwnerId" bigint NOT NULL,
    "ParentId" uuid,
    "Name" text NOT NULL,
    "CreatedAt" timestamp with time zone NOT NULL,
    "UpdatedAt" timestamp with time zone NOT NULL,
    CONSTRAINT "PK_CloudDirectories" PRIMARY KEY ("Id")
);

CREATE TABLE "CloudFileEntries" (
    "Id" uuid NOT NULL,
    "OwnerId" bigint NOT NULL,
    "DirectoryId" uuid NOT NULL,
    "FileId" uuid NOT NULL,
    "Name" text NOT NULL,
    "CreatedAt" timestamp with time zone NOT NULL,
    CONSTRAINT "PK_CloudFileEntries" PRIMARY KEY ("Id")
);

CREATE INDEX "IX_CloudDirectories_OwnerId_ParentId" ON "CloudDirectories" ("OwnerId", "ParentId");

CREATE UNIQUE INDEX "IX_CloudDirectories_OwnerId_ParentId_Name" ON "CloudDirectories" ("OwnerId", "ParentId", "Name");

CREATE INDEX "IX_CloudFileEntries_FileId" ON "CloudFileEntries" ("FileId");

CREATE INDEX "IX_CloudFileEntries_OwnerId_DirectoryId" ON "CloudFileEntries" ("OwnerId", "DirectoryId");

CREATE UNIQUE INDEX "IX_CloudFileEntries_OwnerId_DirectoryId_Name" ON "CloudFileEntries" ("OwnerId", "DirectoryId", "Name");

INSERT INTO "__EFMigrationsHistory" ("MigrationId", "ProductVersion")
VALUES ('20260518174041_AddCloudDirectories', '10.0.12');

COMMIT;

START TRANSACTION;
ALTER TABLE "UploadedFiles" DROP COLUMN "PreviewId";

CREATE TABLE "FilePreviews" (
    "Id" uuid NOT NULL,
    "OriginalFileId" uuid NOT NULL,
    "PreviewFileId" uuid NOT NULL,
    "TargetWidth" integer NOT NULL,
    "ActualWidth" integer NOT NULL,
    "ActualHeight" integer NOT NULL,
    "CreatedAt" timestamp with time zone NOT NULL,
    CONSTRAINT "PK_FilePreviews" PRIMARY KEY ("Id")
);

CREATE UNIQUE INDEX "IX_FilePreviews_OriginalFileId_TargetWidth" ON "FilePreviews" ("OriginalFileId", "TargetWidth");

CREATE INDEX "IX_FilePreviews_PreviewFileId" ON "FilePreviews" ("PreviewFileId");

INSERT INTO "__EFMigrationsHistory" ("MigrationId", "ProductVersion")
VALUES ('20260518180038_AddFilePreviews', '10.0.12');

COMMIT;

START TRANSACTION;
DROP INDEX "IX_CloudFileEntries_FileId";

ALTER TABLE "UploadedFiles" ADD "MediaKind" integer NOT NULL DEFAULT 0;

UPDATE "UploadedFiles" SET "MediaKind" = 1 WHERE "ImageWidth" IS NOT NULL AND "ImageWidth" > 0;

CREATE TABLE "AlbumItems" (
    "Id" uuid NOT NULL,
    "AlbumId" uuid NOT NULL,
    "FileId" uuid NOT NULL,
    "OwnerId" bigint NOT NULL,
    "AddedAt" timestamp with time zone NOT NULL,
    CONSTRAINT "PK_AlbumItems" PRIMARY KEY ("Id")
);

CREATE TABLE "Albums" (
    "Id" uuid NOT NULL,
    "OwnerId" bigint NOT NULL,
    "Name" text NOT NULL,
    "Description" text,
    "CoverFileId" uuid,
    "CreatedAt" timestamp with time zone NOT NULL,
    "UpdatedAt" timestamp with time zone NOT NULL,
    CONSTRAINT "PK_Albums" PRIMARY KEY ("Id")
);


DELETE FROM "CloudFileEntries" e
USING (
    SELECT "Id", ROW_NUMBER() OVER (
        PARTITION BY "OwnerId", "FileId" ORDER BY "CreatedAt", "Id"
    ) AS rn
    FROM "CloudFileEntries"
) d
WHERE e."Id" = d."Id" AND d.rn > 1;

CREATE UNIQUE INDEX "IX_CloudFileEntries_OwnerId_FileId" ON "CloudFileEntries" ("OwnerId", "FileId");

CREATE INDEX "IX_AlbumItems_AlbumId_AddedAt" ON "AlbumItems" ("AlbumId", "AddedAt");

CREATE UNIQUE INDEX "IX_AlbumItems_AlbumId_FileId" ON "AlbumItems" ("AlbumId", "FileId");

CREATE INDEX "IX_AlbumItems_FileId" ON "AlbumItems" ("FileId");

CREATE UNIQUE INDEX "IX_Albums_OwnerId_Name" ON "Albums" ("OwnerId", "Name");

CREATE INDEX "IX_Albums_OwnerId_UpdatedAt" ON "Albums" ("OwnerId", "UpdatedAt");

INSERT INTO "__EFMigrationsHistory" ("MigrationId", "ProductVersion")
VALUES ('20260524204149_AddMediaKindAndAlbums', '10.0.12');

COMMIT;

START TRANSACTION;
DROP INDEX "IX_CloudFileEntries_OwnerId_DirectoryId_Name";

DROP INDEX "IX_CloudFileEntries_OwnerId_FileId";

ALTER TABLE "CloudFileEntries" ADD "DeletedAt" timestamp with time zone;

ALTER TABLE "CloudFileEntries" ADD "IsDeleted" boolean NOT NULL DEFAULT FALSE;

ALTER TABLE "CloudFileEntries" ADD "PurgeAt" timestamp with time zone;

CREATE UNIQUE INDEX "IX_CloudFileEntries_OwnerId_DirectoryId_Name" ON "CloudFileEntries" ("OwnerId", "DirectoryId", "Name") WHERE "IsDeleted" = false;

CREATE UNIQUE INDEX "IX_CloudFileEntries_OwnerId_FileId" ON "CloudFileEntries" ("OwnerId", "FileId") WHERE "IsDeleted" = false;

CREATE INDEX "IX_CloudFileEntries_PurgeAt" ON "CloudFileEntries" ("PurgeAt") WHERE "IsDeleted" = true;

INSERT INTO "__EFMigrationsHistory" ("MigrationId", "ProductVersion")
VALUES ('20260525213058_AddTrashToCloudFileEntries', '10.0.12');

COMMIT;

START TRANSACTION;
CREATE TABLE "FavoriteFiles" (
    "Id" uuid NOT NULL,
    "OwnerId" bigint NOT NULL,
    "FileId" uuid NOT NULL,
    "CreatedAt" timestamp with time zone NOT NULL,
    CONSTRAINT "PK_FavoriteFiles" PRIMARY KEY ("Id")
);

CREATE INDEX "IX_FavoriteFiles_OwnerId_CreatedAt" ON "FavoriteFiles" ("OwnerId", "CreatedAt");

CREATE UNIQUE INDEX "IX_FavoriteFiles_OwnerId_FileId" ON "FavoriteFiles" ("OwnerId", "FileId");

INSERT INTO "__EFMigrationsHistory" ("MigrationId", "ProductVersion")
VALUES ('20260525223410_AddFavoriteFiles', '10.0.12');

COMMIT;

START TRANSACTION;
ALTER TABLE "UploadedFiles" ADD "UploadDeviceName" text;

INSERT INTO "__EFMigrationsHistory" ("MigrationId", "ProductVersion")
VALUES ('20260528041219_AddUploadDeviceName', '10.0.12');

COMMIT;

START TRANSACTION;
CREATE TABLE "ShareLinks" (
    "Id" uuid NOT NULL,
    "OwnerId" bigint NOT NULL,
    "FileId" uuid NOT NULL,
    "Token" text NOT NULL,
    "Name" text NOT NULL,
    "CreatedAt" timestamp with time zone NOT NULL,
    "ClickCount" bigint NOT NULL,
    CONSTRAINT "PK_ShareLinks" PRIMARY KEY ("Id")
);

CREATE INDEX "IX_ShareLinks_OwnerId_CreatedAt" ON "ShareLinks" ("OwnerId", "CreatedAt");

CREATE UNIQUE INDEX "IX_ShareLinks_Token" ON "ShareLinks" ("Token");

INSERT INTO "__EFMigrationsHistory" ("MigrationId", "ProductVersion")
VALUES ('20260528215548_AddShareLinks', '10.0.12');

COMMIT;

START TRANSACTION;
CREATE TABLE "FileMetadata" (
    "FileId" uuid NOT NULL,
    "CreatedAt" timestamp with time zone NOT NULL,
    "TakenAt" timestamp with time zone,
    "CreatorTool" text,
    "Latitude" double precision,
    "Longitude" double precision,
    "Altitude" double precision,
    "CameraMake" text,
    "CameraModel" text,
    "LensModel" text,
    "FocalLengthMm" double precision,
    "FNumber" double precision,
    "ExposureTimeSeconds" double precision,
    "Iso" integer,
    "Orientation" integer,
    "Flash" boolean,
    "DurationSeconds" double precision,
    "VideoCodec" text,
    "AudioCodec" text,
    "Bitrate" bigint,
    "FrameRate" double precision,
    "DocumentAuthor" text,
    "DocumentTitle" text,
    "DocumentSubject" text,
    "DocumentPageCount" integer,
    CONSTRAINT "PK_FileMetadata" PRIMARY KEY ("FileId")
);

INSERT INTO "__EFMigrationsHistory" ("MigrationId", "ProductVersion")
VALUES ('20260530132207_AddFileMetadata', '10.0.12');

COMMIT;

START TRANSACTION;
ALTER TABLE "CloudDirectories" ADD "SystemKind" integer NOT NULL DEFAULT 0;

CREATE INDEX "IX_CloudDirectories_OwnerId_SystemKind" ON "CloudDirectories" ("OwnerId", "SystemKind") WHERE "SystemKind" <> 0;

INSERT INTO "__EFMigrationsHistory" ("MigrationId", "ProductVersion")
VALUES ('20260531224619_AddCloudDirectorySystemKind', '10.0.12');

COMMIT;

START TRANSACTION;
CREATE TABLE "FileGrants" (
    "Id" uuid NOT NULL,
    "OwnerId" bigint NOT NULL,
    "RecipientId" bigint NOT NULL,
    "FileId" uuid NOT NULL,
    "CreatedAt" timestamp with time zone NOT NULL,
    CONSTRAINT "PK_FileGrants" PRIMARY KEY ("Id")
);

CREATE INDEX "IX_FileGrants_FileId" ON "FileGrants" ("FileId");

CREATE UNIQUE INDEX "IX_FileGrants_OwnerId_FileId_RecipientId" ON "FileGrants" ("OwnerId", "FileId", "RecipientId");

CREATE INDEX "IX_FileGrants_RecipientId_CreatedAt" ON "FileGrants" ("RecipientId", "CreatedAt");

INSERT INTO "__EFMigrationsHistory" ("MigrationId", "ProductVersion")
VALUES ('20260531234227_AddFileGrants', '10.0.12');

COMMIT;

START TRANSACTION;
CREATE INDEX IF NOT EXISTS "IX_UploadedFiles_Uploaders" ON "UploadedFiles" USING gin ("Uploaders");

INSERT INTO "__EFMigrationsHistory" ("MigrationId", "ProductVersion")
VALUES ('20260602120000_AddUploadedFilesUploadersIndex', '10.0.12');

COMMIT;

START TRANSACTION;
CREATE TABLE "FolderShareLinks" (
    "Id" uuid NOT NULL,
    "OwnerId" bigint NOT NULL,
    "DirectoryId" uuid NOT NULL,
    "Token" text NOT NULL,
    "Name" text NOT NULL,
    "CreatedAt" timestamp with time zone NOT NULL,
    "ClickCount" bigint NOT NULL,
    CONSTRAINT "PK_FolderShareLinks" PRIMARY KEY ("Id")
);

CREATE INDEX "IX_FolderShareLinks_OwnerId_CreatedAt" ON "FolderShareLinks" ("OwnerId", "CreatedAt");

CREATE UNIQUE INDEX "IX_FolderShareLinks_OwnerId_DirectoryId" ON "FolderShareLinks" ("OwnerId", "DirectoryId");

CREATE UNIQUE INDEX "IX_FolderShareLinks_Token" ON "FolderShareLinks" ("Token");

INSERT INTO "__EFMigrationsHistory" ("MigrationId", "ProductVersion")
VALUES ('20260602215441_AddFolderShareLinks', '10.0.12');

COMMIT;

START TRANSACTION;
CREATE TABLE "DirectoryGrants" (
    "Id" uuid NOT NULL,
    "OwnerId" bigint NOT NULL,
    "RecipientId" bigint NOT NULL,
    "DirectoryId" uuid NOT NULL,
    "CreatedAt" timestamp with time zone NOT NULL,
    CONSTRAINT "PK_DirectoryGrants" PRIMARY KEY ("Id")
);

CREATE INDEX "IX_DirectoryGrants_DirectoryId" ON "DirectoryGrants" ("DirectoryId");

CREATE UNIQUE INDEX "IX_DirectoryGrants_OwnerId_DirectoryId_RecipientId" ON "DirectoryGrants" ("OwnerId", "DirectoryId", "RecipientId");

CREATE INDEX "IX_DirectoryGrants_RecipientId_CreatedAt" ON "DirectoryGrants" ("RecipientId", "CreatedAt");

INSERT INTO "__EFMigrationsHistory" ("MigrationId", "ProductVersion")
VALUES ('20260602220353_AddDirectoryGrants', '10.0.12');

COMMIT;

START TRANSACTION;
CREATE TABLE "DynamicFolders" (
    "Id" uuid NOT NULL,
    "OwnerId" bigint NOT NULL,
    "Name" text NOT NULL,
    "IsSystem" boolean NOT NULL,
    "SystemKey" text,
    "Criteria" jsonb NOT NULL,
    "IconKey" text,
    "CoverColor" text,
    "SortOrder" integer NOT NULL,
    "CreatedAt" timestamp with time zone NOT NULL,
    "UpdatedAt" timestamp with time zone NOT NULL,
    CONSTRAINT "PK_DynamicFolders" PRIMARY KEY ("Id")
);

CREATE UNIQUE INDEX "IX_DynamicFolders_OwnerId_Name" ON "DynamicFolders" ("OwnerId", "Name");

CREATE INDEX "IX_DynamicFolders_OwnerId_SortOrder" ON "DynamicFolders" ("OwnerId", "SortOrder");

INSERT INTO "__EFMigrationsHistory" ("MigrationId", "ProductVersion")
VALUES ('20260604054525_AddDynamicFolders', '10.0.12');

COMMIT;

START TRANSACTION;
ALTER TABLE "UploadedFiles" ADD "JpegViewFileId" uuid;

INSERT INTO "__EFMigrationsHistory" ("MigrationId", "ProductVersion")
VALUES ('20260604174525_AddJpegViewFileId', '10.0.12');

COMMIT;

START TRANSACTION;
ALTER TABLE "DynamicFolders" ADD "ViewMode" integer NOT NULL DEFAULT 0;

INSERT INTO "__EFMigrationsHistory" ("MigrationId", "ProductVersion")
VALUES ('20260604193705_AddDynamicFolderViewMode', '10.0.12');

COMMIT;

START TRANSACTION;
CREATE TABLE "AlbumShareLinks" (
    "Id" uuid NOT NULL,
    "OwnerId" bigint NOT NULL,
    "AlbumId" uuid NOT NULL,
    "Token" text NOT NULL,
    "Name" text NOT NULL,
    "CreatedAt" timestamp with time zone NOT NULL,
    "ClickCount" bigint NOT NULL,
    CONSTRAINT "PK_AlbumShareLinks" PRIMARY KEY ("Id")
);

CREATE UNIQUE INDEX "IX_AlbumShareLinks_OwnerId_AlbumId" ON "AlbumShareLinks" ("OwnerId", "AlbumId");

CREATE INDEX "IX_AlbumShareLinks_OwnerId_CreatedAt" ON "AlbumShareLinks" ("OwnerId", "CreatedAt");

CREATE UNIQUE INDEX "IX_AlbumShareLinks_Token" ON "AlbumShareLinks" ("Token");

INSERT INTO "__EFMigrationsHistory" ("MigrationId", "ProductVersion")
VALUES ('20260605120000_AddAlbumShareLinks', '10.0.12');

COMMIT;

START TRANSACTION;
CREATE TABLE "FileActivityEvents" (
    "Id" uuid NOT NULL,
    "OwnerId" bigint NOT NULL,
    "FileId" uuid NOT NULL,
    "EntryId" uuid,
    "ActorUserId" bigint NOT NULL,
    "Kind" character varying(64) NOT NULL,
    "Summary" character varying(512) NOT NULL,
    "DetailsJson" jsonb NOT NULL,
    "CreatedAt" timestamp with time zone NOT NULL,
    CONSTRAINT "PK_FileActivityEvents" PRIMARY KEY ("Id")
);

CREATE INDEX "IX_FileActivityEvents_OwnerId_CreatedAt" ON "FileActivityEvents" ("OwnerId", "CreatedAt");

CREATE INDEX "IX_FileActivityEvents_OwnerId_FileId_CreatedAt" ON "FileActivityEvents" ("OwnerId", "FileId", "CreatedAt");

INSERT INTO "__EFMigrationsHistory" ("MigrationId", "ProductVersion")
VALUES ('20260611221205_AddFileActivityEvents', '10.0.12');

COMMIT;

START TRANSACTION;
ALTER TABLE "FileMetadata" ADD "IsHdr" boolean;

INSERT INTO "__EFMigrationsHistory" ("MigrationId", "ProductVersion")
VALUES ('20260614020612_AddFileMetadataIsHdr', '10.0.12');

COMMIT;

START TRANSACTION;
ALTER TABLE "FileMetadata" ADD "AudioAlbum" text;

ALTER TABLE "FileMetadata" ADD "AudioArtist" text;

ALTER TABLE "FileMetadata" ADD "AudioTitle" text;

ALTER TABLE "FileMetadata" ADD "AudioTrackNumber" integer;

CREATE TABLE "MusicPlaylists" (
    "Id" uuid NOT NULL,
    "OwnerId" bigint NOT NULL,
    "Name" text NOT NULL,
    "Description" text,
    "CoverFileId" uuid,
    "CreatedAt" timestamp with time zone NOT NULL,
    "UpdatedAt" timestamp with time zone NOT NULL,
    CONSTRAINT "PK_MusicPlaylists" PRIMARY KEY ("Id")
);

CREATE TABLE "MusicPlaylistGrants" (
    "Id" uuid NOT NULL,
    "OwnerId" bigint NOT NULL,
    "RecipientId" bigint NOT NULL,
    "PlaylistId" uuid NOT NULL,
    "CreatedAt" timestamp with time zone NOT NULL,
    CONSTRAINT "PK_MusicPlaylistGrants" PRIMARY KEY ("Id")
);

CREATE TABLE "MusicPlaylistItems" (
    "Id" uuid NOT NULL,
    "PlaylistId" uuid NOT NULL,
    "FileId" uuid NOT NULL,
    "OwnerId" bigint NOT NULL,
    "Position" integer NOT NULL,
    "AddedAt" timestamp with time zone NOT NULL,
    CONSTRAINT "PK_MusicPlaylistItems" PRIMARY KEY ("Id")
);

CREATE TABLE "MusicPlaylistShareLinks" (
    "Id" uuid NOT NULL,
    "OwnerId" bigint NOT NULL,
    "PlaylistId" uuid NOT NULL,
    "Token" text NOT NULL,
    "Name" text NOT NULL,
    "CreatedAt" timestamp with time zone NOT NULL,
    "ClickCount" bigint NOT NULL,
    CONSTRAINT "PK_MusicPlaylistShareLinks" PRIMARY KEY ("Id")
);

CREATE UNIQUE INDEX "IX_MusicPlaylistGrants_OwnerId_PlaylistId_RecipientId" ON "MusicPlaylistGrants" ("OwnerId", "PlaylistId", "RecipientId");

CREATE INDEX "IX_MusicPlaylistGrants_PlaylistId" ON "MusicPlaylistGrants" ("PlaylistId");

CREATE INDEX "IX_MusicPlaylistGrants_RecipientId_CreatedAt" ON "MusicPlaylistGrants" ("RecipientId", "CreatedAt");

CREATE INDEX "IX_MusicPlaylistItems_FileId" ON "MusicPlaylistItems" ("FileId");

CREATE UNIQUE INDEX "IX_MusicPlaylistItems_PlaylistId_FileId" ON "MusicPlaylistItems" ("PlaylistId", "FileId");

CREATE INDEX "IX_MusicPlaylistItems_PlaylistId_Position" ON "MusicPlaylistItems" ("PlaylistId", "Position");

CREATE UNIQUE INDEX "IX_MusicPlaylists_OwnerId_Name" ON "MusicPlaylists" ("OwnerId", "Name");

CREATE INDEX "IX_MusicPlaylists_OwnerId_UpdatedAt" ON "MusicPlaylists" ("OwnerId", "UpdatedAt");

CREATE INDEX "IX_MusicPlaylistShareLinks_OwnerId_CreatedAt" ON "MusicPlaylistShareLinks" ("OwnerId", "CreatedAt");

CREATE UNIQUE INDEX "IX_MusicPlaylistShareLinks_OwnerId_PlaylistId" ON "MusicPlaylistShareLinks" ("OwnerId", "PlaylistId");

CREATE UNIQUE INDEX "IX_MusicPlaylistShareLinks_Token" ON "MusicPlaylistShareLinks" ("Token");

INSERT INTO "__EFMigrationsHistory" ("MigrationId", "ProductVersion")
VALUES ('20260617120000_AddMusicPlaylistsAndAudioMetadata', '10.0.12');

COMMIT;

START TRANSACTION;
CREATE EXTENSION IF NOT EXISTS pg_trgm;

CREATE TABLE "FileSearchAliases" (
    "OwnerId" bigint NOT NULL,
    "FileId" uuid NOT NULL,
    "Value" character varying(120) NOT NULL,
    "NormalizedValue" character varying(120) NOT NULL,
    "UpdatedAt" timestamp with time zone NOT NULL,
    CONSTRAINT "PK_FileSearchAliases" PRIMARY KEY ("OwnerId", "FileId"),
    CONSTRAINT "FK_FileSearchAliases_UploadedFiles_FileId" FOREIGN KEY ("FileId") REFERENCES "UploadedFiles" ("Id") ON DELETE CASCADE
);

CREATE TABLE "FileTags" (
    "OwnerId" bigint NOT NULL,
    "FileId" uuid NOT NULL,
    "NormalizedValue" character varying(50) NOT NULL,
    "Value" character varying(50) NOT NULL,
    "CreatedAt" timestamp with time zone NOT NULL,
    CONSTRAINT "PK_FileTags" PRIMARY KEY ("OwnerId", "FileId", "NormalizedValue"),
    CONSTRAINT "FK_FileTags_UploadedFiles_FileId" FOREIGN KEY ("FileId") REFERENCES "UploadedFiles" ("Id") ON DELETE CASCADE
);

CREATE INDEX "IX_FileSearchAliases_FileId" ON "FileSearchAliases" ("FileId");

CREATE INDEX "IX_FileSearchAliases_OwnerId_NormalizedValue" ON "FileSearchAliases" ("OwnerId", "NormalizedValue");

CREATE INDEX "IX_FileTags_FileId" ON "FileTags" ("FileId");

CREATE INDEX "IX_FileTags_OwnerId_NormalizedValue" ON "FileTags" ("OwnerId", "NormalizedValue");

CREATE INDEX "IX_FileSearchAliases_NormalizedValue_trgm" ON "FileSearchAliases" USING gin ("NormalizedValue" gin_trgm_ops);

CREATE INDEX "IX_FileTags_NormalizedValue_trgm" ON "FileTags" USING gin ("NormalizedValue" gin_trgm_ops);

COMMIT;

CREATE INDEX CONCURRENTLY IF NOT EXISTS "IX_CloudFileEntries_Name_trgm" ON "CloudFileEntries" USING gin ("Name" gin_trgm_ops);

CREATE INDEX CONCURRENTLY IF NOT EXISTS "IX_UploadedFiles_Filename_trgm" ON "UploadedFiles" USING gin ("Filename" gin_trgm_ops);

CREATE INDEX CONCURRENTLY IF NOT EXISTS "IX_CloudDirectories_Name_trgm" ON "CloudDirectories" USING gin ("Name" gin_trgm_ops);

CREATE INDEX CONCURRENTLY IF NOT EXISTS "IX_Albums_Name_trgm" ON "Albums" USING gin ("Name" gin_trgm_ops);

CREATE INDEX CONCURRENTLY IF NOT EXISTS "IX_Albums_Description_trgm" ON "Albums" USING gin ("Description" gin_trgm_ops);

CREATE INDEX CONCURRENTLY IF NOT EXISTS "IX_MusicPlaylists_Name_trgm" ON "MusicPlaylists" USING gin ("Name" gin_trgm_ops);

CREATE INDEX CONCURRENTLY IF NOT EXISTS "IX_MusicPlaylists_Description_trgm" ON "MusicPlaylists" USING gin ("Description" gin_trgm_ops);

CREATE INDEX CONCURRENTLY IF NOT EXISTS "IX_DynamicFolders_Name_trgm" ON "DynamicFolders" USING gin ("Name" gin_trgm_ops);

CREATE INDEX CONCURRENTLY IF NOT EXISTS "IX_FileMetadata_DocumentTitle_trgm" ON "FileMetadata" USING gin ("DocumentTitle" gin_trgm_ops);

CREATE INDEX CONCURRENTLY IF NOT EXISTS "IX_FileMetadata_DocumentAuthor_trgm" ON "FileMetadata" USING gin ("DocumentAuthor" gin_trgm_ops);

CREATE INDEX CONCURRENTLY IF NOT EXISTS "IX_FileMetadata_DocumentSubject_trgm" ON "FileMetadata" USING gin ("DocumentSubject" gin_trgm_ops);

CREATE INDEX CONCURRENTLY IF NOT EXISTS "IX_FileMetadata_AudioTitle_trgm" ON "FileMetadata" USING gin ("AudioTitle" gin_trgm_ops);

CREATE INDEX CONCURRENTLY IF NOT EXISTS "IX_FileMetadata_AudioArtist_trgm" ON "FileMetadata" USING gin ("AudioArtist" gin_trgm_ops);

CREATE INDEX CONCURRENTLY IF NOT EXISTS "IX_FileMetadata_AudioAlbum_trgm" ON "FileMetadata" USING gin ("AudioAlbum" gin_trgm_ops);

INSERT INTO "__EFMigrationsHistory" ("MigrationId", "ProductVersion")
VALUES ('20260906150936_AddFileSearchMetadata', '10.0.12');

START TRANSACTION;
ALTER TABLE "UploadedFiles" ADD "StorageProfileId" text;

UPDATE "UploadedFiles"
SET "StorageProfileId" = CASE
    WHEN "Type" = 1 THEN 'user-avatars-old-v1'
    ELSE 'cloud-files-old-v1'
END
WHERE "StorageProfileId" IS NULL OR "StorageProfileId" = '';

ALTER TABLE "UploadedFiles" ALTER COLUMN "StorageProfileId" TYPE text;
ALTER TABLE "UploadedFiles" ALTER COLUMN "StorageProfileId" SET NOT NULL;

INSERT INTO "__EFMigrationsHistory" ("MigrationId", "ProductVersion")
VALUES ('20260908123000_AddStorageProfileId', '10.0.12');

COMMIT;

START TRANSACTION;
CREATE TABLE "InboxState" (
    "Id" bigint GENERATED BY DEFAULT AS IDENTITY,
    "MessageId" uuid NOT NULL,
    "ConsumerId" uuid NOT NULL,
    "LockId" uuid NOT NULL,
    "RowVersion" bytea,
    "Received" timestamp with time zone NOT NULL,
    "ReceiveCount" integer NOT NULL,
    "ExpirationTime" timestamp with time zone,
    "Consumed" timestamp with time zone,
    "Delivered" timestamp with time zone,
    "LastSequenceNumber" bigint,
    CONSTRAINT "PK_InboxState" PRIMARY KEY ("Id"),
    CONSTRAINT "AK_InboxState_MessageId_ConsumerId" UNIQUE ("MessageId", "ConsumerId")
);

CREATE TABLE "OutboxState" (
    "OutboxId" uuid NOT NULL,
    "LockId" uuid NOT NULL,
    "RowVersion" bytea,
    "Created" timestamp with time zone NOT NULL,
    "Delivered" timestamp with time zone,
    "LastSequenceNumber" bigint,
    CONSTRAINT "PK_OutboxState" PRIMARY KEY ("OutboxId")
);

CREATE TABLE "UploadSessions" (
    "Id" uuid NOT NULL,
    "FileId" uuid NOT NULL,
    "OwnerId" bigint NOT NULL,
    "IdempotencyKey" character varying(128) NOT NULL,
    "FileName" character varying(512) NOT NULL,
    "DeclaredSize" bigint NOT NULL,
    "ContentType" character varying(255) NOT NULL,
    "Sha256" character varying(64) NOT NULL,
    "Status" integer NOT NULL,
    "StorageProfileId" text NOT NULL,
    "MultipartUploadId" text NOT NULL,
    "PartSize" bigint NOT NULL,
    "UploadTokenHash" character varying(64) NOT NULL,
    "ReservedBytes" bigint NOT NULL,
    "CreatedAt" timestamp with time zone NOT NULL,
    "UpdatedAt" timestamp with time zone NOT NULL,
    "LastActivityAt" timestamp with time zone NOT NULL,
    "ExpiresAt" timestamp with time zone NOT NULL,
    "CompletedEtag" text,
    "LegacyProcessingCompletedAt" timestamp with time zone,
    "ErrorCode" character varying(64),
    "ErrorMessage" character varying(1024),
    "ProcessingAttempts" integer NOT NULL,
    "CleanupPending" boolean NOT NULL,
    "ConcurrencyToken" uuid NOT NULL,
    CONSTRAINT "PK_UploadSessions" PRIMARY KEY ("Id")
);

CREATE TABLE "OutboxMessage" (
    "SequenceNumber" bigint GENERATED BY DEFAULT AS IDENTITY,
    "EnqueueTime" timestamp with time zone,
    "SentTime" timestamp with time zone NOT NULL,
    "Headers" text,
    "Properties" text,
    "InboxMessageId" uuid,
    "InboxConsumerId" uuid,
    "OutboxId" uuid,
    "MessageId" uuid NOT NULL,
    "ContentType" character varying(256) NOT NULL,
    "MessageType" text NOT NULL,
    "Body" text NOT NULL,
    "ConversationId" uuid,
    "CorrelationId" uuid,
    "InitiatorId" uuid,
    "RequestId" uuid,
    "SourceAddress" character varying(256),
    "DestinationAddress" character varying(256),
    "ResponseAddress" character varying(256),
    "FaultAddress" character varying(256),
    "ExpirationTime" timestamp with time zone,
    CONSTRAINT "PK_OutboxMessage" PRIMARY KEY ("SequenceNumber"),
    CONSTRAINT "FK_OutboxMessage_InboxState_InboxMessageId_InboxConsumerId" FOREIGN KEY ("InboxMessageId", "InboxConsumerId") REFERENCES "InboxState" ("MessageId", "ConsumerId"),
    CONSTRAINT "FK_OutboxMessage_OutboxState_OutboxId" FOREIGN KEY ("OutboxId") REFERENCES "OutboxState" ("OutboxId")
);

CREATE INDEX "IX_InboxState_Delivered" ON "InboxState" ("Delivered");

CREATE INDEX "IX_OutboxMessage_EnqueueTime" ON "OutboxMessage" ("EnqueueTime");

CREATE INDEX "IX_OutboxMessage_ExpirationTime" ON "OutboxMessage" ("ExpirationTime");

CREATE UNIQUE INDEX "IX_OutboxMessage_InboxMessageId_InboxConsumerId_SequenceNumber" ON "OutboxMessage" ("InboxMessageId", "InboxConsumerId", "SequenceNumber");

CREATE UNIQUE INDEX "IX_OutboxMessage_OutboxId_SequenceNumber" ON "OutboxMessage" ("OutboxId", "SequenceNumber");

CREATE INDEX "IX_OutboxState_Created" ON "OutboxState" ("Created");

CREATE UNIQUE INDEX "IX_UploadSessions_FileId" ON "UploadSessions" ("FileId");

CREATE UNIQUE INDEX "IX_UploadSessions_OwnerId_IdempotencyKey" ON "UploadSessions" ("OwnerId", "IdempotencyKey");

CREATE INDEX "IX_UploadSessions_Status_ExpiresAt" ON "UploadSessions" ("Status", "ExpiresAt");

INSERT INTO "__EFMigrationsHistory" ("MigrationId", "ProductVersion")
VALUES ('20260911045624_AddUploadSessionsAndOutbox', '10.0.12');

COMMIT;

START TRANSACTION;
CREATE TABLE "UploadSessionParts" (
    "SessionId" uuid NOT NULL,
    "PartNumber" integer NOT NULL,
    "Size" bigint NOT NULL,
    "Etag" character varying(1024) NOT NULL,
    "UpdatedAt" timestamp with time zone NOT NULL,
    CONSTRAINT "PK_UploadSessionParts" PRIMARY KEY ("SessionId", "PartNumber"),
    CONSTRAINT "FK_UploadSessionParts_UploadSessions_SessionId" FOREIGN KEY ("SessionId") REFERENCES "UploadSessions" ("Id") ON DELETE CASCADE
);

CREATE INDEX "IX_UploadSessionParts_SessionId_UpdatedAt" ON "UploadSessionParts" ("SessionId", "UpdatedAt");

INSERT INTO "__EFMigrationsHistory" ("MigrationId", "ProductVersion")
VALUES ('20260913233127_PersistUploadSessionParts', '10.0.12');

COMMIT;

START TRANSACTION;
LOCK TABLE "CloudDirectories" IN SHARE ROW EXCLUSIVE MODE;

DO $$
DECLARE
    duplicate_roots text;
    duplicate_systems text;
BEGIN
    SELECT string_agg(format('OwnerId=%s, Name=%L, ids=%s', "OwnerId", "Name", directory_ids), '; ')
    INTO duplicate_roots
    FROM (
        SELECT "OwnerId", "Name", array_agg("Id" ORDER BY "Id") AS directory_ids
        FROM "CloudDirectories"
        WHERE "ParentId" IS NULL
        GROUP BY "OwnerId", "Name"
        HAVING count(*) > 1
        ORDER BY "OwnerId", "Name"
        LIMIT 20
    ) duplicates;

    SELECT string_agg(format('OwnerId=%s, SystemKind=%s, ids=%s', "OwnerId", "SystemKind", directory_ids), '; ')
    INTO duplicate_systems
    FROM (
        SELECT "OwnerId", "SystemKind", array_agg("Id" ORDER BY "Id") AS directory_ids
        FROM "CloudDirectories"
        WHERE "SystemKind" <> 0
        GROUP BY "OwnerId", "SystemKind"
        HAVING count(*) > 1
        ORDER BY "OwnerId", "SystemKind"
        LIMIT 20
    ) duplicates;

    IF duplicate_roots IS NOT NULL OR duplicate_systems IS NOT NULL THEN
        RAISE EXCEPTION 'F16: обнаружены дубли папок. Корневые=[%]; Системные=[%]. Разрешите дубли перед миграцией (показано до 20 групп каждого типа).',
            coalesce(duplicate_roots, ''), coalesce(duplicate_systems, '');
    END IF;
END $$;

DROP INDEX "IX_CloudDirectories_OwnerId_SystemKind";

CREATE UNIQUE INDEX "IX_CloudDirectories_OwnerId_SystemKind" ON "CloudDirectories" ("OwnerId", "SystemKind") WHERE "SystemKind" <> 0;

CREATE UNIQUE INDEX "IX_CloudDirectories_OwnerId_Name" ON "CloudDirectories" ("OwnerId", "Name") WHERE "ParentId" IS NULL;

INSERT INTO "__EFMigrationsHistory" ("MigrationId", "ProductVersion")
VALUES ('20261002020415_EnforceUniqueCloudDirectories', '10.0.12');

COMMIT;

START TRANSACTION;
CREATE TABLE "FilePlaceholders" (
    "FileId" uuid NOT NULL,
    "SourceFilePreviewId" uuid NOT NULL,
    "Colors" text[] NOT NULL,
    "AspectRatio" real NOT NULL,
    CONSTRAINT "PK_FilePlaceholders" PRIMARY KEY ("FileId"),
    CONSTRAINT "CK_FilePlaceholders_ColorCount" CHECK (cardinality("Colors") = 9),
    CONSTRAINT "FK_FilePlaceholders_FilePreviews_SourceFilePreviewId" FOREIGN KEY ("SourceFilePreviewId") REFERENCES "FilePreviews" ("Id") ON DELETE CASCADE,
    CONSTRAINT "FK_FilePlaceholders_UploadedFiles_FileId" FOREIGN KEY ("FileId") REFERENCES "UploadedFiles" ("Id") ON DELETE CASCADE
);

CREATE INDEX "IX_FilePlaceholders_SourceFilePreviewId" ON "FilePlaceholders" ("SourceFilePreviewId");

INSERT INTO "__EFMigrationsHistory" ("MigrationId", "ProductVersion")
VALUES ('20261002233104_AddFilePlaceholders', '10.0.12');

COMMIT;

START TRANSACTION;
CREATE TABLE "StorageCutovers" (
    "MigrationId" text NOT NULL,
    "State" text NOT NULL,
    "SourceServiceUrl" text NOT NULL,
    "SourceBucketName" text NOT NULL,
    "ProfileIdsJson" text NOT NULL,
    "TargetServiceUrl" text NOT NULL,
    "TargetBucketName" text NOT NULL,
    "TargetConnectionHash" text NOT NULL,
    "TargetRegion" text NOT NULL,
    "TargetForcePathStyle" boolean NOT NULL,
    "TargetIsR2" boolean NOT NULL,
    "CreatedAt" timestamp with time zone NOT NULL,
    CONSTRAINT "PK_StorageCutovers" PRIMARY KEY ("MigrationId")
);

CREATE UNIQUE INDEX "IX_StorageCutovers_SourceServiceUrl_SourceBucketName" ON "StorageCutovers" ("SourceServiceUrl", "SourceBucketName");

INSERT INTO "__EFMigrationsHistory" ("MigrationId", "ProductVersion")
VALUES ('20261003121314_StorageCutoverBarrier', '10.0.12');

COMMIT;

START TRANSACTION;
CREATE TABLE "StorageWriteActivities" (
    "Id" text NOT NULL,
    "ProfileIdsJson" text NOT NULL,
    "FileId" uuid,
    CONSTRAINT "PK_StorageWriteActivities" PRIMARY KEY ("Id")
);

INSERT INTO "__EFMigrationsHistory" ("MigrationId", "ProductVersion")
VALUES ('20261003125527_StorageWriteActivities', '10.0.12');

COMMIT;

START TRANSACTION;
LOCK TABLE "UploadedFiles", "CloudFileEntries" IN SHARE ROW EXCLUSIVE MODE;

DELETE FROM "CloudFileEntries" AS entry
WHERE NOT EXISTS (
    SELECT 1 FROM "UploadedFiles" AS original WHERE original."Id" = entry."FileId"
);

CREATE INDEX "IX_CloudFileEntries_FileId" ON "CloudFileEntries" ("FileId");

ALTER TABLE "CloudFileEntries" ADD CONSTRAINT "FK_CloudFileEntries_UploadedFiles_FileId" FOREIGN KEY ("FileId") REFERENCES "UploadedFiles" ("Id") ON DELETE RESTRICT;

INSERT INTO "__EFMigrationsHistory" ("MigrationId", "ProductVersion")
VALUES ('20261008052536_EnforceCloudFileOriginalIntegrity', '10.0.12');

COMMIT;

START TRANSACTION;
CREATE SCHEMA IF NOT EXISTS files_quartz;
CREATE TABLE IF NOT EXISTS files_quartz.qrtz_job_details
  (
    sched_name TEXT NOT NULL,
    job_name TEXT NOT NULL,
    job_group TEXT NOT NULL,
    description TEXT NULL,
    job_class_name TEXT NOT NULL,
    is_durable BOOL NOT NULL,
    is_nonconcurrent BOOL NOT NULL,
    is_update_data BOOL NOT NULL,
    requests_recovery BOOL NOT NULL,
    job_data BYTEA NULL,
    PRIMARY KEY (sched_name, job_name, job_group)
);

CREATE TABLE IF NOT EXISTS files_quartz.qrtz_triggers
  (
    sched_name TEXT NOT NULL,
    trigger_name TEXT NOT NULL,
    trigger_group TEXT NOT NULL,
    job_name TEXT NOT NULL,
    job_group TEXT NOT NULL,
    description TEXT NULL,
    next_fire_time BIGINT NULL,
    prev_fire_time BIGINT NULL,
    priority INTEGER NULL,
    trigger_state TEXT NOT NULL,
    trigger_type TEXT NOT NULL,
    start_time BIGINT NOT NULL,
    end_time BIGINT NULL,
    calendar_name TEXT NULL,
    misfire_instr SMALLINT NULL,
    job_data BYTEA NULL,
    PRIMARY KEY (sched_name, trigger_name, trigger_group),
    FOREIGN KEY (sched_name, job_name, job_group)
      REFERENCES files_quartz.qrtz_job_details (sched_name, job_name, job_group)
);

CREATE TABLE IF NOT EXISTS files_quartz.qrtz_simple_triggers
  (
    sched_name TEXT NOT NULL,
    trigger_name TEXT NOT NULL,
    trigger_group TEXT NOT NULL,
    repeat_count BIGINT NOT NULL,
    repeat_interval BIGINT NOT NULL,
    times_triggered BIGINT NOT NULL,
    PRIMARY KEY (sched_name, trigger_name, trigger_group),
    FOREIGN KEY (sched_name, trigger_name, trigger_group)
      REFERENCES files_quartz.qrtz_triggers (sched_name, trigger_name, trigger_group)
      ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS files_quartz.qrtz_simprop_triggers
  (
    sched_name TEXT NOT NULL,
    trigger_name TEXT NOT NULL,
    trigger_group TEXT NOT NULL,
    str_prop_1 TEXT NULL,
    str_prop_2 TEXT NULL,
    str_prop_3 TEXT NULL,
    int_prop_1 INTEGER NULL,
    int_prop_2 INTEGER NULL,
    long_prop_1 BIGINT NULL,
    long_prop_2 BIGINT NULL,
    dec_prop_1 NUMERIC NULL,
    dec_prop_2 NUMERIC NULL,
    bool_prop_1 BOOL NULL,
    bool_prop_2 BOOL NULL,
    time_zone_id TEXT NULL,
    PRIMARY KEY (sched_name, trigger_name, trigger_group),
    FOREIGN KEY (sched_name, trigger_name, trigger_group)
      REFERENCES files_quartz.qrtz_triggers (sched_name, trigger_name, trigger_group)
      ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS files_quartz.qrtz_cron_triggers
  (
    sched_name TEXT NOT NULL,
    trigger_name TEXT NOT NULL,
    trigger_group TEXT NOT NULL,
    cron_expression TEXT NOT NULL,
    time_zone_id TEXT,
    PRIMARY KEY (sched_name, trigger_name, trigger_group),
    FOREIGN KEY (sched_name, trigger_name, trigger_group)
      REFERENCES files_quartz.qrtz_triggers (sched_name, trigger_name, trigger_group)
      ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS files_quartz.qrtz_blob_triggers
  (
    sched_name TEXT NOT NULL,
    trigger_name TEXT NOT NULL,
    trigger_group TEXT NOT NULL,
    blob_data BYTEA NULL,
    PRIMARY KEY (sched_name, trigger_name, trigger_group),
    FOREIGN KEY (sched_name, trigger_name, trigger_group)
      REFERENCES files_quartz.qrtz_triggers (sched_name, trigger_name, trigger_group)
      ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS files_quartz.qrtz_calendars
  (
    sched_name TEXT NOT NULL,
    calendar_name TEXT NOT NULL,
    calendar BYTEA NOT NULL,
    PRIMARY KEY (sched_name, calendar_name)
);

CREATE TABLE IF NOT EXISTS files_quartz.qrtz_paused_trigger_grps
  (
    sched_name TEXT NOT NULL,
    trigger_group TEXT NOT NULL,
    PRIMARY KEY (sched_name, trigger_group)
);

CREATE TABLE IF NOT EXISTS files_quartz.qrtz_fired_triggers
  (
    sched_name TEXT NOT NULL,
    entry_id TEXT NOT NULL,
    trigger_name TEXT NOT NULL,
    trigger_group TEXT NOT NULL,
    instance_name TEXT NOT NULL,
    fired_time BIGINT NOT NULL,
    sched_time BIGINT NOT NULL,
    priority INTEGER NOT NULL,
    state TEXT NOT NULL,
    job_name TEXT NULL,
    job_group TEXT NULL,
    is_nonconcurrent BOOL NOT NULL,
    requests_recovery BOOL NULL,
    PRIMARY KEY (sched_name, entry_id)
);

CREATE TABLE IF NOT EXISTS files_quartz.qrtz_scheduler_state
  (
    sched_name TEXT NOT NULL,
    instance_name TEXT NOT NULL,
    last_checkin_time BIGINT NOT NULL,
    checkin_interval BIGINT NOT NULL,
    PRIMARY KEY (sched_name, instance_name)
);

CREATE TABLE IF NOT EXISTS files_quartz.qrtz_locks
  (
    sched_name TEXT NOT NULL,
    lock_name TEXT NOT NULL,
    PRIMARY KEY (sched_name, lock_name)
);

CREATE INDEX IF NOT EXISTS idx_qrtz_j_req_recovery ON files_quartz.qrtz_job_details (requests_recovery);
CREATE INDEX IF NOT EXISTS idx_qrtz_t_next_fire_time ON files_quartz.qrtz_triggers (next_fire_time);
CREATE INDEX IF NOT EXISTS idx_qrtz_t_state ON files_quartz.qrtz_triggers (trigger_state);
CREATE INDEX IF NOT EXISTS idx_qrtz_t_nft_st ON files_quartz.qrtz_triggers (next_fire_time, trigger_state);
CREATE INDEX IF NOT EXISTS idx_qrtz_ft_trig_name ON files_quartz.qrtz_fired_triggers (trigger_name);
CREATE INDEX IF NOT EXISTS idx_qrtz_ft_trig_group ON files_quartz.qrtz_fired_triggers (trigger_group);
CREATE INDEX IF NOT EXISTS idx_qrtz_ft_trig_nm_gp ON files_quartz.qrtz_fired_triggers (sched_name, trigger_name, trigger_group);
CREATE INDEX IF NOT EXISTS idx_qrtz_ft_trig_inst_name ON files_quartz.qrtz_fired_triggers (instance_name);
CREATE INDEX IF NOT EXISTS idx_qrtz_ft_job_name ON files_quartz.qrtz_fired_triggers (job_name);
CREATE INDEX IF NOT EXISTS idx_qrtz_ft_job_group ON files_quartz.qrtz_fired_triggers (job_group);
CREATE INDEX IF NOT EXISTS idx_qrtz_ft_job_req_recovery ON files_quartz.qrtz_fired_triggers (requests_recovery);

INSERT INTO "__EFMigrationsHistory" ("MigrationId", "ProductVersion")
VALUES ('20261009000000_AddUploadScheduler', '10.0.12');

COMMIT;

START TRANSACTION;
ALTER TABLE "UploadSessions" ADD "FileType" integer NOT NULL DEFAULT 2;

UPDATE "UploadSessions" AS session
SET "FileType" = file."Type"
FROM "UploadedFiles" AS file
WHERE session."FileId" = file."Id"
  AND file."Type" IN (1, 2);

INSERT INTO "__EFMigrationsHistory" ("MigrationId", "ProductVersion")
VALUES ('20261012213842_AddUploadSessionFileType', '10.0.12');

COMMIT;

START TRANSACTION;
ALTER TABLE "CloudDirectories" ADD "EffectiveHideFromGallery" boolean NOT NULL DEFAULT FALSE;

ALTER TABLE "CloudDirectories" ADD "EffectiveHideFromSearch" boolean NOT NULL DEFAULT FALSE;

ALTER TABLE "CloudDirectories" ADD "HideFromGallery" boolean NOT NULL DEFAULT FALSE;

ALTER TABLE "CloudDirectories" ADD "HideFromSearch" boolean NOT NULL DEFAULT FALSE;

ALTER TABLE "CloudDirectories" ADD "InheritVisibility" boolean NOT NULL DEFAULT TRUE;

INSERT INTO "__EFMigrationsHistory" ("MigrationId", "ProductVersion")
VALUES ('20261012223000_AddCloudDirectoryVisibility', '10.0.12');

COMMIT;

START TRANSACTION;
CREATE TABLE "UserTags" (
    "Id" uuid NOT NULL,
    "OwnerId" bigint NOT NULL,
    "Name" character varying(50) NOT NULL,
    "NormalizedName" character varying(50) NOT NULL,
    "Color" character varying(7) NOT NULL,
    CONSTRAINT "PK_UserTags" PRIMARY KEY ("Id")
);

CREATE UNIQUE INDEX "IX_UserTags_OwnerId_NormalizedName" ON "UserTags" ("OwnerId", "NormalizedName");

INSERT INTO "UserTags" ("Id", "OwnerId", "Name", "NormalizedName", "Color")
SELECT gen_random_uuid(), "OwnerId", min("Value" COLLATE "C"), "NormalizedValue", '#6750A4'
FROM "FileTags"
GROUP BY "OwnerId", "NormalizedValue";

INSERT INTO "__EFMigrationsHistory" ("MigrationId", "ProductVersion")
VALUES ('20261025201354_AddUserTags', '10.0.12');

COMMIT;

START TRANSACTION;
ALTER TABLE "CloudDirectories" ADD "SizeVersion" bigint NOT NULL DEFAULT 0;

ALTER TABLE "CloudDirectories" ADD "SubtreeSizeBytes" bigint;

INSERT INTO "__EFMigrationsHistory" ("MigrationId", "ProductVersion")
VALUES ('20261028152540_AddCloudDirectorySizeCache', '10.0.12');

COMMIT;

START TRANSACTION;
CREATE TABLE "VideoTranscodeLeases" (
    "Id" integer NOT NULL,
    "OwnerInstanceId" character varying(128) NOT NULL,
    "Generation" bigint NOT NULL,
    "ExpiresAt" timestamp with time zone NOT NULL,
    CONSTRAINT "PK_VideoTranscodeLeases" PRIMARY KEY ("Id"),
    CONSTRAINT "CK_VideoTranscodeLeases_SingletonId" CHECK ("Id" = 1)
);

CREATE TABLE "VideoTranscodeStates" (
    "FileId" uuid NOT NULL,
    "Status" integer NOT NULL,
    "Attempts" integer NOT NULL,
    "SkippedHeights" integer[] NOT NULL,
    "LastError" character varying(2048),
    "PendingVariantFileId" uuid,
    "PendingProfileId" character varying(128),
    "UpdatedAt" timestamp with time zone NOT NULL,
    CONSTRAINT "PK_VideoTranscodeStates" PRIMARY KEY ("FileId")
);

CREATE TABLE "VideoVariants" (
    "Id" uuid NOT NULL,
    "OriginalFileId" uuid NOT NULL,
    "VariantFileId" uuid NOT NULL,
    "Height" integer NOT NULL,
    "Width" integer NOT NULL,
    "ActualHeight" integer NOT NULL,
    "CreatedAt" timestamp with time zone NOT NULL,
    CONSTRAINT "PK_VideoVariants" PRIMARY KEY ("Id")
);

CREATE INDEX "IX_VideoTranscodeStates_Status_UpdatedAt" ON "VideoTranscodeStates" ("Status", "UpdatedAt");

CREATE UNIQUE INDEX "IX_VideoVariants_OriginalFileId_Height" ON "VideoVariants" ("OriginalFileId", "Height");

CREATE INDEX "IX_VideoVariants_VariantFileId" ON "VideoVariants" ("VariantFileId");

INSERT INTO "__EFMigrationsHistory" ("MigrationId", "ProductVersion")
VALUES ('20261029231625_AddVideoVariantsAndTranscodeState', '10.0.12');

COMMIT;

START TRANSACTION;
ALTER TABLE "CloudDirectories" ADD "IconColor" character varying(7);

ALTER TABLE "CloudDirectories" ADD "IconKey" character varying(64);

INSERT INTO "__EFMigrationsHistory" ("MigrationId", "ProductVersion")
VALUES ('20261114204137_AddCloudDirectoryAppearance', '10.0.12');

COMMIT;

START TRANSACTION;
ALTER TABLE "ShareLinks" ADD "ExpiresAt" timestamp with time zone;

ALTER TABLE "MusicPlaylistShareLinks" ADD "ExpiresAt" timestamp with time zone;

ALTER TABLE "FolderShareLinks" ADD "ExpiresAt" timestamp with time zone;

ALTER TABLE "AlbumShareLinks" ADD "ExpiresAt" timestamp with time zone;

INSERT INTO "__EFMigrationsHistory" ("MigrationId", "ProductVersion")
VALUES ('20261119040442_AddShareLinkExpiry', '10.0.12');

COMMIT;

START TRANSACTION;
CREATE TABLE "FileRatings" (
    "OwnerId" bigint NOT NULL,
    "FileId" uuid NOT NULL,
    "Value" integer NOT NULL,
    CONSTRAINT "PK_FileRatings" PRIMARY KEY ("OwnerId", "FileId"),
    CONSTRAINT "CK_FileRatings_Value" CHECK ("Value" >= 1 AND "Value" <= 5),
    CONSTRAINT "FK_FileRatings_UploadedFiles_FileId" FOREIGN KEY ("FileId") REFERENCES "UploadedFiles" ("Id") ON DELETE CASCADE
);

CREATE INDEX "IX_FileRatings_FileId" ON "FileRatings" ("FileId");

CREATE INDEX "IX_FileRatings_OwnerId_Value_FileId" ON "FileRatings" ("OwnerId", "Value", "FileId");

INSERT INTO "__EFMigrationsHistory" ("MigrationId", "ProductVersion")
VALUES ('20261203110010_AddFileRatings', '10.0.12');

COMMIT;

