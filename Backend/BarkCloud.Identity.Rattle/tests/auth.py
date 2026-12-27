"""Auth and FastAuth against the disposable Identity fixture."""

import base64
import hmac
import json
import time
from concurrent.futures import ThreadPoolExecutor

import grpc


def check_service_token_under_load(call, sql, db, hashed, password):
    # All four Auth workers must reach BCrypt. A successful password check asks for OTP.
    headers = [
        (name, base64.b64encode(b"fixture").decode())
        for name in ("x-device-name", "x-os-name", "x-app-name", "x-app-version")
    ]
    sql(db, f"""UPDATE "UserPasswords" SET "PasswordHash"='{hashed}' WHERE "UserId"=1""")
    with ThreadPoolExecutor(4) as pool:
        started = time.perf_counter()
        auth = [
            pool.submit(call, "Auth", None, "FAILED_PRECONDITION", extra=headers,
                        username="fixture", password=password)
            for _ in range(4)
        ]
        while sql(db, """SELECT "Count" FROM "AuthAttemptCounters" WHERE "Key"='login:1'""") != "4":
            assert time.perf_counter() - started < 4, "Auth did not reach password verification"
        before = time.perf_counter()
        assert call("GetServiceToken", None, credential="fixture=key", target_service=1).token
        latency = time.perf_counter() - before
        completed = sum(f.done() for f in auth)
        for future in auth:
            assert future.result()["x-otp-method"] == "authenticator"
        print(f"GetServiceToken {latency*1000:.1f} ms, completed Auth {completed}/4, "
              f"batch {(time.perf_counter()-started)*1000:.1f} ms")
        assert completed == 0
    sql(db, """DELETE FROM "AuthAttemptCounters" WHERE "Key" IN ('login:1','auth-ip:ip:127.0.0.1');
               UPDATE "UserPasswords" SET "PasswordHash"=NULL WHERE "UserId"=1""")


