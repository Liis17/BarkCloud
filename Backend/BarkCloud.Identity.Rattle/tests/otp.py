"""Exercise OTP enrollment and switching using the shared disposable Identity fixture."""

import base64
import hmac
import time


def _totp(secret):
    step = int(time.time()) // 30
    digest = hmac.digest(base64.b32decode(secret), step.to_bytes(8, "big"), "sha1")
    offset = digest[-1] & 15
    code = (int.from_bytes(digest[offset : offset + 4], "big") & 0x7FFFFFFF) % 1000000
    return f"{code:06d}"


def check_otp(call, sql, db, active, password):
    enable = "EnableOtpVerification"
    disable = "DisableOtpVerification"
    confirm = "ConfirmOtpVerification"
    invalid = "FAILED_PRECONDITION"
    bad_code = "803B632C-4457-4B05-9435-9C3DD0F41E00"
    headers = [
        (name, base64.b64encode(b"fixture").decode())
        for name in ("x-device-name", "x-os-name", "x-app-name", "x-app-version")
    ]

    def setup(kind, status=None, **kwargs):
        return call(enable, active, status, otp_type=kind, extra=headers, **kwargs)

    def current_mail():
        return sql(db, 'SELECT "LastEmailAuthCode" FROM "AuthUserProperties" WHERE "UserId"=1')

    def flags():
        status = call("ListOtpVerification", active)
        return status.authenticator_enabled, status.email_enabled

    # First setup starts without a properties row. A concurrent change of selection
    # during password verification must still reject the setup.
    sql(db, """
        CREATE TABLE otp_backup AS SELECT * FROM "AuthUserProperties" WHERE "UserId"=1;
        DELETE FROM "AuthUserProperties" WHERE "UserId"=1;
        CREATE FUNCTION select_email() RETURNS trigger LANGUAGE plpgsql AS $$
            BEGIN NEW."SelectedOtpType"=2; RETURN NEW; END $$;
        CREATE TRIGGER select_email BEFORE INSERT ON "AuthUserProperties"
            FOR EACH ROW EXECUTE FUNCTION select_email();
    """)
    assert setup(1, invalid, password=password)["x-error-code"] == "2C87D75D-F786-4BE8-B928-94C3EA4D7E72"
    sql(db, """
        DROP TRIGGER select_email ON "AuthUserProperties";
        DROP FUNCTION select_email();
        DELETE FROM "AuthUserProperties" WHERE "UserId"=1;
    """)
    first = setup(1, password=password)
    assert first.otp_code and flags() == (False, False)
    assert sql(db, 'SELECT "PendingOtpSecret" FROM "AuthUserProperties" WHERE "UserId"=1') == first.otp_code
    sql(db, """
        DELETE FROM "AuthUserProperties" WHERE "UserId"=1;
        INSERT INTO "AuthUserProperties" SELECT * FROM otp_backup;
        DROP TABLE otp_backup;
    """)

    sql(
        db,
        """UPDATE "AuthUserProperties" SET "OtpEnabled"=false,"EmailOtpEnabled"=false,
            "SelectedOtpType"=0,"OtpSecretGeneration"=2 WHERE "UserId"=1;
           DELETE FROM "AuthAttemptCounters" WHERE "Key"='otp:1'""",
    )
    call(enable, None, "UNAUTHENTICATED", otp_type=1)
    assert call(enable, active, invalid, otp_type=1)["x-error-code"] == "4E98408C-C969-4737-936B-A2AABB05B88D"
    assert setup(1, invalid, password="wrong")["x-error-code"] == "575B756F-A928-4646-A1C9-0BB6C31BA0D5"
    setup(2)
    code = current_mail()
    setup(2)
    assert code == current_mail() and flags() == (False, False)
    assert call(confirm, active, invalid, otp_code="invalid")["x-error-code"] == bad_code
    sql(db, 'ALTER TABLE "PendingNotifications" ADD CONSTRAINT reject_otp CHECK ("Type"<>9)')
    call(confirm, active, "UNKNOWN", otp_code=code)
    assert current_mail() == code and flags() == (False, False)
    sql(db, 'ALTER TABLE "PendingNotifications" DROP CONSTRAINT reject_otp')
    call(confirm, active, otp_code=code)
    assert flags() == (False, True)
    call(confirm, active, invalid, otp_code=code)

    challenge = setup(1, invalid, password=password)
    assert challenge["x-otp-method"] == "email" and challenge["x-otp-mail-status"] == "sent"
    assert 0 < int(challenge["x-otp-retry-after-seconds"]) <= 60
    assert setup(1, invalid, password=password)["x-otp-mail-status"] == "existing"
    setup(1, invalid, password=password, current_email_code="wrong")
    otp = setup(1, password=password, current_email_code=current_mail())
    assert len(base64.b32decode(otp.otp_code)) == 20
    assert base64.b64decode(otp.otp_qr, validate=True).startswith(b"\x89PNG")
    assert flags() == (False, True)
    call(confirm, active, invalid, otp_code="invalid")
    used = _totp(otp.otp_code)
    call(confirm, active, otp_code=used)
    assert flags() == (True, True)
    assert call(disable, active, invalid, otp_type=1, otp_code=used)["x-error-code"] == bad_code
    assert setup(1, invalid, password=password, current_otp_code=used)["x-error-code"] == bad_code
    # Simulate a previously unconsumed time step without waiting for the next 30-second boundary.
    sql(db, 'UPDATE "AuthUserProperties" SET "LastAcceptedTotpStep"=NULL WHERE "UserId"=1')
    replacement = setup(1, password=password, current_otp_code=_totp(otp.otp_code))
    assert replacement.otp_code != otp.otp_code
    assert sql(db, 'SELECT "OtpSecret" FROM "AuthUserProperties" WHERE "UserId"=1') == otp.otp_code
    call(confirm, active, otp_code=_totp(replacement.otp_code))
    assert sql(db, 'SELECT "OtpSecretGeneration" FROM "AuthUserProperties" WHERE "UserId"=1') == "4"
    sql(db, 'UPDATE "AuthUserProperties" SET "LastAcceptedTotpStep"=NULL WHERE "UserId"=1')
    call(disable, active, otp_type=1, otp_code=_totp(replacement.otp_code))
    assert flags() == (False, True)
    challenge = call(disable, active, invalid, otp_type=2, password=password)
    assert challenge["x-otp-mail-status"] == "sent"
    call(disable, active, invalid, otp_type=2, password=password, current_email_code="invalid")
    call(disable, active, otp_type=2, password=password, current_email_code=current_mail())
    assert flags() == (False, False)
    assert sql(db, 'SELECT count(*) FROM "PendingNotifications" WHERE "Type"=9 AND "UserId"=1') == "5"
    sql(db, 'UPDATE "AuthUserProperties" SET "OtpEnabled"=true,"EmailOtpEnabled"=false WHERE "UserId"=1')
