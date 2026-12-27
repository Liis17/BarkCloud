"""Loopback AMQP fixture for the disposable Identity database, including publisher confirms."""

import json
import socket
import struct
import time
import uuid


def broker():
    listener = socket.socket()
    listener.bind(("127.0.0.1", 0))
    listener.settimeout(12)
    return listener


def frame(kind, channel, payload):
    return struct.pack(">BHI", kind, channel, len(payload)) + payload + b"\xce"


def method(channel, group, number, args=b""):
    return frame(1, channel, struct.pack(">HH", group, number) + args)


def read(stream):
    while True:
        kind, channel, size = struct.unpack(">BHI", stream.read(7))
        body = stream.read(size)
        assert stream.read(1) == b"\xce"
        if kind != 8:
            return kind, channel, body


def handshake(conn, stream):
    assert stream.read(8) == b"AMQP\0\0\x09\x01"
    conn.sendall(method(0, 10, 10, b"\x00\x09" + bytes(4) + b"\x00\x00\x00\x05PLAIN\x00\x00\x00\x05en_US"))
    assert read(stream)[2][:4] == struct.pack(">HH", 10, 11)
    conn.sendall(method(0, 10, 30, struct.pack(">HIH", 256, 131072, 60)))
    assert read(stream) == (1, 0, struct.pack(">HHHIH", 10, 31, 256, 131072, 60))
    assert read(stream)[2][:4] == struct.pack(">HH", 10, 40)
    conn.sendall(method(0, 10, 41, b"\0"))
    while True:
        kind, channel, args = read(stream)
        assert kind == 1
        group, number = struct.unpack(">HH", args[:4])
        assert (group, number) in {
            (20, 10),
            (85, 10),
            (40, 10),
            (50, 10),
            (40, 30),
            (50, 20),
            (60, 10),
            (60, 20),
        }
        conn.sendall(method(channel, group, number + 1))
        if group == 60 and number == 20:
            assert b"user-deleted-identity" in args
            break


def receive(stream):
    kind, channel, publish = read(stream)
    assert (kind, channel) == (1, 1) and publish[:4] == struct.pack(">HH", 60, 40)
    assert b"BarkCloud.Shared.Queue.Notifications:EmailNotification" in publish
    kind, channel, header = read(stream)
    assert (kind, channel) == (2, 1) and b"application/vnd.masstransit+json" in header
    size = struct.unpack(">Q", header[4:12])[0]
    body = bytearray()
    while len(body) < size:
        kind, channel, data = read(stream)
        assert (kind, channel) == (3, 1)
        body.extend(data)
    return json.loads(body)


def check_outbox(mailbox, sql, db):
    assert db.startswith("identity_test_")
    key = str(uuid.uuid4())
    sql(
        db,
        f"""
        ALTER TABLE "PendingNotifications" ADD COLUMN IF NOT EXISTS "LockToken" uuid,
            ADD COLUMN IF NOT EXISTS "LockedUntil" timestamptz;
        UPDATE "PendingNotifications" SET "NextAttemptAt"=now()+interval '1 hour';
        INSERT INTO "PendingNotifications" ("Id","UserId","Type","Title","PayloadJson","CreatedAt","NextAttemptAt","Attempts")
        VALUES ('{key}',1,4,'reset','{{"confirmation_code":"000111","ip":"127.0.0.1"}}',now(),now(),0),
          (gen_random_uuid(),1,4,'expired','{{}}',now()-interval '25 hours',now(),0);
        CREATE TABLE IF NOT EXISTS "ConfirmationCodes" ("OwnerId" bigint);
        INSERT INTO "RefreshTokens" ("UserId","DeviceId","Value","CreatedAt","ExpiresAt")
            VALUES (77001,'red','a',now(),now()+interval '1 day'),(77001,'red','b',now(),now()+interval '1 day');
        INSERT INTO "UserPasswords" ("UserId","SecurityStateVersion","PasswordHash","ChangedAt") VALUES (77001,1,'fixture',now());
    """,
    )
    highest = int(sql(db, 'SELECT max("Id") FROM "RefreshTokens" WHERE "UserId"=77001'))

    def eventually(stmt):
        until = time.monotonic() + 7
        while sql(db, stmt) != "t":
            if time.monotonic() > until:
                raise AssertionError(stmt)
            time.sleep(0.05)

    mailbox.listen()
    with mailbox.accept()[0] as conn, conn.makefile("rb") as stream:
        conn.settimeout(15)
        handshake(conn, stream)
        sent = receive(stream)
        assert sent["messageId"] == key
        assert "urn:message:BarkCloud.Shared.Queue.Notifications:EmailNotification" in sent["messageType"]
        message = sent["message"]
        assert message["serviceId"] == 1 and message["type"] == 4 and message["ownerId"] == 1
        assert message["address"] == "fixture@example.invalid"
        assert (
            message["payload"]["confirmation_code"] == "000111"
            and message["payload"]["username"] == "fixture"
        )
        assert (
            sql(db, f"""SELECT "LockToken" IS NOT NULL FROM "PendingNotifications" WHERE "Id"='{key}'""")
            == "t"
        )
        conn.sendall(method(1, 60, 120, struct.pack(">QB", 1, 0)))
        eventually(f"""SELECT "Attempts"=1 AND "LockToken" IS NULL AND "NextAttemptAt">now()+interval '15 seconds'
            FROM "PendingNotifications" WHERE "Id"='{key}'""")
        sql(db, f"""UPDATE "PendingNotifications" SET "NextAttemptAt"=now() WHERE "Id"='{key}'""")
        assert receive(stream)["messageId"] == key
        conn.sendall(method(1, 60, 80, struct.pack(">QB", 2, 0)))
        eventually("""SELECT count(*)=0 FROM "PendingNotifications" WHERE "Title" IN ('reset','expired')""")
        deleted = json.dumps(
            {
                "messageType": ["urn:message:BarkCloud.Shared.Queue.Users:UserDeleted"],
                "message": {"userId": 77001},
            }
        ).encode()
        for tag in (1, 2):
            conn.sendall(
                method(2, 60, 60, b"\0" + struct.pack(">Q", tag) + bytes(3))
                + frame(2, 2, struct.pack(">HHQH", 60, 0, len(deleted), 0))
                + frame(3, 2, deleted)
            )
            assert read(stream) == (1, 2, struct.pack(">HHQB", 60, 80, tag, 0))
            assert sql(db, 'SELECT count(*) FROM "UserPasswords" WHERE "UserId"=77001') == "0"
            assert sql(db, 'SELECT count(*) FROM "RefreshTokens" WHERE "UserId"=77001') == "0"
            assert sql(db, 'SELECT "MaxSessionId" FROM "RevokedSessions" WHERE "UserId"=77001') == str(
                highest
            )
    print("Identity AMQP outbox and UserDeleted passed")
