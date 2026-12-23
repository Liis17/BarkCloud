"""Паритет BarkCloud.Configuration (.NET) и BarkCloud.Configuration.Rattle.

Прогоняет один сценарий по всем RPC против каждого сервиса, нормализует время и случайные id
и сравнивает ответы, gRPC-статусы, трейлеры и итоговое содержимое БД. Каждому сервису нужна
своя только что созданная пустая БД.

  python -m grpc_tools.protoc -I../../../Shared/BarkCloud.Proto --python_out=. --grpc_python_out=. configuration_api.proto
  python parity.py --a 127.0.0.1:17003 --a-db <dsn> --b 127.0.0.1:17004 --b-db <dsn> [--psql psql]
"""
import argparse
import json
import re
import subprocess
import sys

import grpc
from google.protobuf import json_format

import configuration_api_pb2 as pb

SERVICE = "/barkcloud.configuration.ConfigurationApi/"
KEYS = {name: "k-" + name for name in ("identity", "users", "files", "torrent", "web", "notification")}
TABLES = {
    "GlobalSettings": '"Key"', "IdentitySettings": '"Key"', "UsersSettings": '"Key"',
    "NotificationSettings": '"Key"', "FilesSettings": '"Key"', "WebSettings": '"Key"',
    "TorrentSettings": '"Key"', "SettingsHistory": '"Id"', "ReservedNames": '"Name"',
    "StorageProfiles": '"ProfileId"', "StorageProfileRevisions": '"Id"', "StorageQuotaGroups": '"Name"',
    "StorageQuotaGroupBuckets": '"ServiceUrl","BucketName"', "__EFMigrationsHistory": '"MigrationId"',
}


class Target:
    def __init__(self, address):
        self.channel = grpc.insecure_channel(address)
        self.log = []
        self.ids = {}

    def normalize(self, value):
        if isinstance(value, dict):
            return {k: ("<time>" if k.endswith("_at") else self.normalize(v)) for k, v in value.items()}
        if isinstance(value, list):
            return [self.normalize(v) for v in value]
        if isinstance(value, str):
            return re.sub(r"grp-[0-9a-f]{32}", lambda m: self.ids.setdefault(m[0], f"grp-{len(self.ids)}"), value)
        return value

    def call(self, rpc, request=None, caller="web", response=None, raw_key=False, **fields):
        base = rpc.split("#")[0]
        request = request if request is not None else getattr(pb, base + "Request")(**fields)
        out = response or {
            "RollbackConfiguration": "UpdateConfigurationResponse", "ActivateStorageProfile": "UpdateConfigurationResponse",
            "DisableStorageRole": "UpdateConfigurationResponse", "RelocateStorageProfiles": "UpdateConfigurationResponse",
            "SaveStorageQuotaGroup": "UpdateConfigurationResponse", "DeleteStorageQuotaGroup": "UpdateConfigurationResponse",
        }.get(base, base + "Response")
        method = self.channel.unary_unary(
            SERVICE + base,
            request_serializer=lambda m: m if isinstance(m, bytes) else m.SerializeToString(),
            response_deserializer=getattr(pb, out, pb.GetReadinessResponse).FromString)
        metadata = [] if caller is None else [("x-config-access-key", caller if raw_key else KEYS[caller])]
        entry = {"rpc": rpc, "caller": caller, "request": self.normalize(repr(request))}
        try:
            reply = method(request, metadata=metadata, timeout=20)
            entry["reply"] = self.normalize(json_format.MessageToDict(reply, preserving_proto_field_name=True))
        except grpc.RpcError as error:
            reply = None
            entry["error"] = [error.code().name, error.details(),
                              {k: v for k, v in (error.trailing_metadata() or ()) if k == "x-error-code"}]
        self.log.append(entry)
        return reply


