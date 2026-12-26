"""Run against a disposable PostgreSQL cluster on Windows and the WSL1 binary."""

import contextlib
from concurrent.futures import ThreadPoolExecutor
import os
import secrets
import subprocess as sp
import sys
import tempfile
import time
from threading import Barrier, Event
from pathlib import Path

import grpc

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "BarkCloud.Files.Rattle/tests"))
from common import Signer, load  # noqa: E402

proto, binary = sys.argv[1:]
pg = Path(os.environ["PG_BIN"])
contracts = load(proto)
db = "identity_test_contract"


def call(method, token, status=None, since=None, extra=(), **kwargs):
    api = (
        "session_revocation.SessionRevocationApi"
        if method == "GetRevokedSessions"
        else "identity.IdentityApi"
    )
    path, request, response = contracts.method("barkcloud." + api, method)
    body = request(**kwargs)
    if since is not None:
        body.changed_since.seconds = since
    metadata = [("x-auth-token", token)] if token else []
    metadata.extend(extra)
    try:
        result = channel.unary_unary(path, response_deserializer=response.FromString)(
            body.SerializeToString(), metadata=metadata, timeout=5
        )
    except grpc.RpcError as error:
        assert error.code().name == status, (method, error)
        return dict(error.initial_metadata() + error.trailing_metadata())
    assert status is None, (method, status)
    return result


def run(tool, *args):
    if tool != "psql":
        return sp.run([pg / (tool + ".exe"), *args], check=True, stdout=sp.DEVNULL)
    return sp.check_output([pg / (tool + ".exe"), *args], text=True, encoding="utf8", errors="replace")


def sql(db, stmt):
    return run(
        "psql",
        "-X",
        "-A",
        "-t",
        "-v",
        "ON_ERROR_STOP=1",
        "-h",
        "127.0.0.1",
        "-p",
        "55836",
        "-U",
        "identity_test",
        "-d",
        db,
        "-c",
        stmt,
    ).strip()


