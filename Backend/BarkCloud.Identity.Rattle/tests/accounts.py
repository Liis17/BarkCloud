"""Account RPC cases for the disposable Identity contract fixture."""

import hashlib
import json
import uuid
from concurrent.futures import ThreadPoolExecutor

import grpc

_DRAFT = "91D75288-8314-4658-AA0E-EC1D01779D58"
_INVALID_PASSWORD = "575B756F-A928-4646-A1C9-0BB6C31BA0D5"
_WRONG = "4396D597-D605-4040-AF0F-D9168F0CA034"
_MISSING = "56D9BB63-DA40-40DE-9C56-7487A1A437D0"
_EXPIRED = "7AABF347-1210-4B14-A93B-2BA8574D74E7"
_OWNERS = {"join@example.invalid": 709, "other@example.invalid": 710}
_drafts = set()
_overrides = []


def handle_users(method, request, context, reply):
    if method == "ConfirmUser" and request.user_id in _OWNERS.values():
        return True
    if method not in ("AddDraftUser", "OverrideDraftUser", "FindByLogin") or request.email not in _OWNERS:
        return False
    owner = _OWNERS[request.email]
    if method == "FindByLogin":
        reply.user.id = owner
    else:
        assert request.username == ("joiner" if owner == 709 else "other")
        assert request.first_name == "Ada" and request.last_name == "Test"
        if method == "AddDraftUser":
            if owner in _drafts:
                context.set_trailing_metadata((("x-error-code", _DRAFT),))
                context.abort(grpc.StatusCode.FAILED_PRECONDITION, "Existing draft")
            _drafts.add(owner)
        else:
            _overrides.append(owner)
        reply.user_id = owner
    return True