def check_auth(call, sql, db, metadata, legacy, password, secret):
    device = "auth-contract"
    headers = [*metadata, ("x-device-id", base64.b64encode(device.encode()).decode())]
    denied = "FAILED_PRECONDITION"
    invalid = "21BFB9B5-C377-45D1-9B15-6B7F3432B397"
    invalid_otp = "803B632C-4457-4B05-9435-9C3DD0F41E00"
    account_lock = "3C8E5A17-6D42-4B90-A1F3-7E2B9D0C4A58"

    def login(status=None, pwd=password, code="", **account):
        return call(
            "Auth",
            None,
            status,
            extra=headers,
            password=pwd,
            otp_code=code,
            **(account or {"username": "fixture"}),
        )

    def query(stmt):
        return sql(db, stmt)

    call("FastAuth", None, "UNIMPLEMENTED")
    assert login(denied, username=" ")["x-error-code"] == "55872FA3-4F77-4C5A-B471-C25699BA20C0"
    assert login(denied, pwd="")["x-error-code"] == invalid
    for count in range(4):
        call("Auth", None, denied, username="fixture", password=password, extra=metadata[:count])
    assert login(denied, username="missing")["x-error-code"] == invalid
    query(f"""
      CREATE TABLE auth_backup AS SELECT * FROM "AuthUserProperties" WHERE "UserId"=1;
      CREATE TABLE auth_password_backup AS SELECT "PasswordHash" FROM "UserPasswords" WHERE "UserId"=1;
      CREATE TABLE auth_notice_backup AS SELECT "Id" FROM "PendingNotifications";
      CREATE TABLE auth_limit_backup AS SELECT * FROM "AuthAttemptCounters" WHERE "Key" IN ('login:1','otp:1','failed-login-mail:1');
      DELETE FROM "AuthAttemptCounters" WHERE "Key" IN ('login:1','otp:1','failed-login-mail:1');
      UPDATE "UserPasswords" SET "PasswordHash"='{legacy}' WHERE "UserId"=1;
      UPDATE "AuthUserProperties" SET "OtpEnabled"=false,"EmailOtpEnabled"=false,"LastAcceptedTotpStep"=NULL,
          "OtpSecret"='{base64.b32encode(secret).decode()}',"OtpSecretGeneration"=3 WHERE "UserId"=1;
    """)
    for _ in range(2):
        assert login(denied, pwd="bad")["x-error-code"] == invalid
    assert (
        query(
            'SELECT count(*) FROM "PendingNotifications" WHERE "Type"=5 AND "Id" NOT IN (SELECT * FROM auth_notice_backup)'
        )
        == "1"
    )
    assert query("""SELECT "Count" FROM "AuthAttemptCounters" WHERE "Key"='login:1'""") == "2"
    query("""UPDATE "AuthAttemptCounters" SET "Count"=10 WHERE "Key"='login:1'""")
    assert login(denied, email="fixture@example.invalid")["x-error-code"] == account_lock
    query("""UPDATE "AuthAttemptCounters" SET "WindowEndsAt"=now() WHERE "Key"='login:1'""")
    session = login(email=" fixture@example.invalid ")
    assert session.access_token.value and len(session.refresh_token.value) == 43
    assert query("""SELECT count(*) FROM "AuthAttemptCounters" WHERE "Key"='login:1'""") == "0"
    query('UPDATE "AuthUserProperties" SET "EmailOtpEnabled"=true WHERE "UserId"=1')
    first = login(denied)
    assert first["x-otp-method"] == "email" and first["x-otp-mail-status"] == "sent"
    assert 1 <= int(first["x-otp-retry-after-seconds"]) <= 60
    assert login(denied)["x-otp-mail-status"] == "existing"
    notice = json.loads(
        query(
            'SELECT "PayloadJson" FROM "PendingNotifications" WHERE "Type"=3 AND "Id" NOT IN (SELECT * FROM auth_notice_backup)'
        )
    )
    code = notice["confirmation_code"]
    assert len(code) == 6 and code.isdigit()
    assert login(denied, code="bad")["x-error-code"] == invalid_otp
    query("""ALTER TABLE "PendingNotifications" ADD CONSTRAINT auth_fail CHECK ("Type"<>7) NOT VALID""")
    login("UNKNOWN", code=code)
    assert query('SELECT "EmailAuthCodeAttempts" FROM "AuthUserProperties" WHERE "UserId"=1') == "2"
    assert call("CreateToken", None, refresh_token=session.refresh_token.value).access_token.value
    query('ALTER TABLE "PendingNotifications" DROP CONSTRAINT auth_fail')

    def concurrent(_):
        try:
            return bool(login(code=code).refresh_token.value)
        except grpc.RpcError as error:
            assert error.code() == grpc.StatusCode.FAILED_PRECONDITION
            return False

    with ThreadPoolExecutor(2) as pool:
        assert sum(pool.map(concurrent, range(2))) == 1
    assert login(denied, code=code)["x-error-code"] == invalid_otp
    query('UPDATE "AuthUserProperties" SET "OtpEnabled"=true WHERE "UserId"=1')
    assert login(denied)["x-otp-method"] == "authenticator"
    assert login(denied, code="invalid")["x-error-code"] == invalid_otp
    step = int(time.time()) // 30
    digest = hmac.digest(secret, step.to_bytes(8, "big"), "sha1")
    offset = digest[-1] & 15
    totp = (int.from_bytes(digest[offset : offset + 4], "big") & 0x7FFFFFFF) % 1_000_000
    assert login(code=f"{totp:06d}").access_token.value
    assert login(denied, code=f"{totp:06d}")["x-error-code"] == invalid_otp
    query("""UPDATE "AuthAttemptCounters" SET "Count"=60 WHERE "Key"='auth-ip:ip:127.0.0.1'""")
    assert int(login(denied)["x-retry-after-seconds"]) > 0
    query("""
      DELETE FROM "RefreshTokens" WHERE "DeviceId"='auth-contract';
      DELETE FROM "PendingNotifications" WHERE "Id" NOT IN (SELECT * FROM auth_notice_backup);
      DELETE FROM "AuthAttemptCounters" WHERE "Key" IN ('login:1','otp:1','failed-login-mail:1','auth-ip:ip:127.0.0.1');
      INSERT INTO "AuthAttemptCounters" SELECT * FROM auth_limit_backup;
      UPDATE "UserPasswords" SET "PasswordHash"=(SELECT "PasswordHash" FROM auth_password_backup) WHERE "UserId"=1;
      DELETE FROM "AuthUserProperties" WHERE "UserId"=1;
      INSERT INTO "AuthUserProperties" SELECT * FROM auth_backup;
      DROP TABLE auth_backup,auth_password_backup,auth_notice_backup,auth_limit_backup;
    """)
