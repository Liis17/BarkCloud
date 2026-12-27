"""Run against a disposable PostgreSQL cluster on Windows and the WSL1 binary."""

import contextlib
import base64
import json
import hashlib
import hmac
from concurrent.futures import ThreadPoolExecutor
import os
import secrets
import subprocess as sp
import sys
import tempfile
import uuid
import time
from threading import Barrier, Event
from pathlib import Path

import grpc
import cbor2
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import padding, rsa

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "BarkCloud.Files.Rattle/tests"))
from common import Signer, load  # noqa: E402

proto, binary = sys.argv[1:]
pg = Path(os.environ["PG_BIN"])
contracts = load(proto)
db = "identity_test_contract"


def attestation(options, private_key):
    def encode(data):
        return base64.urlsafe_b64encode(data).decode().rstrip("=")

    key = private_key.public_key().public_numbers()
    cose = cbor2.dumps({1: 2, 3: -7, -1: 1, -2: key.x.to_bytes(32, "big"), -3: key.y.to_bytes(32, "big")})
    cid = secrets.token_bytes(32)
    auth = (
        hashlib.sha256(b"bark.test").digest() + b"\x45" + bytes(20) + len(cid).to_bytes(2, "big") + cid + cose
    )
    obj = cbor2.dumps({"fmt": "none", "authData": auth, "attStmt": {}})
    client = json.dumps(
        dict(type="webauthn.create", challenge=options["challenge"], origin="https://bark.test")
    )
    return json.dumps(
        dict(
            id=encode(cid),
            rawId=encode(cid),
            type="public-key",
            clientExtensionResults={},
            response=dict(
                clientDataJSON=encode(client.encode()), attestationObject=encode(obj), transports=["internal"]
            ),
        )
    )


