-- Only for an empty disposable database. This is not a migration.
CREATE TABLE "Users" ("Id" bigint PRIMARY KEY, "Username" text NOT NULL, "IsDraft" boolean NOT NULL);
CREATE TABLE "UserContacts" ("UserId" bigint REFERENCES "Users", "Email" text NOT NULL);
INSERT INTO "Users" VALUES (1, 'Alice', false), (2, 'Bob', true), (3, 'Owner', true);
INSERT INTO "UserContacts" VALUES (1, 'Alice@example.test'), (2, 'Bob@example.test');
