-- Only for an empty disposable database. This is not a migration.
CREATE TABLE "Users" ("Id" bigint PRIMARY KEY, "Username" text NOT NULL, "IsDraft" boolean NOT NULL);
CREATE TABLE "UserContacts" ("UserId" bigint REFERENCES "Users", "Email" text NOT NULL);
INSERT INTO "Users" VALUES (1, 'Alice', false), (2, 'Bob', true), (3, 'Owner', true);
INSERT INTO "UserContacts" VALUES (1, 'Alice@example.test'), (2, 'Bob@example.test');
ALTER TABLE "Users"
    ADD "FirstName" text DEFAULT 'Test',
    ADD "LastName" text DEFAULT 'Person',
    ADD "RegistrationDate" timestamptz DEFAULT '2024-01-01 00:00:00+00',
    ADD "ProfilePicture" text DEFAULT 'avatar',
    ADD "ProfilePicturePreviewUrl" text DEFAULT 'preview',
    ADD "StorageLimitGb" integer DEFAULT 25,
    ADD "Bio" text DEFAULT 'private bio';
CREATE TABLE "UserPrivacies" (
    "UserId" bigint UNIQUE REFERENCES "Users",
    "ProfileVisibility" integer NOT NULL,
    "EmailVisibility" integer NOT NULL,
    "LastSeenVisibility" integer NOT NULL,
    "SearchableByUsername" boolean NOT NULL
);