def call(method, token, status=None, since=None, extra=(), timeout=5, **kwargs):
    api = (
        "session_revocation.SessionRevocationApi"
        if method == "GetRevokedSessions"
        else "identity.IdentityApi"
    )
    if method == "GetServiceToken":
        api = "identity.ServiceCredentialsApi"
    path, request, response = contracts.method("barkcloud." + api, method)
    body = request(**kwargs)
    if since is not None:
        body.changed_since.seconds = since
    metadata = [("x-auth-token", token)] if token else []
    metadata.extend(extra)
    try:
        result = channel.unary_unary(path, response_deserializer=response.FromString)(
            body.SerializeToString(), metadata=metadata, timeout=timeout
        )
    except grpc.RpcError as error:
        if status is None:
            raise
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
    key = rsa.generate_private_key(65537, 3072)
    private = Path(td) / "jwt.key"
    private.write_bytes(
        key.private_bytes(
            serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8, serialization.NoEncryption()
        )
    )
    (Path(td) / "jwt.pub").write_bytes(
        key.public_key().public_bytes(
            serialization.Encoding.PEM, serialization.PublicFormat.SubjectPublicKeyInfo
        )
    )
    signer = Signer(td)

    def payload(token):
        head, body, signature = token.split(".")
        key.public_key().verify(
            base64.urlsafe_b64decode(signature + "=="),
            f"{head}.{body}".encode(),
            padding.PKCS1v15(),
            hashes.SHA256(),
        )
        return json.loads(base64.urlsafe_b64decode(body + "=="))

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
    CREATE TABLE "WebAuthnCredentials" ("UserId" bigint, "Id" bigint NOT NULL, "Name" text, "CreatedAt" timestamptz, "LastUsedAt" timestamptz);
    INSERT INTO "WebAuthnCredentials" VALUES
    (1,21,'first',to_timestamp(1700000000),now()),(2,22,'private',now(),NULL),(1,23,'next',now(),NULL);
    """,
    )
    sql(
        db,
        """
    ALTER TABLE "AuthUserProperties" ADD UNIQUE ("UserId"), ADD COLUMN "WebAuthnUserHandle" bytea,
        ADD COLUMN "SelectedOtpType" integer, ADD COLUMN "EmailAuthCodeAttempts" integer,
        ADD COLUMN "PendingOtpSecurityStateVersion" bigint, ADD COLUMN "ReauthPasswordAttempts" integer,
        ADD COLUMN "OtpSecretGeneration" bigint, ADD COLUMN "OtpSecret" text,
        ADD COLUMN "LastAcceptedTotpStep" bigint, ADD COLUMN "ReauthPasswordWindowEndsAt" timestamptz,
        ADD COLUMN "EmailAuthCodePurpose" integer, ADD COLUMN "EmailAuthCodeRequestId" uuid,
        ADD COLUMN "LastEmailAuthCode" text, ADD COLUMN "EmailAuthCodeIssuedAt" timestamptz, ADD COLUMN "EmailAuthCodeExpiresAt" timestamptz;
    ALTER TABLE "WebAuthnCredentials" ALTER COLUMN "Id" ADD GENERATED BY DEFAULT AS IDENTITY,
        ADD COLUMN "CredentialId" bytea UNIQUE, ADD COLUMN "PublicKey" bytea,
        ADD COLUMN "SignatureCounter" bigint, ADD COLUMN "AaGuid" uuid, ADD COLUMN "CredType" text;
    UPDATE "WebAuthnCredentials" SET "CredentialId"=int8send("Id");
    CREATE TABLE "UserPasswords" ("UserId" bigint,"SecurityStateVersion" bigint);
    INSERT INTO "UserPasswords" VALUES (1,4);
    ALTER TABLE "UserPasswords" ADD COLUMN "PasswordHash" text, ADD COLUMN "Id" bigint GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, ADD COLUMN "ChangedAt" timestamptz;
    ALTER TABLE "AuthUserProperties" ADD COLUMN "PendingOtpSecret" text, ADD COLUMN "PendingOtpSecretExpiresAt" timestamptz;
    CREATE TABLE "ReauthPermissions" ("Id" uuid PRIMARY KEY DEFAULT gen_random_uuid(), "UserId" bigint,
        "SessionId" bigint, "Action" integer, "CredentialId" bigint, "SecurityStateVersion" bigint,
        "CreatedAt" timestamptz, "PermissionTokenHash" bytea, "Status" integer, "ExpiresAt" timestamptz, "WebAuthnChallengeId" uuid);
    CREATE TABLE "__EFMigrationsHistory" ("MigrationId" text PRIMARY KEY);
    INSERT INTO "__EFMigrationsHistory" VALUES ('20261207063658_EnforceUniqueAuthUserPropertiesUserId');
    CREATE TABLE "AuthAttemptCounters" ("Key" text PRIMARY KEY, "Count" integer, "WindowEndsAt" timestamptz);
    CREATE TABLE "WebAuthnChallenges" ("Id" uuid PRIMARY KEY,"UserId" bigint,"Type" integer,"OptionsJson" text,"ExpiresAt" timestamptz,"SecurityStateVersion" bigint);
    ALTER TABLE "WebAuthnChallenges" ADD COLUMN "SessionId" bigint, ADD COLUMN "ReauthPermissionId" uuid;
    CREATE TABLE "RefreshTokens" ("Id" bigint, "UserId" bigint,"DeviceId" text,"CreatedAt" timestamptz,"ExpiresAt" timestamptz);
    INSERT INTO "RefreshTokens" VALUES
    (50,1,'desk',now(),now()),(51,1,'desk',now(),now()),(52,2,'desk',now(),now()),(53,1,'fail',now(),now());
    ALTER TABLE "RefreshTokens" ALTER COLUMN "Id" SET NOT NULL;
    ALTER TABLE "RefreshTokens" ALTER COLUMN "Id" ADD GENERATED BY DEFAULT AS IDENTITY (START 100);
    ALTER TABLE "RefreshTokens" ADD COLUMN "Value" text;
    CREATE TABLE "ResetPasswords" ("Id" uuid PRIMARY KEY,"UserId" bigint NOT NULL,"OtpCode" text,"OtpType" integer NOT NULL,
        "OtpAttempts" integer NOT NULL,"IsApproved" boolean NOT NULL,"CreatedAt" timestamptz NOT NULL,"ExpiresAt" timestamptz NOT NULL);
    CREATE TABLE "PendingNotifications" ("Id" uuid PRIMARY KEY, "UserId" bigint, "Title" text,"Type" integer,
       "PayloadJson" text,"CreatedAt" timestamptz,"NextAttemptAt" timestamptz,"Attempts" integer,
       CONSTRAINT test_reject_notification CHECK ("Type"<>7));
    UPDATE "RefreshTokens" SET "Value"='expired' WHERE "Id"=50;
    UPDATE "RefreshTokens" SET "Value"='fresh', "ExpiresAt"=now()+interval '1 day' WHERE "Id"=51;
    ALTER TABLE "RevokedSessions" ADD CHECK ("DeviceId" <> 'fail');
    """,
    )
    blocked = Barrier(5, timeout=4)
    release = Event()
    deleted = []
    registrations = []
    lookup_error = None
    not_found = "A4DAB334-1067-4838-A782-C4257DC838F7"
    unexpected = "BDF4009D-24D0-4E0C-A10C-AEF33E0D0022"
    api = "barkcloud.users.UsersServerApi"

    def users(method):
        _, req, res = contracts.method(api, method)

        def handle(request, context):
            identity = payload(dict(context.invocation_metadata())["x-auth-token"])
            assert identity["x-service-id"] == "1" and identity["x-target-service"] == "2"
            assert set(identity["x-permissions"].split()) == {"users-server.read", "users-server.write"}
            from accounts import handle_users

            reply = res()
            if handle_users(method, request, context, reply):
                return reply
            if method == "FindByLogin":
                if request.username == "missing":
                    context.set_trailing_metadata((("x-error-code", not_found),))
                    context.abort(grpc.StatusCode.FAILED_PRECONDITION, "Users fixture")
                assert request.username == "fixture" or request.email == "fixture@example.invalid"
                result = res()
                result.user.id = 1
                result.user.username = "fixture"
                return result
            assert request.user_id == 1
            reply = res()
            if method == "GetById":
                if lookup_error is not None:
                    if lookup_error == grpc.StatusCode.FAILED_PRECONDITION:
                        context.set_trailing_metadata((("x-error-code", not_found),))
                    context.abort(lookup_error, "Users fixture")
                reply.user.id = 1
                reply.user.username = "fixture"
                reply.user.first_name = "Test"
                reply.user.last_name = "User"
            elif method == "GetUserContacts":
                reply.user.id = 1
                reply.user.username = "fixture"
                reply.contact.email = contact_email
            elif method == "RegisterDevice":
                registrations.append(request)
            elif method == "GetUserDevices":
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
                api,
                {
                    name: users(name)
                    for name in [
                        "GetUserDevices",
                        "DeleteUserDevice",
                        "GetById",
                        "AddDraftUser",
                        "OverrideDraftUser",
                        "ConfirmUser",
                        "FindByLogin",
                        "GetUserContacts",
                        "RegisterDevice",
                    ]
                },
            )
        ]
    )
    from accounts import registration_policy, check_registration_policy

    policy, conf = registration_policy(contracts)
    server.add_generic_rpc_handlers([conf])
    port = server.add_insecure_port("127.0.0.1:0")
    server.start()
    stack.callback(lambda: server.stop(0).wait())
    wsl = ["wsl", "-d", "rattle", "--exec"]
    pub = sp.check_output([*wsl, "wslpath", "-a", str(Path(td) / "jwt.pub")], text=True).strip()
    helper = Path(__file__).resolve().parents[1] / "Crypto/bin/Release/net10.0/Identity.Crypto.dll"
    crypto = stack.enter_context(
        sp.Popen(
            ["dotnet", helper],
            stdin=sp.PIPE,
            stdout=sp.PIPE,
            env=dict(
                os.environ,
                JwtSettings__Issuer="test-issuer",
                JwtSettings__Audience="test-audience",
                JwtSettings__ExpiryMinutes="15",
                JWT_PRIVATE_KEY_FILE=str(private),
                WebAuthn__RpId="bark.test",
                SERVICE_CREDENTIALS="Users=fixture=key;Files=file-key",
            ),
        )
    )

    assert crypto.stdout.readline().strip() == b"ready"

    def invoke(op, **data):
        crypto.stdin.write(json.dumps(dict(op=op, **data)).encode() + b"\n")
        crypto.stdin.flush()
        return json.loads(crypto.stdout.readline())

    rejected = sp.run(
        ["dotnet", helper],
        input=b"",
        capture_output=True,
        timeout=10,
        env=dict(os.environ, JWT_PRIVATE_KEY_FILE=str(Path(td) / "missing-private.pem")),
    )
    assert rejected.returncode != 0 and not rejected.stdout
    assert b"Crypto startup:" in rejected.stderr and b"missing-private" not in rejected.stderr
    password = "fixture!é"
    hashed = invoke("hash", password=password)["hash"]
    assert hashed[4:6] == "12"
    assert invoke("verify", password=password, hash=hashed)["valid"]
    assert not invoke("verify", password="wrong", hash=hashed)["valid"]
    legacy = base64.b64encode(hashlib.sha256(password.encode()).digest()).decode()
    assert invoke("verify", password=password, hash=legacy)["valid"]
    # Responses can overtake one another. Different passwords must never share a result.
    requests = [
        dict(op="verify", hash=hashed, password="wrong"),
        dict(op="verify", hash=legacy, password=password),
        dict(op="service", caller=2, target=1),
        dict(op="verify", hash=hashed, password=password),
    ]
    for i, request in enumerate(requests):
        crypto.stdin.write(json.dumps(dict(requestId=str(i), **request)).encode() + b"\n")
    crypto.stdin.flush()
    replies = [json.loads(crypto.stdout.readline()) for _ in requests]
    results = {reply["id"]: reply["result"] for reply in replies}
    assert not results["0"]["valid"] and results["1"]["valid"] and results["3"]["valid"]
    assert payload(results["2"]["token"])["x-target-service"] == "1"
    secret = secrets.token_bytes(20)

    def current_totp():
        step = int(time.time()) // 30
        digest = hmac.digest(secret, step.to_bytes(8, "big"), "sha1")
        offset = digest[-1] & 15
        code = (int.from_bytes(digest[offset : offset + 4], "big") & 0x7FFFFFFF) % 1000000
        return step, f"{code:06d}"

    step, code = current_totp()
    assert (
        invoke("totp", user=1, generation=2, secret=base64.b32encode(secret).decode(), code=code)["step"]
        == step
    )
    alive = Path(td) / "alive"
    alive.touch()
    linux_helper = os.environ.get("IDENTITY_LINUX_CRYPTO")
    folder = pub.rsplit("/", 1)[0]
    if linux_helper:
        launcher = Path(td) / "crypto.sh"
        launcher.write_text(
            """#!/bin/bash