with tempfile.TemporaryDirectory() as td, contextlib.ExitStack() as stack:
    d = Path(td) / "data"
    signer = Signer(td)
    pw = secrets.token_hex(16)
    f = Path(td) / "pw"
    f.write_text(pw)
    run(
        "initdb",
        "-D",
        d,
        "--locale=C",
        "-E",
        "UTF8",
        "-U",
        "identity_test",
        "-A",
        "scram-sha-256",
        "--pwfile",
        f,
    )
    run("pg_ctl", "-D", d, "-o", "-h 127.0.0.1 -p 55836", "-l", Path(td) / "log", "-w", "start")
    stack.callback(run, "pg_ctl", "-D", d, "-w", "stop")
    os.environ["PGPASSWORD"] = pw

    sql("postgres", "CREATE DATABASE identity_test_contract")
    sql(
        db,
        """
    CREATE TABLE "RevokedSessions" ("UserId" bigint, "DeviceId" text, "RevokedAt" timestamptz,
        "ExpiresAt" timestamptz, "MaxSessionId" bigint);
    INSERT INTO "RevokedSessions" VALUES
    (1,'old',to_timestamp(1700000000),now()+interval '1 day',NULL),
    (1,'sid',to_timestamp(1700000001),now()+interval '1 day',12),
    (1,'zero',to_timestamp(1700000002),now()+interval '1 day',0),
    (1,'expired',now(),now()-interval '1 day',99);
    CREATE TABLE "AuthUserProperties" ("UserId" bigint, "OtpEnabled" boolean, "EmailOtpEnabled" boolean);
    INSERT INTO "AuthUserProperties" VALUES (1,true,false),(2,false,true);
    CREATE TABLE "WebAuthnCredentials" ("UserId" bigint, "Id" bigint, "Name" text, "CreatedAt" timestamptz, "LastUsedAt" timestamptz);
    INSERT INTO "WebAuthnCredentials" VALUES
    (1,21,'first',to_timestamp(1700000000),now()),(2,22,'private',now(),NULL),(1,23,'next',now(),NULL);
    """,
    )
    sql(
        db,
        """
    CREATE TABLE "RefreshTokens" ("Id" bigint, "UserId" bigint,"DeviceId" text,"CreatedAt" timestamptz,"ExpiresAt" timestamptz);
    INSERT INTO "RefreshTokens" VALUES
    (50,1,'desk',now(),now()),(51,1,'desk',now(),now()),(52,2,'desk',now(),now()),(53,1,'fail',now(),now());
    ALTER TABLE "RevokedSessions" ADD CHECK ("DeviceId" <> 'fail');
    """,
    )
    blocked = Barrier(5, timeout=4)
    release = Event()
    deleted = []
    api = "barkcloud.users.UsersServerApi"

    def users(method):
        _, req, res = contracts.method(api, method)

        def handle(request, context):
            assert dict(context.invocation_metadata())["x-auth-token"] == "test-users"
            assert request.user_id == 1
            reply = res()
            if method == "GetUserDevices":
                if not release.is_set():
                    blocked.wait()
                    release.wait(timeout=7)
                reply.devices.add(
                    device_id="desk",
                    user_id=1,
                    original_name="pc",
                    custom_name="home",
                    app_name="drive",
                    operation_system="Windows",
                    location="US",
                )
            else:
                deleted.append(request.device_id)
            return reply

        return grpc.unary_unary_rpc_method_handler(handle, req.FromString, res.SerializeToString)

    server = grpc.server(ThreadPoolExecutor(4))
    server.add_generic_rpc_handlers(
        [
            grpc.method_handlers_generic_handler(
                api, {name: users(name) for name in ["GetUserDevices", "DeleteUserDevice"]}
            )
        ]
    )
    port = server.add_insecure_port("127.0.0.1:0")
    server.start()
    stack.callback(lambda: server.stop(0).wait())
    wsl = ["wsl", "-d", "rattle", "--exec"]
    pub = sp.check_output([*wsl, "wslpath", "-a", str(Path(td) / "jwt.pub")], text=True).strip()
    command = [
        *wsl,
        "env",
        "RunSettings__Port=58236",
        "JwtSettings__ExpiryMinutes=15",
        f"IDENTITY_TEST_USERS_PORT={port}",
        "IDENTITY_TEST_USERS_TOKEN=test-users",
        "JwtSettings__Issuer=test-issuer",
        "JwtSettings__Audience=test-audience",
        "JwtSettings__PublicKeyFile=" + pub,
        f"IdentityDb=Host=127.0.0.1;Port=55836;Database={db};Username=identity_test;Password={pw}",
        "bash",
        "-c",
        '"$1" & pid=$!; read -r line; kill "$pid"; wait "$pid"',
        "bash",
        binary,
    ]
    with sp.Popen(command, stdin=sp.PIPE) as proc, grpc.insecure_channel("127.0.0.1:58236") as channel:
        try:
            grpc.channel_ready_future(channel).result(timeout=8)
            claims = {
                "x-token-type": "Service",
                "x-service-id": "2",
                "x-target-service": "1",
                "x-permissions": "revocation.read",
            }
            service = signer.sign(claims)
            feed = "GetRevokedSessions"
            call(feed, None, "UNAUTHENTICATED")
            call(feed, signer.sign(claims, seconds=-300), "UNAUTHENTICATED")
            call(feed, signer.user(1), "PERMISSION_DENIED")
            for key, val in [
                ("x-target-service", "2"),
                ("x-service-id", "0"),
                ("x-permissions", "revocation.read.other"),
            ]:
                call(feed, signer.sign({**claims, key: val}), "PERMISSION_DENIED")
            result = call(feed, service)
            assert abs(result.server_time.seconds - time.time()) < 10
            items = {x.device_id: x for x in result.sessions}
            assert set(items) == {"old", "sid", "zero"}
            assert not items["old"].HasField("max_session_id")
            assert items["zero"].HasField("max_session_id") and items["zero"].max_session_id == 0
            assert items["sid"].max_session_id == 12
            assert {x.device_id for x in call(feed, service, since=1700000001).sessions} == {"sid", "zero"}
            assert not call(feed, service, since=1700000003).sessions
            otp = "ListOtpVerification"
            keys = "ListWebAuthnCredentials"
            for method in (otp, keys):
                call(method, service, "PERMISSION_DENIED")
                call(method, signer.user(1, "sid"), "UNAUTHENTICATED")
                assert not call(method, signer.user(3)).ListFields()
            assert call(otp, signer.user(1)).authenticator_enabled
            assert call(otp, signer.user(2)).email_enabled
            assert call(otp, signer.user(1, "expired")).authenticator_enabled
            keys1 = call(keys, signer.user(1)).credentials
            assert [(k.id, k.name, k.HasField("last_used_at")) for k in keys1] == [
                ("23", "next", False),
                ("21", "first", True),
            ]
            for method in ("GetActiveSessions", "RemoveActiveSession", "Logout"):
                call(method, service, "PERMISSION_DENIED")
                call(method, None, "UNAUTHENTICATED")
            invalid = call(feed, service, "UNKNOWN", since=253402300800)
            assert invalid["x-error-code"] == "BDF4009D-24D0-4E0C-A10C-AEF33E0D0022"
            assert call(otp, signer.user(1, "old")).authenticator_enabled
            call(otp, signer.user(1, "sid"), "UNAUTHENTICATED", extra=[("x-device-name", "invalid!")])
            missing_device = signer.sign({"x-token-type": "User", "x-user-id": "1"})
            call("Logout", missing_device, "UNKNOWN")
            assert sql(db, """SELECT count(*) FROM "RevokedSessions" WHERE "DeviceId"=''""") == "0"
            token = signer.user(1)
            # A stalled Users call must not delay revocation checks by other services.
            with ThreadPoolExecutor(4) as pool:
                pending = [pool.submit(call, "GetActiveSessions", token) for _ in range(4)]
                try:
                    blocked.wait()
                    assert call(feed, service).sessions
                finally:
                    release.set()
                for future in pending:
                    assert future.result().sessions
            sessions = call("GetActiveSessions", token).sessions
            assert sorted(x.id for x in sessions) == [50, 51, 53]
            desk = next(x for x in sessions if x.id == 50)
            assert (
                desk.original_name,
                desk.custom_name,
                desk.app_name,
                desk.operation_system,
                desk.location,
            ) == ("pc", "home", "drive", "Windows", "US")
            remove = "RemoveActiveSession"
            call(remove, token, "UNKNOWN", device_id="fail")
            assert sql(db, 'SELECT count(*) FROM "RefreshTokens" WHERE "Id"=53') == "1"
            call(remove, token, device_id="desk")
            assert deleted == ["desk"]
            assert sql(db, 'SELECT count(*) FROM "RefreshTokens" WHERE "Id"=52') == "1"
            error = call(remove, token, "FAILED_PRECONDITION", device_id="desk")
            assert error["x-error-code"] == "011BF29A-2DE6-4A63-BF8D-3F36AE730D9D"
            assert deleted == ["desk"]
            call(otp, signer.user(1, "desk"), "UNAUTHENTICATED")
            desk_claims = {"x-token-type": "User", "x-user-id": "1", "x-device-id": "desk"}
            call(otp, signer.sign(desk_claims), "UNAUTHENTICATED")
            call(otp, signer.sign({**desk_claims, "x-session-id": "51"}), "UNAUTHENTICATED")
            assert call(otp, signer.sign({**desk_claims, "x-session-id": "52"})).authenticator_enabled
            assert call(otp, signer.user(2, "desk")).email_enabled
            call("Logout", token)
            assert deleted == ["desk", "device"]
            call(otp, token, "UNAUTHENTICATED")
            batch = {x.device_id: x for x in call(feed, service).sessions}
            assert batch["desk"].max_session_id == 51 and not batch["device"].HasField("max_session_id")
            assert batch["desk"].expires_at.seconds - batch["desk"].revoked_at.seconds == 960
            server.stop(0).wait()
            assert len(call("GetActiveSessions", signer.user(1, "other")).sessions) == 1
            print("Identity contract passed")
        finally:
            proc.stdin.close()