def check_accounts(call, sql, db, metadata, email_enabled=True):
    _drafts.clear()
    _overrides.clear()
    sql(
        db,
        """CREATE TABLE "ConfirmationCodes" ("Id" uuid PRIMARY KEY, "OwnerId" bigint,
        "Expires" timestamptz NOT NULL, "Type" integer NOT NULL, "Attempts" integer NOT NULL, "Value" text NOT NULL)""",
    )
    protected = dict(
        first_name=" Ada ", last_name=" Test ", username=" joiner ", email=" join@example.invalid "
    )
    legacy = dict(first_name="Ada", last_name="Test", username="other", email="other@example.invalid")
    password = "joinfixture!é"
    create = "CreateAccountWithPassword"
    confirm = "ConfirmAccountWithPassword"

    def invoke(method, status=None, **kwargs):
        return call(method, None, status, extra=metadata, **kwargs)

    def failed(method, **kwargs):
        return invoke(method, "FAILED_PRECONDITION", **kwargs)["x-error-code"]

    assert failed(create, initial_password="short", **protected) == _INVALID_PASSWORD
    assert failed(confirm, initial_password="bad") == _INVALID_PASSWORD
    assert failed("CreateAccount", username=" ", email="x") == "84EC96DA-2A1A-499E-ACED-C1444E07E0E6"
    assert (
        call(create, None, "FAILED_PRECONDITION", initial_password=password, **protected)["x-error-code"]
        == "4E98408C-C969-4737-936B-A2AABB05B88D"
    )
    assert failed("ConfirmAccount", code_id=str(uuid.uuid4()), code_value="x") == _MISSING
    if email_enabled:
        sql(db, 'ALTER TABLE "PendingNotifications" ADD CONSTRAINT reject_draft CHECK ("Type"<>1)')
        invoke(create, "UNKNOWN", initial_password=password, **protected)
        assert sql(db, 'SELECT count(*) FROM "ConfirmationCodes"') == "0"
        sql(db, 'ALTER TABLE "PendingNotifications" DROP CONSTRAINT reject_draft')
        assert (
            failed(create, initial_password=password, **protected) == "8F2B6D41-5A93-4C7E-B0D8-1E4A7C9F3B26"
        )
        recipient = hashlib.sha256(protected["email"].strip().lower().encode()).hexdigest().upper()
        sql(
            db,
            f"""UPDATE "AuthAttemptCounters" SET "WindowEndsAt"=now() WHERE "Key"='register-mail-cooldown:{recipient}'""",
        )
    start = invoke(create, initial_password=password, **protected)
    other = invoke("CreateAccount", initial_password="ignore", **legacy)
    if email_enabled:
        assert _overrides == [709]
        assert uuid.UUID(start.code_id) and uuid.UUID(other.code_id)
        assert not start.refresh_token.value
        assert sql(db, 'SELECT count(*) FROM "UserPasswords" WHERE "UserId"=709') == "0"

        def read_code(owner):
            payload = json.loads(
                sql(
                    db,
                    f'SELECT "PayloadJson" FROM "PendingNotifications" WHERE "Type"=1 AND "UserId"={owner}',
                )
            )
            code = payload["confirmation_code"]
            assert len(code) == 6 and code.isdigit()
            assert (
                sql(
                    db,
                    f"""SELECT "Value" FROM "ConfirmationCodes" WHERE "OwnerId"={owner} AND "Type"=1
                AND "Expires">now()+interval '5 hours 59 minutes'""",
                )
                == code
            )
            return code

        code = read_code(709)
        other_code = read_code(710)
        assert failed(confirm, initial_password=password, code_id=start.code_id, code_value="wrong") == _WRONG
        sql(db, 'ALTER TABLE "PendingNotifications" ADD CONSTRAINT reject_welcome CHECK ("Type"<>6)')
        invoke(confirm, "UNKNOWN", code_id=start.code_id, code_value=code, initial_password=password)
        assert sql(db, 'SELECT "Attempts" FROM "ConfirmationCodes" WHERE "OwnerId"=709') == "2"
        assert sql(db, 'SELECT count(*) FROM "RefreshTokens" WHERE "UserId"=709') == "0"
        assert sql(db, 'SELECT count(*) FROM "UserPasswords" WHERE "UserId"=709') == "0"
        sql(db, 'ALTER TABLE "PendingNotifications" DROP CONSTRAINT reject_welcome')
        result = call(confirm, None, extra=[*metadata, ("x-device-id", "")],
                      code_id=start.code_id, code_value=code, initial_password=password)
        assert len(result.refresh_token.value) == 43
        assert sql(db, 'SELECT "DeviceId" FROM "RefreshTokens" WHERE "UserId"=709') == "test"
        assert call("CreateToken", None, refresh_token=result.refresh_token.value).access_token.value
        assert failed(confirm, code_id=start.code_id, code_value=code, initial_password=password) == _MISSING
        sql(db, 'UPDATE "ConfirmationCodes" SET "Expires"=now() WHERE "OwnerId"=710')
        assert failed("ConfirmAccount", code_id=other.code_id, code_value=other_code) == _EXPIRED
        sql(
            db,
            """UPDATE "ConfirmationCodes" SET "Expires"=now()+interval '1 hour',"Attempts"=5 WHERE "OwnerId"=710""",
        )
        assert failed("ConfirmAccount", code_id=other.code_id, code_value=other_code) == _WRONG
        sql(db, 'UPDATE "ConfirmationCodes" SET "Attempts"=0 WHERE "OwnerId"=710')

        def compete(_):
            try:
                return invoke(
                    "ConfirmAccount", code_id=other.code_id, code_value=other_code, initial_password=password
                ).refresh_token.value
            except grpc.RpcError as error:
                assert error.code() == grpc.StatusCode.FAILED_PRECONDITION
                assert dict(error.trailing_metadata())["x-error-code"] in (_MISSING, _WRONG)
                return None

        with ThreadPoolExecutor(2) as pool:
            assert len([value for value in pool.map(compete, range(2)) if value]) == 1
        assert (
            sql(db, 'SELECT count(*) FROM "PendingNotifications" WHERE "Type"=6 AND "UserId" IN (709,710)')
            == "2"
        )
    else:
        assert not start.code_id and not other.code_id
        assert len(start.refresh_token.value) == len(other.refresh_token.value) == 43
        assert sql(db, 'SELECT count(*) FROM "ConfirmationCodes"') == "0"
    assert sql(db, 'SELECT count(*) FROM "UserPasswords" WHERE "UserId"=710') == "0"
    assert sql(db, 'SELECT "SecurityStateVersion" FROM "UserPasswords" WHERE "UserId"=709') == "1"
    assert failed("CreateAccount", **protected) == _DRAFT
    assert failed(create, initial_password="incorrect", **protected) == "21BFB9B5-C377-45D1-9B15-6B7F3432B397"
    assert sql(db, """SELECT "Count" FROM "AuthAttemptCounters" WHERE "Key"='login:709'""") == "1"
    recovered = invoke(create, initial_password=password, **protected)
    assert len(recovered.refresh_token.value) == 43 and not recovered.code_id
    assert sql(db, """SELECT count(*) FROM "AuthAttemptCounters" WHERE "Key"='login:709'""") == "0"
    assert sql(db, 'SELECT count(*) FROM "RefreshTokens" WHERE "UserId"=709') == "2"
    assert sql(db, 'SELECT count(*) FROM "RefreshTokens" WHERE "UserId"=710') == "1"


def registration_policy(contracts):
    """The test server shares the Users loopback port."""
    api = "barkcloud.configuration.ConfigurationApi"
    _, req, res = contracts.method(api, "GetConfiguration")
    policy = {"value": None}

    def handle(request, context):
        assert request.service_id == 1
        assert dict(context.invocation_metadata())["x-config-access-key"] == "test-configuration"
        value = policy["value"]
        if value == "offline":
            context.abort(grpc.StatusCode.UNAVAILABLE, "Configuration fixture")
        response = res()
        if value is not None:
            response.configurations.add(section="FEATURES", key="registrationEnabled", value=value)
        return response

    handler = grpc.unary_unary_rpc_method_handler(handle, req.FromString, res.SerializeToString)
    return policy, grpc.method_handlers_generic_handler(api, {"GetConfiguration": handler})


def check_registration_policy(call, metadata, policy):
    def confirm():
        result = call(
            "ConfirmAccount", None, "FAILED_PRECONDITION", extra=metadata, code_id=str(uuid.uuid4())
        )
        return result["x-error-code"]

    disabled = "C46C2E13-9838-4935-A88F-D6E0F62F4D23"
    for value in ("false", "offline", "invalid"):
        policy["value"] = value
        assert confirm() == disabled
    policy["value"] = None
    assert confirm() == _MISSING
    policy["value"] = "false"
    result = call(
        "CreateAccount",
        None,
        "FAILED_PRECONDITION",
        extra=metadata,
        username="joiner",
        email="join@example.invalid",
    )
    assert result["x-error-code"] == disabled
    policy["value"] = "true"
    assert confirm() == _MISSING