"$CRYPTO_BINARY" <&0 & signer=$!
while [[ -f "$ALIVE" && ! -f "$ALIVE.stop" ]] && kill -0 "$signer" 2>/dev/null; do sleep 0.05; done
kill "$signer" 2>/dev/null
wait "$signer"
""",
            newline="\n",
        )
    from outbox import broker, check_outbox

    mailbox = broker() if os.environ.get("IDENTITY_TEST_OUTBOX") == "1" else None
    command = [
        *wsl,
        "env",
        *([f"IDENTITY_TEST_AMQP_PORT={mailbox.getsockname()[1]}"] if mailbox else []),
        *(
            [
                f"CRYPTO_BINARY={linux_helper}",
                f"ALIVE={folder}/alive",
                f"JWT_PRIVATE_KEY_FILE={folder}/jwt.key",
                "WebAuthn__RpId=bark.test",
                "SERVICE_CREDENTIALS=Users=fixture=key;Files=file-key",
            ]
            if linux_helper
            else []
        ),
        "RunSettings__Port=58236",
        "JwtSettings__ExpiryMinutes=15",
        f"IDENTITY_TEST_USERS_PORT={port}",
        f"IDENTITY_TEST_CONFIGURATION_PORT={port}",
        "CONFIGURATION_ACCESS_KEY=test-configuration",
        "JwtSettings__Issuer=test-issuer",
        "JwtSettings__Audience=test-audience",
        "JwtSettings__PublicKeyFile=" + pub,
        f"IdentityDb=Host=127.0.0.1;Port=55836;Database={db};Username=identity_test;Password={pw}",
        "bash",
        "-c",
        'alive=$1; shift; "$@" <&0 & pid=$!; while [[ -f "$alive" ]] && kill -0 "$pid" 2>/dev/null; do sleep 0.1; done; kill "$pid" 2>/dev/null; wait "$pid"',
        "bash",
        folder + "/alive",
        *(
            ["bash", "Backend/BarkCloud.Identity.Rattle/run.sh", binary, folder + "/crypto.sh"]
            if linux_helper
            else [binary]
        ),
    ]
    with (
        sp.Popen(
            command,
            stdin=sp.DEVNULL if linux_helper else crypto.stdout,
            stdout=None if linux_helper else crypto.stdin,
        ) as proc,
        grpc.insecure_channel("127.0.0.1:58236") as channel,
    ):
        try:
            grpc.channel_ready_future(channel).result(timeout=8)
            from reflection import check_reflection

            check_reflection(channel, proto)
            claims = {
                "x-token-type": "Service",
                "x-service-id": "2",
                "x-target-service": "1",
                "x-permissions": "revocation.read",
            }
            begin = "BeginWebAuthnAssertion"
            challenge = call(begin, None)
            options = json.loads(challenge.options_json)
            assert options["rpId"] == "bark.test" and options["userVerification"] == "required"
            assert not options.get("allowCredentials") and options["challenge"]
            assert (
                sql(
                    db,
                    f"""SELECT "OptionsJson" FROM "WebAuthnChallenges" WHERE "Id"='{challenge.challenge_id}'
                AND "Type"=1 AND "UserId"=0 AND "ExpiresAt" BETWEEN now()+interval '290 seconds' AND now()+interval '301 seconds'""",
                )
                == challenge.options_json
            )
            sql(db, """UPDATE "AuthAttemptCounters" SET "Count"=59""")
            with ThreadPoolExecutor(4) as pool:

                def attempt(i):
                    try:
                        return call(
                            begin, None, extra=(("x-ip-address", base64.b64encode(str(i).encode()).decode()),)
                        )
                    except grpc.RpcError as exc:
                        assert exc.code() == grpc.StatusCode.FAILED_PRECONDITION
                        return None

                assert sum(x is not None for x in pool.map(attempt, range(4))) == 1
            limited = call(begin, None, "FAILED_PRECONDITION")
            assert limited["x-error-code"] == "8F2B6D41-5A93-4C7E-B0D8-1E4A7C9F3B26"
            assert 1 <= int(limited["x-retry-after-seconds"]) <= 900
            assert sql(db, 'SELECT count(*) FROM "WebAuthnChallenges"') == "2"
            call(
                begin,
                None,
                "FAILED_PRECONDITION",
                extra=(("x-real-ip", "invalid"), ("x-forwarded-for", "192.0.2.3")),
            )
            for address in ("192.0.2.1", "::ffff:192.0.2.1", "192.0.2.2", "2001:db8::1", "2001:db8::2"):
                call(begin, None, extra=(("x-real-ip", address),))
            for address, total in (("192.0.2.1", 2), ("192.0.2.2", 1), ("2001:db8::", 2)):
                assert sql(
                    db,
                    f"""SELECT "Count" FROM "AuthAttemptCounters" WHERE "Key"='webauthn-ip:ip:{address}'""",
                ) == str(total)
            issue = "GetServiceToken"
            call(issue, None, "UNAUTHENTICATED", credential="wrong", target_service=4)
            call(issue, None, "INVALID_ARGUMENT", credential="fixture=key", target_service=4)
            issued = call(issue, None, credential="fixture=key", target_service=1)
            service = issued.token
            info = payload(service)
            assert info["x-service-id"] == "2" and info["x-target-service"] == "1"
            assert set(info["x-permissions"].split()) == {"revocation.read", "files-server.read"}
            assert info["exp"] == issued.expires_at.seconds and abs(info["exp"] - time.time() - 600) < 10
            from auth import check_service_token_under_load

            check_service_token_under_load(call, sql, db, hashed, password)
            refresh = "CreateToken"
            for value in ("missing", "expired"):
                err = call(refresh, None, "FAILED_PRECONDITION", refresh_token=value)
                assert err["x-error-code"] == "7E6A31C5-3C4D-412E-87BC-0A387617A5D3"
            issued_user = call(refresh, None, refresh_token="fresh").access_token
            info = payload(issued_user.value)
            assert info["x-user-id"] == "1" and info["x-session-id"] == "51" and info["x-device-id"] == "desk"
            assert (
                info["exp"] == issued_user.expiration_date.seconds
                and abs(info["exp"] - time.time() - 900) < 10
            )
            assert call("ListOtpVerification", issued_user.value).authenticator_enabled
            feed = "GetRevokedSessions"
            call(feed, None, "UNAUTHENTICATED")
            call(feed, signer.sign(claims, seconds=-300), "UNAUTHENTICATED")
            call(feed, signer.user(1), "PERMISSION_DENIED")
            for claim, val in [
                ("x-target-service", "2"),
                ("x-service-id", "0"),
                ("x-permissions", "revocation.read.other"),
            ]:
                call(feed, signer.sign({**claims, claim: val}), "PERMISSION_DENIED")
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
            add = "BeginWebAuthnRegistration"
            complete = "CompleteWebAuthnRegistration"
            remove_key = "RemoveWebAuthnCredential"
            active = issued_user.value
            from web import check_web

            check_web(58236, active)
            start_check = "BeginReauthentication"
            sql(db, f"""UPDATE "UserPasswords" SET "PasswordHash"='{legacy}'""")
            sql(
                db,
                f"""UPDATE "AuthUserProperties" SET "OtpSecret"='{base64.b32encode(secret).decode()}',"OtpSecretGeneration"=2 WHERE "UserId"=1""",
            )

            def attempt(password, otp_code=""):
                return call(
                    start_check, active, "FAILED_PRECONDITION", action=1, password=password, otp_code=otp_code
                )

            for _ in range(5):
                assert attempt("bad")["x-error-code"] == "575B756F-A928-4646-A1C9-0BB6C31BA0D5"
            assert attempt(password)["x-error-code"] == "3C8E5A17-6D42-4B90-A1F3-7E2B9D0C4A58"
            sql(db, 'UPDATE "AuthUserProperties" SET "ReauthPasswordWindowEndsAt"=now()')
            assert attempt(password)["x-otp-method"] == "authenticator"
            for _ in range(10):
                assert attempt(password, "invalid")["x-error-code"] == "803B632C-4457-4B05-9435-9C3DD0F41E00"
            assert int(attempt(password, "invalid")["x-retry-after-seconds"]) > 0
            sql(db, """UPDATE "AuthAttemptCounters" SET "WindowEndsAt"=now() WHERE "Key"='otp:1'""")
            sql(db, 'UPDATE "AuthUserProperties" SET "OtpEnabled"=false WHERE "UserId"=1')
            plain = call(start_check, active, action=2, credential_id="21", password=password)
            assert len(plain.permission_token) == 43
            sql(db, 'UPDATE "AuthUserProperties" SET "OtpEnabled"=true WHERE "UserId"=1')
            sql(db, f"""UPDATE "UserPasswords" SET "PasswordHash"='{hashed}'""")
            _, current_code = current_totp()
            sql(db, 'ALTER TABLE "ReauthPermissions" ADD CONSTRAINT test_grant CHECK ("Action"<>1)')
            call(start_check, active, "UNKNOWN", action=1, password=password, otp_code=current_code)
            assert (
                sql(db, 'SELECT "LastAcceptedTotpStep" IS NULL FROM "AuthUserProperties" WHERE "UserId"=1')
                == "t"
            )
            sql(db, 'ALTER TABLE "ReauthPermissions" DROP CONSTRAINT test_grant')
            add_token = call(
                start_check, active, action=1, password=password, otp_code=current_code
            ).permission_token
            assert len(add_token) == 43
            assert attempt(password, current_code)["x-error-code"] == "2C87D75D-F786-4BE8-B928-94C3EA4D7E72"
            call(add, signer.user(1), "FAILED_PRECONDITION", permission_token=add_token)
            for lookup_error in (
                grpc.StatusCode.FAILED_PRECONDITION,
                grpc.StatusCode.UNAVAILABLE,
                grpc.StatusCode.DEADLINE_EXCEEDED,
                grpc.StatusCode.PERMISSION_DENIED,
            ):
                missing = lookup_error == grpc.StatusCode.FAILED_PRECONDITION
                error = call(
                    add, active, "FAILED_PRECONDITION" if missing else "UNKNOWN", permission_token=add_token
                )
                assert error["x-error-code"] == (not_found if missing else unexpected)
            lookup_error = None
            registration = call(add, active, permission_token=add_token)
            call(add, active, "FAILED_PRECONDITION", permission_token=add_token)
            options = json.loads(registration.options_json)
            assert options["user"]["displayName"] == "Test User" and len(options["excludeCredentials"]) == 2
            assert options["authenticatorSelection"]["residentKey"] == "required"
            params = dict(
                challenge_id=registration.challenge_id, permission_token=add_token, credential_name=" usb "
            )
            malformed = call(complete, active, "FAILED_PRECONDITION", attestation_json="{}", **params)
            assert malformed["x-error-code"] == "C9F5E4A3-2D6B-4C8F-A04E-3F7D5B9C1E26"
            private_key = ec.generate_private_key(ec.SECP256R1())
            params["attestation_json"] = attestation(options, private_key)
            call(complete, active, "FAILED_PRECONDITION", **{**params, "permission_token": "wrong"})
            sql(db, 'UPDATE "UserPasswords" SET "SecurityStateVersion"=5')
            stale = call(complete, active, "FAILED_PRECONDITION", **params)
            assert stale["x-error-code"] == "B8E4D3F2-1C5A-4B7E-9F3D-2E6C4A8B0D15"
            sql(db, 'UPDATE "UserPasswords" SET "SecurityStateVersion"=4')
            cid = base64.urlsafe_b64decode(json.loads(params["attestation_json"])["rawId"] + "==").hex()
            sql(
                db,
                f"""INSERT INTO "WebAuthnCredentials" ("Id","UserId","CredentialId")
                VALUES (99,2,decode('{cid}','hex'))""",
            )
            duplicate = call(complete, active, "FAILED_PRECONDITION", **params)
            assert duplicate["x-error-code"] == "C9F5E4A3-2D6B-4C8F-A04E-3F7D5B9C1E26"
            assert sql(db, 'SELECT "Status" FROM "ReauthPermissions" WHERE "Action"=1') == "3"
            sql(db, 'DELETE FROM "WebAuthnCredentials" WHERE "Id"=99')

            def finish(_):
                try:
                    call(complete, active, **params)
                    return True
                except grpc.RpcError as exc:
                    assert exc.code() == grpc.StatusCode.FAILED_PRECONDITION
                    return False

            with ThreadPoolExecutor(2) as pool:
                assert sum(pool.map(finish, range(2))) == 1
            call(complete, active, "FAILED_PRECONDITION", **params)
            registered = next(x for x in call(keys, active).credentials if x.name == "usb")
            sql(db, 'DELETE FROM "AuthAttemptCounters"')
            login = "CompleteWebAuthnAssertion"
            challenge = call(begin, None)
            credential_id = json.loads(params["attestation_json"])["rawId"]

            def encode(value):
                return base64.urlsafe_b64encode(value).decode().rstrip("=")

            def signed_response(challenge, counter):
                authenticator = hashlib.sha256(b"bark.test").digest() + b"\x05" + counter.to_bytes(4, "big")
                client = json.dumps(
                    dict(
                        type="webauthn.get",
                        challenge=json.loads(challenge.options_json)["challenge"],
                        origin="https://bark.test",
                    )
                ).encode()
                signature = private_key.sign(
                    authenticator + hashlib.sha256(client).digest(), ec.ECDSA(hashes.SHA256())
                )
                return dict(
                    clientDataJSON=encode(client),
                    authenticatorData=encode(authenticator),
                    signature=encode(signature),
                    userHandle=options["user"]["id"],
                )

            response = signed_response(challenge, 1)
            signature = base64.urlsafe_b64decode(response["signature"] + "==")

            def make_assertion(response, **override):
                return json.dumps(
                    dict(
                        id=credential_id,
                        rawId=credential_id,
                        type="public-key",
                        clientExtensionResults={},
                        response={**response, **override},
                    )
                )

            def authenticate(status=None, **override):
                assertion = make_assertion(response, **override)
                return call(
                    login,
                    None,
                    status,
                    challenge_id=challenge.challenge_id,
                    assertion_json=assertion,
                    extra=[
                        ("x-device-id", base64.b64encode(b"passkey-device").decode()),
                        ("x-device-name", base64.b64encode(b"test pc").decode()),
                    ],
                )

            authenticate("FAILED_PRECONDITION", userHandle=encode(secrets.token_bytes(16)))
            authenticate("FAILED_PRECONDITION", signature=encode(signature[:-1] + bytes([signature[-1] ^ 1])))
            authenticate("UNKNOWN")
            assert not registrations
            assert sql(db, 'SELECT count(*) FROM "RefreshTokens"') == "4"
            assert (
                sql(
                    db,
                    f"""SELECT "SignatureCounter" FROM "WebAuthnCredentials" WHERE "Id"={int(registered.id)}""",
                )
                == "0"
            )
            sql(db, 'ALTER TABLE "PendingNotifications" DROP CONSTRAINT test_reject_notification')

            def try_login(_):
                try:
                    return authenticate()
                except grpc.RpcError as error:
                    assert error.code() == grpc.StatusCode.FAILED_PRECONDITION
                    return None

            with ThreadPoolExecutor(2) as pool:
                sessions = [x for x in pool.map(try_login, range(2)) if x]
            assert len(sessions) == 1
            session = sessions[0]
            identity = payload(session.access_token.value)
            assert identity["x-user-id"] == "1" and identity["x-device-id"] == "passkey-device"
            assert len(registrations) == 1 and registrations[0].original_name == "test pc"
            assert len(session.refresh_token.value) == 43
            assert (
                payload(call(refresh, None, refresh_token=session.refresh_token.value).access_token.value)[
                    "x-session-id"
                ]
                == identity["x-session-id"]
            )
            assert (
                authenticate("FAILED_PRECONDITION")["x-error-code"] == "B8E4D3F2-1C5A-4B7E-9F3D-2E6C4A8B0D15"
            )
            notice = json.loads(sql(db, 'SELECT "PayloadJson" FROM "PendingNotifications" WHERE "Type"=7'))
            assert notice["devicename"] == "test pc" and notice["ip"] == "127.0.0.1"
            finish_check = "CompleteReauthentication"
            target = dict(action=2, credential_id=registered.id)
            call(start_check, None, "UNAUTHENTICATED", **target)
            call(start_check, active, "FAILED_PRECONDITION", action=0)
            call(start_check, active, "FAILED_PRECONDITION", action=2, credential_id="9999")
            call(start_check, active, "FAILED_PRECONDITION", action=3, password="invalid")
            check = call(start_check, active, **target)
            allowed = json.loads(check.options_json)["allowCredentials"]
            assert credential_id in [c["id"] for c in allowed]
            proof = dict(
                challenge_id=check.challenge_id, assertion_json=make_assertion(signed_response(check, 2))
            )
            call(finish_check, session.access_token.value, "FAILED_PRECONDITION", **proof)
            call(
                finish_check,
                active,
                "FAILED_PRECONDITION",
                challenge_id=check.challenge_id,
                assertion_json=make_assertion(response),
            )
            sql(db, 'UPDATE "UserPasswords" SET "SecurityStateVersion"=5')
            call(finish_check, active, "FAILED_PRECONDITION", **proof)
            sql(db, 'UPDATE "UserPasswords" SET "SecurityStateVersion"=4')

            sql(
                db,
                'ALTER TABLE "WebAuthnCredentials" ADD CONSTRAINT test_counter CHECK ("SignatureCounter" < 2)',
            )
            call(finish_check, active, "UNKNOWN", **proof)
            assert (
                sql(
                    db,
                    'SELECT "Status" FROM "ReauthPermissions" WHERE "Action"=2 AND "WebAuthnChallengeId" IS NOT NULL',
                )
                == "1"
            )
            sql(db, 'ALTER TABLE "WebAuthnCredentials" DROP CONSTRAINT test_counter')

            def confirm_key(_):
                try:
                    return call(finish_check, active, **proof).permission_token
                except grpc.RpcError as error:
                    assert error.code() == grpc.StatusCode.FAILED_PRECONDITION
                    return None

            with ThreadPoolExecutor(2) as pool:
                grants = [token for token in pool.map(confirm_key, range(2)) if token]
            assert len(grants) == 1
            granted = grants[0]
            assert len(granted) == 43
            for action in (1, 3):
                request = call(start_check, active, action=action)
                confirmation = call(
                    finish_check,
                    active,
                    challenge_id=request.challenge_id,
                    assertion_json=make_assertion(signed_response(request, action + 2)),
                )
                assert len(confirmation.permission_token) == 43
            call(
                remove_key,
                session.access_token.value,
                "FAILED_PRECONDITION",
                credential_id=registered.id,
                permission_token=granted,
            )
            sql(db, """DELETE FROM "RefreshTokens" WHERE "DeviceId"='passkey-device'""")
            call(finish_check, active, "FAILED_PRECONDITION", **proof)
            call(remove_key, active, "FAILED_PRECONDITION", credential_id="21", permission_token=granted)
            call(remove_key, active, credential_id=registered.id, permission_token=granted)
            call(
                remove_key,
                active,
                "FAILED_PRECONDITION",
                credential_id=registered.id,
                permission_token=granted,
            )
            assert len(call(keys, active).credentials) == 2
            sql(db, f"""UPDATE "UserPasswords" SET "PasswordHash"='{legacy}'""")
            sql(
                db,
                'UPDATE "AuthUserProperties" SET "OtpEnabled"=false,"EmailOtpEnabled"=true WHERE "UserId"=1',
            )
            contact_email = " "
            assert attempt(password)["x-error-code"] == "2C87D75D-F786-4BE8-B928-94C3EA4D7E72"
            contact_email = "fixture@example.invalid"
            sql(db, 'ALTER TABLE "PendingNotifications" ADD CONSTRAINT reject_code CHECK ("Type"<>3)')
            call(start_check, active, "UNKNOWN", action=1, password=password)
            assert sql(db, 'SELECT count(*) FROM "ReauthPermissions" WHERE "Status"=0') == "0"
            assert (
                sql(db, 'SELECT "LastEmailAuthCode" IS NULL FROM "AuthUserProperties" WHERE "UserId"=1')
                == "t"
            )
            sql(db, 'ALTER TABLE "PendingNotifications" DROP CONSTRAINT reject_code')
            with ThreadPoolExecutor(2) as pool:
                emails = list(
                    pool.map(lambda _: call(start_check, active, action=1, password=password), range(2))
                )
            email = emails[0]
            assert email.challenge_id == emails[1].challenge_id
            assert email.challenge_id and not email.permission_token and 0 < email.retry_after_seconds <= 60
            repeat = call(start_check, active, action=1, password=password)
            assert repeat.challenge_id == email.challenge_id
            call(
                start_check,
                active,
                "FAILED_PRECONDITION",
                action=2,
                credential_id="21",
                challenge_id=email.challenge_id,
            )
            repeat = call(start_check, active, action=1, challenge_id=email.challenge_id)
            assert repeat.challenge_id == email.challenge_id and repeat.retry_after_seconds > 0
            assert sql(db, 'SELECT count(*) FROM "PendingNotifications" WHERE "Type"=3') == "1"

            def latest_code():
                payload = json.loads(
                    sql(
                        db,
                        'SELECT "PayloadJson" FROM "PendingNotifications" WHERE "Type"=3 ORDER BY "CreatedAt" DESC LIMIT 1',
                    )
                )
                code = payload["confirmation_code"]
                assert len(code) == 6 and code.isdigit()
                return code

            first_code = latest_code()

            def confirm_email(code, status=None):
                return call(finish_check, active, status, challenge_id=email.challenge_id, email_code=code)

            for _ in range(5):
                assert (
                    confirm_email("invalid", "FAILED_PRECONDITION")["x-error-code"]
                    == "803B632C-4457-4B05-9435-9C3DD0F41E00"
                )
            confirm_email(first_code, "FAILED_PRECONDITION")
            sql(
                db,
                """UPDATE "AuthUserProperties" SET "EmailAuthCodeIssuedAt"=now()-interval '61 seconds' WHERE "UserId"=1""",
            )
            call(start_check, active, action=1, challenge_id=email.challenge_id)
            assert sql(db, 'SELECT count(*) FROM "PendingNotifications" WHERE "Type"=3') == "2"
            valid = latest_code()
            sql(db, 'UPDATE "AuthUserProperties" SET "EmailAuthCodeExpiresAt"=now() WHERE "UserId"=1')
            assert (
                confirm_email(valid, "FAILED_PRECONDITION")["x-error-code"]
                == "803B632C-4457-4B05-9435-9C3DD0F41E00"
            )
            sql(
                db,
                """UPDATE "AuthUserProperties" SET "EmailAuthCodeExpiresAt"=now()+interval '1 minute' WHERE "UserId"=1""",
            )
            sql(db, 'UPDATE "UserPasswords" SET "SecurityStateVersion"=5')
            assert (
                confirm_email(valid, "FAILED_PRECONDITION")["x-error-code"]
                == "2C87D75D-F786-4BE8-B928-94C3EA4D7E72"
            )
            sql(db, 'UPDATE "UserPasswords" SET "SecurityStateVersion"=4')
            sql(db, 'UPDATE "AuthUserProperties" SET "OtpEnabled"=true WHERE "UserId"=1')
            assert confirm_email(valid, "FAILED_PRECONDITION")["x-otp-method"] == "authenticator"
            sql(db, 'UPDATE "AuthUserProperties" SET "OtpEnabled"=false WHERE "UserId"=1')

            def race_confirmation(_):
                try:
                    return confirm_email(valid).permission_token
                except grpc.RpcError as error:
                    assert error.code() == grpc.StatusCode.FAILED_PRECONDITION
                    return None

            with ThreadPoolExecutor(2) as pool:
                confirmed = [value for value in pool.map(race_confirmation, range(2)) if value]
            assert len(confirmed) == 1 and len(confirmed[0]) == 43
            confirm_email(valid, "FAILED_PRECONDITION")
            assert (
                sql(db, 'SELECT "LastEmailAuthCode" IS NULL FROM "AuthUserProperties" WHERE "UserId"=1')
                == "t"
            )
            sql(
                db,
                'UPDATE "AuthUserProperties" SET "OtpEnabled"=true,"EmailOtpEnabled"=false WHERE "UserId"=1',
            )
            from otp import check_otp

            check_otp(call, sql, db, active, password)
            change = "SetPassword"
            call(change, None, "UNAUTHENTICATED", password="fixture2")

            def refused(old, new="fixture2"):
                return call(change, active, "FAILED_PRECONDITION", old_password=old, password=new)[
                    "x-error-code"
                ]

            assert refused("") == refused("incorrect") == "A7E3F1B2-9C4D-4E8A-B5F6-2D1A3C7E9F04"
            assert refused(password, password) == "730737E2-64C9-492B-BE0C-459191C13F76"
            sql(db, 'UPDATE "UserPasswords" SET "PasswordHash"=NULL')
            assert refused("") == "2C87D75D-F786-4BE8-B928-94C3EA4D7E72"
            call(start_check, active, action=1)
            sql(
                db,
                """UPDATE "AuthUserProperties" SET "PendingOtpSecret"='fixture',"SelectedOtpType"=2,"EmailAuthCodePurpose"=3,"LastEmailAuthCode"='123456' WHERE "UserId"=1""",
            )
            initial = dict(permission_token=confirmation.permission_token, password="fixture2")
            call(change, active, "FAILED_PRECONDITION", password="fixture2", permission_token=confirmed[0])
            sql(
                db,
                """CREATE FUNCTION skip_update() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RETURN NULL; END $$;
                CREATE TRIGGER skip_password BEFORE UPDATE ON "UserPasswords" FOR EACH ROW EXECUTE FUNCTION skip_update();""",
            )
            call(change, active, "UNKNOWN", **initial)
            sql(db, 'DROP TRIGGER skip_password ON "UserPasswords"')
            sql(db, 'ALTER TABLE "PendingNotifications" ADD CONSTRAINT reject_password CHECK ("Type"<>8)')
            call(change, active, "UNKNOWN", **initial)
            assert sql(db, 'SELECT "SecurityStateVersion" FROM "UserPasswords"') == "4"
            sql(db, 'ALTER TABLE "PendingNotifications" DROP CONSTRAINT reject_password')
            call(change, active, **initial)
            assert sql(db, 'SELECT count(*) FROM "ReauthPermissions" WHERE "UserId"=1') == "0"
            assert sql(db, 'SELECT count(*) FROM "WebAuthnChallenges" WHERE "UserId"=1') == "0"
            assert (
                sql(
                    db,
                    'SELECT "PendingOtpSecret" IS NULL AND "LastEmailAuthCode" IS NULL AND "SelectedOtpType"=1 FROM "AuthUserProperties" WHERE "UserId"=1',
                )
                == "t"
            )
            assert sql(db, 'SELECT "SecurityStateVersion" FROM "UserPasswords"') == "5"
            assert refused("fixture2", "fixture2") == "730737E2-64C9-492B-BE0C-459191C13F76"

            def change_password(new):
                try:
                    call(change, active, password=new, old_password="fixture2")
                    return True
                except grpc.RpcError as error:
                    assert error.code() == grpc.StatusCode.FAILED_PRECONDITION
                    assert (
                        dict(error.trailing_metadata())["x-error-code"]
                        == "A7E3F1B2-9C4D-4E8A-B5F6-2D1A3C7E9F04"
                    )
                    return False

            with ThreadPoolExecutor(2) as pool:
                assert sum(pool.map(change_password, ["fixture3", "fixture5"])) == 1
            assert sql(db, 'SELECT "SecurityStateVersion" FROM "UserPasswords"') == "6"
            assert sql(db, 'SELECT count(*) FROM "PendingNotifications" WHERE "Type"=8') == "2"
            password_notice = json.loads(
                sql(db, 'SELECT "PayloadJson" FROM "PendingNotifications" WHERE "Type"=8 LIMIT 1')
            )
            assert set(password_notice) == {"ip", "devicename", "os", "appname", "datetime"}
            sql(db, 'DELETE FROM "UserPasswords" WHERE "UserId"=1')
            sql(db, 'DELETE FROM "WebAuthnCredentials" WHERE "UserId"=1')
            call(change, active, password="fixture4")
            assert sql(db, 'SELECT "SecurityStateVersion" FROM "UserPasswords"') == "1"
            assert sql(db, 'SELECT count(*) FROM "PendingNotifications" WHERE "Type"=8') == "2"
            reset = "ResetPassword"
            metadata = [
                (name, base64.b64encode(b"test").decode())
                for name in ("x-device-name", "x-os-name", "x-app-name", "x-app-version")
            ]

            def request_reset(status=None, **login):
                started = time.perf_counter()
                result = call(reset, None, status, extra=metadata, otp_type=2, **login)
                if status is None:
                    assert time.perf_counter() - started >= 0.095
                return result

            assert (
                call(reset, None, "FAILED_PRECONDITION", otp_type=1)["x-error-code"]
                == "803B632C-4457-4B05-9435-9C3DD0F41E00"
            )
            assert (
                request_reset("FAILED_PRECONDITION", username=" ")["x-error-code"]
                == "55872FA3-4F77-4C5A-B471-C25699BA20C0"
            )
            for count in range(4):
                call(
                    reset, None, "FAILED_PRECONDITION", username="fixture", otp_type=2, extra=metadata[:count]
                )
            assert uuid.UUID(request_reset(username="missing").reset_id)
            assert sql(db, 'SELECT count(*) FROM "ResetPasswords"') == "0"
            sql(db, 'ALTER TABLE "PendingNotifications" ADD CONSTRAINT reject_reset CHECK ("Type"<>4)')
            request_reset("UNKNOWN", username="fixture")
            assert sql(db, 'SELECT count(*) FROM "ResetPasswords"') == "0"
            sql(db, 'ALTER TABLE "PendingNotifications" DROP CONSTRAINT reject_reset')
            sql(db, """DELETE FROM "AuthAttemptCounters" WHERE "Key"='reset-mail-cooldown:1'""")
            issued = request_reset(email=" fixture@example.invalid ").reset_id
            assert uuid.UUID(issued)
            assert request_reset(username="fixture").reset_id == issued
            assert sql(db, 'SELECT count(*) FROM "ResetPasswords"') == "1"
            assert sql(db, 'SELECT count(*) FROM "PendingNotifications" WHERE "Type"=4') == "1"
            assert (
                sql(
                    db,
                    """SELECT count(*) FROM "ResetPasswords" r JOIN "PendingNotifications" p ON r."UserId"=p."UserId"
                WHERE p."Type"=4 AND p."PayloadJson"::jsonb->>'confirmation_code'=r."OtpCode" AND length(r."OtpCode")=6
                AND r."ExpiresAt"-r."CreatedAt"=interval '5 minutes' AND NOT r."IsApproved" AND r."OtpAttempts"=0""",
                )
                == "1"
            )
            sql(db, 'UPDATE "ResetPasswords" SET "OtpAttempts"=5')
            assert request_reset(username="fixture").reset_id != issued
            sql(
                db,
                """DELETE FROM "AuthAttemptCounters" WHERE "Key"='reset-mail-cooldown:1';
                UPDATE "AuthAttemptCounters" SET "Count"=5 WHERE "Key"='reset-mail-hourly:1'""",
            )
            assert request_reset(username="fixture").reset_id != issued
            assert sql(db, 'SELECT count(*) FROM "PendingNotifications" WHERE "Type"=4') == "1"
            for _ in range(4):
                assert uuid.UUID(request_reset(username="missing").reset_id)
            limit = request_reset("FAILED_PRECONDITION", username="fixture")
            assert 0 < int(limit["x-retry-after-seconds"]) <= 3600
            from accounts import check_accounts

            check_accounts(call, sql, db, metadata)
            check_registration_policy(call, metadata, policy)
            from auth import check_auth

            check_auth(call, sql, db, metadata, legacy, password, secret)
            token = signer.user(1)
            # A stalled Users call must not delay revocation checks by other services.
            with ThreadPoolExecutor(4) as pool:
                pending = [pool.submit(call, "GetActiveSessions", token) for _ in range(4)]
                try:
                    blocked.wait()
                    assert call(feed, service).sessions
                    assert call(issue, None, credential="fixture=key", target_service=1, timeout=1).token
                    call("Logout", token, "DEADLINE_EXCEEDED", timeout=0.1)
                finally:
                    release.set()
                for future in pending:
                    assert future.result().sessions
            sessions = call("GetActiveSessions", token).sessions
            assert not deleted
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
            call(refresh, None, "FAILED_PRECONDITION", refresh_token="fresh")
            call(otp, issued_user.value, "UNAUTHENTICATED")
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
            if mailbox:
                check_outbox(mailbox, sql, db)
            server.stop(0).wait()
            error = call(add, signer.user(1, "other"), "UNKNOWN", permission_token="unused")
            assert error["x-error-code"] == unexpected
            assert len(call("GetActiveSessions", signer.user(1, "other")).sessions) == 1
            confirm_reset = "ConfirmResetPassword"
            reset_code = sql(db, 'SELECT "OtpCode" FROM "ResetPasswords"')

            def confirm(status=None, code=reset_code, **kw):
                return call(confirm_reset, None, status, extra=metadata, reset_id=issued, otp_code=code, **kw)

            assert confirm("FAILED_PRECONDITION")["x-error-code"] == "803B632C-4457-4B05-9435-9C3DD0F41E00"
            sql(db, 'UPDATE "ResetPasswords" SET "OtpAttempts"=0')
            assert (
                confirm("FAILED_PRECONDITION", code="bad")["x-error-code"]
                == "803B632C-4457-4B05-9435-9C3DD0F41E00"
            )
            assert confirm("FAILED_PRECONDITION")["x-otp-method"] == "authenticator"
            sql(db, 'UPDATE "AuthUserProperties" SET "OtpEnabled"=false WHERE "UserId"=1')
            assert confirm("FAILED_PRECONDITION")["x-error-code"] == "C806D28E-4F95-4EE7-86A8-8CAB6125730A"
            sql(db, 'UPDATE "ResetPasswords" SET "OtpAttempts"=0')
            sql(db, 'ALTER TABLE "RevokedSessions" DROP CONSTRAINT "RevokedSessions_DeviceId_check"')
            sql(db, 'INSERT INTO "WebAuthnCredentials" ("UserId") VALUES (1)')
            sql(
                db,
                'ALTER TABLE "PendingNotifications" ADD CONSTRAINT reject_change CHECK ("Type"<>8) NOT VALID',
            )
            confirm("UNKNOWN", new_password="reset1")
            assert sql(db, 'SELECT "IsApproved" FROM "ResetPasswords"') == "f"
            assert sql(db, 'SELECT count(*) FROM "RefreshTokens" WHERE "UserId"=1') == "1"
            sql(db, 'ALTER TABLE "PendingNotifications" DROP CONSTRAINT reject_change')
            prior_device = sql(db, 'SELECT "DeviceId" FROM "RefreshTokens" WHERE "UserId"=1')
            metadata.append(("x-device-id", base64.b64encode(prior_device.encode()).decode()))
            pair = confirm(new_password="reset1", revoke_other_sessions=False, reset_passkeys=False)
            assert len(pair.refresh_token.value) == 43
            assert sql(db, 'SELECT count(*) FROM "RefreshTokens" WHERE "UserId"=1') == "2"
            assert sql(db, 'SELECT count(*) FROM "WebAuthnCredentials" WHERE "UserId"=1') == "1"
            assert (
                confirm("FAILED_PRECONDITION", new_password="reset2")["x-error-code"]
                == "BE708516-BF40-44F9-A6D1-A7F30AB02BED"
            )
            sql(db, 'UPDATE "ResetPasswords" SET "IsApproved"=false,"OtpAttempts"=0')
            assert (
                confirm("FAILED_PRECONDITION", new_password="reset1")["x-error-code"]
                == "730737E2-64C9-492B-BE0C-459191C13F76"
            )
            latest = confirm(new_password="reset2")
            assert sql(db, 'SELECT count(*) FROM "WebAuthnCredentials" WHERE "UserId"=1') == "0"
            assert sql(db, 'SELECT count(*) FROM "RefreshTokens" WHERE "UserId"=1') == "1"
            call(otp, pair.access_token.value, "UNAUTHENTICATED")
            call(otp, latest.access_token.value)
            # The first lost connection may fail. Other workers must discard their idle
            # sockets before attempting the next request, without replaying a write.
            call(feed, service)
            run("pg_ctl", "-D", d, "-m", "fast", "-l", Path(td) / "log", "-w", "restart")
            try:
                call(feed, service)
            except grpc.RpcError as error:
                assert error.code() == grpc.StatusCode.UNKNOWN
            for _ in range(4):
                call(otp, latest.access_token.value)
            call(feed, service)
            call(begin, None, extra=(("x-real-ip", "192.0.2.55"),))
            assert sql(db, """SELECT "Count" FROM "AuthAttemptCounters"
                              WHERE "Key"='webauthn-ip:ip:192.0.2.55'""") == "1"
            if linux_helper:
                (Path(td) / "alive.stop").touch()
                time.sleep(0.4)
            crypto.terminate()
            crypto.wait(timeout=5)
            call(issue, None, "UNAVAILABLE", credential="fixture=key", target_service=1)
            assert proc.wait(timeout=5) != 0
            print("Identity contract passed")
        finally:
            if mailbox:
                mailbox.close()
            alive.unlink()