def scenario(t):
    c = t.call
    # Доступ
    for key in (None, *KEYS):
        c("GetReadiness", caller=key)
    c("GetReadiness", caller="wrong", raw_key=True)
    for key in KEYS:
        for service_id in (0, 1, 2, 3, 4, 5, 6, 7, -1):
            c("GetConfiguration", caller=key, service_id=service_id)
    for rpc in ("GetReservedNames", "GetAllConfigurations", "GetStorageProfiles", "GetConfigurationHistory",
                "UpdateConfiguration", "DeleteStorageQuotaGroup"):
        c(rpc, caller="files")
        c(rpc, caller="users")
    c("Missing", request=b"", caller="web")
    c("Missing", request=b"", caller="users")

    # Зарезервированные имена
    for name in ("Admin", "  ROOT ", "админ", "Ёж", "ADMIN", "", "   ", "o'brien", "a\\b", "x" * 3000):
        c("AddReservedName", name=name)
    for old, new in (("admin", "Moderator"), ("missing", "x"), ("root", "moderator"), ("root", "ROOT"),
                     ("root", ""), ("", "a"), ("ёж", "Ёжик")):
        c("UpdateReservedName", old_name=old, new_name=new)
    c("GetReservedNames")
    for name in ("Moderator", "moderator", "", "a\\b"):
        c("DeleteReservedName", name=name)
    c("GetReservedNames")

    # Настройки
    def update(section, key, value, service_id=0, by="tester", source="parity"):
        c("UpdateConfiguration", section=section, key=key, value=value, service_id=service_id,
          edited_by=by, edited_from=source)

    for value in ("90", " 0091 ", "+5", "-1", "0", "abc", "", "  ", "2147483648", "1.5", "1 2", "٣"):
        update("JwtSettings", "ExpiryMinutes", value)
    for value in ("TRUE", " False ", "1", "yes", ""):
        update("Features", "RegistrationEnabled", value)
    for value in ("http://seq:5341/", "https://seq///", "HTTP://Seq", "ftp://seq", "seq:5341", "/seq", "http://",
                  "http://a b", "https://пример.рф/", "http://[::1]:80/x", "http://host:99999", "//host/x", "http:/x",
                  "mailto:a@b", "http://user:pw@h/", "http:host"):
        update("Seq", "ServerUrl", value)
    for value in ("25", "0", "65535", "65536", "-3"):
        update("Email", "Port", value, 3)
    update("Email", "Host", " smtp.example.org ", 3, by="  Иван  ", source="")
    update("Email", "SenderEmail", "a@example.org", 3, by="")
    update("Email", "SenderPassword", "p<a>&\"'+\\", 3, by="   ")
    update("JwtSettings", "Issuer", "Файлы 😀")
    update("Features", "EmailEnabled", "true")
    update("RabbitMQ", "Password", "x", 1)
    update("RabbitMQ", "Host", "x", 1)
    update("JwtSettings", "Issuer", "x", 1)
    update("Nope", "Key", "x", 1)
    update("Nope", "", "x", 4)
    update("Nope", "", "x", 99)
    update("IdentityDb", "", "x", 1)
    c("GetConfiguration", service_id=0)
    for key, service_id in (("identity", 1), ("users", 2), ("notification", 3), ("files", 5), ("web", 6), ("torrent", 7)):
        c("GetConfiguration", caller=key, service_id=service_id)
    c("GetAllConfigurations")

    for section, key, service_id, count in (
            ("JwtSettings", "ExpiryMinutes", 0, 0), ("JwtSettings", "ExpiryMinutes", 0, 2),
            ("JwtSettings", "ExpiryMinutes", 0, -4), ("JwtSettings", "ExpiryMinutes", 0, 1000),
            ("JwtSettings", "ExpiryMinutes", 1, 5), ("Email", "SenderPassword", 3, 5), ("Nope", "x", 0, 1),
            ("JwtSettings", "ExpiryMinutes", 4, 1), ("JwtSettings", "ExpiryMinutes", 77, 1)):
        c("GetConfigurationHistory", section=section, key=key, service_id=service_id, count=count)
    for revision in (1, 3, 5, 0, -1, 999999, 7):
        c("RollbackConfiguration", revision_id=revision, edited_by="rb", edited_from="parity")
    c("GetConfigurationHistory", section="JwtSettings", key="ExpiryMinutes", service_id=0, count=100)

    # S3-профили
    def save(role, url="https://s3.example.org", access="ak", secret="sk", bucket="b1", **more):
        return c("SaveStorageProfile", role=role, service_url=url, access_key=access, secret_key=secret,
                 bucket_name=bucket, edited_by=more.pop("edited_by", "s3"), edited_from="parity", **more)

    c("GetStorageProfiles", caller="files", include_revisions=True)
    save("nope")
    save("images", is_legacy=True)
    save("user-avatars-old")
    save("images", url="", access="", secret="", bucket="")
    save("images", bucket="")
    save("images", url="not a url")
    save("images", url="ftp://x")
    save("images", url=" https://S3.example.org/ ", access=" ak ", bucket=" img ", region=" eu ")
    save("images", url="https://s3.example.org", bucket="img", secret="")
    save("images", url="https://s3.example.org", bucket="img", secret="", region="eu")
    save("images", url="https://s3.example.org", bucket="img", secret="sk2", region="eu")
    save("images", url="https://s3.example.org", bucket="img2", region="eu", edited_by="Пётр <x>&'\"+`\\ 😀")
    save("images", url="https://s3.example.org", bucket="img2", force_path_style=False)
    save("videos", url="https://s3.example.org", bucket="img2", access="other")
    save("videos", profile_id="images-v1")
    save("videos", profile_id="missing")
    save("user-avatars-old", url="https://old.example.org/", bucket="ava", is_legacy=True)
    save("user-avatars-old", url="https://old.example.org", bucket="ava", is_legacy=True, access="new")
    save("user-avatars-old", url="https://old.example.org", bucket="ava", is_legacy=True, access="new",
         confirm_legacy_mutation=True)
    save("user-avatars-old", url="https://old2.example.org", bucket="ava", is_legacy=True, access="new",
         confirm_legacy_mutation=True)
    save("cloud-files-old", url="https://old2.example.org", bucket="ava", is_legacy=True, is_r2=True, access="z")
    save("audio", url="https://old2.example.org", bucket="ava", access="new")
    save("audio", url="https://old2.example.org", bucket="ava", access="rotated")
    save("audio", url="https://old2.example.org", bucket="ava", access="rotated", confirm_legacy_mutation=True)
    save("previews", url="http://acc.r2.cloudflarestorage.com:8080/p/", bucket="r2", is_r2=True)
    for profile in ("images-v1", "images-v1", "missing", "user-avatars-old-v1", ""):
        c("ActivateStorageProfile", profile_id=profile, edited_by=" act ", edited_from="parity")
    for role in ("videos", "videos", "universal", "cloud-files-old", "nope"):
        c("DisableStorageRole", role=role, edited_by="", edited_from="parity")
    c("GetConfiguration", caller="files", service_id=5)
    c("GetStorageProfiles", include_revisions=True)

    # Перенос
    def relocate(source, bucket, ids, target, target_bucket, migration="m1", **more):
        destination = pb.StorageProfileItem(service_url=target, access_key="ra", secret_key="rs",
                                            bucket_name=target_bucket, **more)
        c("RelocateStorageProfiles", source_service_url=source, source_bucket_name=bucket, profile_ids=ids,
          destination=destination, migration_id=migration, edited_by="mig")

    c("RelocateStorageProfiles", source_service_url="x")
    relocate("https://s3.example.org", "img", ["images-v1"], "https://new.example.org", "n1", migration="")
    relocate("https://s3.example.org", "img", [], "https://new.example.org", "n1")
    relocate("https://s3.example.org", "img", ["images-v1"], "", "")
    relocate("https://s3.example.org", "img", ["images-v1"], "https://S3.example.org/", "img")
    relocate("https://s3.example.org", "img", ["images-v2"], "https://new.example.org", "n1")
    relocate("https://s3.example.org", "img", ["images-v1", "images-v1"], "https://new.example.org", "n1")
    relocate("https://s3.example.org", "img", ["images-v1"], "https://old2.example.org", "ava")
    relocate("bad url", "img", ["images-v1"], "https://new.example.org", "n1")
    relocate("https://s3.example.org", "img", ["images-v1"], "https://new.example.org", "n1", region=" r ")
    relocate("https://s3.example.org", "img", ["images-v1"], "https://new.example.org", "n1", region=" r ")
    relocate("https://s3.example.org", "img", ["images-v1"], "https://new.example.org", "n1", migration="m2")

    # Группы квот
    def group(name, value="1", unit="gb", buckets=(), id="", source=" parity "):
        return c("SaveStorageQuotaGroup", id=id, name=name, quota_value=value, quota_unit=unit,
                 buckets=[pb.StorageBucketRef(service_url=u, bucket_name=b) for u, b in buckets],
                 edited_by="q", edited_from=source)

    for value, unit in (("-1", "gb"), ("", "gb"), ("1.5", "tb"), ("1", "mb"), ("9999999999", "pb"), ("+1", "gb"),
                        ("99999999999999999999", "gb"), ("x", "nope")):
        group("G", value, unit)
    group("")
    group("  ")
    group("n" * 101)
    group("Ж" * 100, " 0 ", " GB ")
    group("Main", "2", "Tb", [("https://new.example.org/", "n1"), ("https://S3.EXAMPLE.org", " img2 ")])
    group("Main")
    group("Second", buckets=[("https://new.example.org", "n1")])
    group("Second", buckets=[("https://nowhere.example.org", "zzz")])
    group("Second", buckets=[("https://nowhere.example.org", "")])
    group("Second", buckets=[("bad", "n1")])
    group("Second", buckets=[("http://acc.r2.cloudflarestorage.com:8080/p", "r2"),
                             ("https://acc.r2.cloudflarestorage.com/p/", "r2")])
    group("Second", buckets=[("http://acc.r2.cloudflarestorage.com:8080/p", "r2")])
    group("Second", id="grp-missing")
    groups = {g.name: g.id for g in c("GetStorageProfiles").quota_groups}
    group("Main", id=groups.get("Second", ""))
    group("Main 2", "3", "gb", [("https://s3.example.org", "img2")], id=groups.get("Main", ""))
    c("GetStorageProfiles")
    c("DeleteStorageQuotaGroup", id=groups.get("Second", ""))
    c("DeleteStorageQuotaGroup", id="grp-missing")
    c("GetStorageProfiles", caller="files", include_revisions=True)


def database(target, psql, dsn):
    dump = {}
    for table, order in TABLES.items():
        sql = f'select coalesce(json_agg(row_to_json(t) order by {order}), \'[]\') from "{table}" t'
        out = subprocess.run([psql, dsn, "-X", "-A", "-t", "-c", sql], capture_output=True, check=True).stdout
        rows = json.loads(out.decode("utf-8"))
        for row in rows:
            for column in ("EditedAt", "ChangedAt", "CreatedAt"):
                if column in row:
                    row[column] = "<time>"
        dump[table] = target.normalize(rows)
    return dump


def main():
    parser = argparse.ArgumentParser()
    for side in "ab":
        parser.add_argument(f"--{side}", required=True)
        parser.add_argument(f"--{side}-db", required=True)
    parser.add_argument("--psql", default="psql")
    args = parser.parse_args()
    sys.stdout.reconfigure(encoding="utf-8")

    sides = []
    for address, dsn in ((args.a, args.a_db), (args.b, args.b_db)):
        target = Target(address)
        scenario(target)
        sides.append((target.log, database(target, args.psql, dsn)))

    failures = 0
    (log_a, db_a), (log_b, db_b) = sides
    for index, (left, right) in enumerate(zip(log_a, log_b)):
        if left != right:
            failures += 1
            print(f"#{index} {left['rpc']} caller={left['caller']} {left['request']!r:.400}")
            print("  A:", json.dumps(left.get("reply", left.get("error")), ensure_ascii=False)[:1500])
            print("  B:", json.dumps(right.get("reply", right.get("error")), ensure_ascii=False)[:1500])
    for table in TABLES:
        if db_a[table] != db_b[table]:
            failures += 1
            print(f"table {table} differs")
            for left, right in zip(db_a[table], db_b[table]):
                if left != right:
                    print("  A:", json.dumps(left, ensure_ascii=False)[:800])
                    print("  B:", json.dumps(right, ensure_ascii=False)[:800])
                    break
            else:
                print("  rows:", len(db_a[table]), len(db_b[table]))
    calls = len(log_a) if len(log_a) == len(log_b) else f"{len(log_a)}/{len(log_b)}"
    errors = sum("error" in entry for entry in log_a)
    print(f"calls: {calls} (gRPC errors expected: {errors}), tables: {len(TABLES)}, differences: {failures}")
    sys.exit(1 if failures or len(log_a) != len(log_b) else 0)


if __name__ == "__main__":
    main()
