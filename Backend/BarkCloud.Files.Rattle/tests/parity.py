"""Makes the same calls to the service in .NET and to the one in Rattle, and compares the answers and the databases.

    python parity.py SETTINGS [CASE..]

SETTINGS is a file of JSON:
`{"protoc": "..", "folder": "of the keys", "psql": "..", "sides": [{"grpc": "host:port", "http": "http://host:port",
"database": "postgresql://.."}, ..]}` with .NET first. The databases are for tests only: every case empties them.
"""

import datetime
import difflib
import importlib
import json
import re
import subprocess
import sys
import uuid

import grpc
from google.protobuf.json_format import MessageToDict

import common

CASES = ["cloud", "sharing", "folders", "music", "search", "uploads", "blobs", "archive"]
ID = re.compile(r"[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
TIME = re.compile(r"^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(\.\d+)?(Z|\+00:00)$")
TOKEN = re.compile(r"^[A-Za-z0-9_-]{22}$")
KEPT = ["__EFMigrationsHistory", "InboxState", "OutboxState", "OutboxMessage", "VideoTranscodeLeases"]


class Both:
    """The values that the two services gave for one thing."""

    def __init__(self, values):
        self.values = values

    def __getattr__(self, name):
        return Both([getattr(value, name) for value in self.values])

    def __getitem__(self, key):
        return Both([value[key] for value in self.values])

    def at(self, number):
        """A field of messages by its number."""
        return Both([value and getattr(value, value.DESCRIPTOR.fields_by_number[number].name) for value in self.values])

    def map(self, change):
        return Both([change(value) for value in self.values])


def side_of(value, side):
    if isinstance(value, Both):
        return value.values[side]
    if isinstance(value, (list, tuple)):
        return [side_of(item, side) for item in value]
    if isinstance(value, dict):
        return {key: side_of(item, side) for key, item in value.items()}
    return value


class Names:
    """Gives the random identifiers of a side names by the order in which they appeared."""

    def __init__(self):
        self.of = {}

    def name(self, value, is_new_unknown):
        if value.startswith("00000000-0000-"):
            return value
        if value not in self.of:
            if is_new_unknown:
                return "<unknown>"
            self.of[value] = f"<{len(self.of)}>"
        return self.of[value]


def normalize(value, names, is_unknown=False):
    if isinstance(value, dict):
        return {key: normalize(item, names, is_unknown) for key, item in value.items()}
    if isinstance(value, list):
        return [normalize(item, names, is_unknown) for item in value]
    if isinstance(value, float):
        return round(value, 5)
    if not isinstance(value, str):
        return value
    if TIME.match(value):
        at = datetime.datetime.fromisoformat(re.sub(r"\.\d+", "", value).replace("Z", "+00:00"))
        hours = (at - datetime.datetime.now(datetime.timezone.utc)).total_seconds() / 3600
        return f"<now {round(hours):+}h>" if hours > -20 and at.year < 2090 else value
    if TOKEN.match(value):
        return names.name(value, is_unknown)
    if value[:1] in ("{", "["):
        try:
            return normalize(json.loads(value), names, is_unknown)
        except ValueError:
            pass
    return ID.sub(lambda match: names.name(match.group(), is_unknown), value)


def seeded(number):
    """An identifier that is the same on both sides."""
    return str(uuid.UUID(int=number))


class Parity:
    def __init__(self, settings):
        self.settings = settings
        self.contracts = common.load(settings["protoc"])
        self.signer = common.Signer(settings["folder"])
        self.sides = settings["sides"]
        self.clients = {}
        self.names = [Names(), Names()]
        self.failures = 0
        self.steps = 0

    def client(self, who, side):
        if (who, side) not in self.clients:
            token = self.signer.service() if who == "service" else self.signer.user(who)
            self.clients[who, side] = common.Client(self.contracts, self.sides[side]["grpc"], token)
        return self.clients[who, side]

    @staticmethod
    def of(value, side):
        return side_of(value, side)

    def check(self, title, values, is_unknown=False):
        self.steps += 1
        texts = [
            json.dumps(normalize(value, names, is_unknown), ensure_ascii=False, indent=1, sort_keys=True)
            for value, names in zip(values, self.names)
        ]
        if texts[0] != texts[1]:
            self.failures += 1
            print(f"DIFFERS: {title}")
            lines = difflib.unified_diff(texts[0].splitlines(), texts[1].splitlines(), ".NET", "Rattle", lineterm="", n=4)
            print("\n".join(list(lines)[:60]))
        elif self.settings.get("verbose"):
            print(f"same: {title}\n{texts[0]}")

    def call(self, who, service, name, order=None, /, **fields):
        """Calls a method as a user or as a service. `order` changes answers whose order means nothing."""
        answers, shown = [], []
        for side in (0, 1):
            try:
                answer = self.client(who, side).call(service, name, **side_of(fields, side))
                view = MessageToDict(answer, preserving_proto_field_name=True)
                if order:
                    order(view)
            except grpc.RpcError as error:
                answer = None
                trailers = {key: value for key, value in error.trailing_metadata() or () if key not in ("date", "server", "content-length")}
                view = {"code": str(error.code()), "message": error.details(), "trailers": trailers}
            answers.append(answer)
            shown.append(view)
        self.check(f"{name} {side_of(fields, 1)}", shown)
        return Both(answers)

    def raw(self, who, service, name, order=None, /, **numbers):
        """Calls a method with fields that are named by their numbers, as `f1=..`."""
        _, request, _ = self.contracts.method(f"barkcloud.files.{service}", name)
        fields = {request.DESCRIPTOR.fields_by_number[int(key[1:])].name: value for key, value in numbers.items()}
        return self.call(who, service, name, order, **fields)

    def pages(self, who, service, name, cursor, following=(2, 3), order=None, **numbers):
        """Walks through all pages of a list. The numbers of the fields that lead on are of the request and of the answer."""
        for _ in range(30):
            answer = self.raw(who, service, name, order, **numbers)
            if None in answer.values or not all(answer.at(following[-1]).values):
                return
            for asked, given in zip(cursor, following):
                numbers[f"f{asked}"] = answer.at(given)

    def sql(self, side, text):
        command = [self.settings["psql"], "-X", "-q", "-At", "-v", "ON_ERROR_STOP=1", "-d", self.sides[side]["database"], "-f", "-"]
        result = subprocess.run(command, input=text.encode(), capture_output=True, env={"PGCLIENTENCODING": "UTF8", "SYSTEMROOT": "C:\\Windows"})
        if result.returncode:
            raise RuntimeError(result.stderr.decode(errors="replace"))
        return result.stdout.decode()

    def run_sql(self, text):
        for side in (0, 1):
            self.sql(side, text)

    def insert(self, table, **columns):
        def show(value):
            if value is None:
                return "NULL"
            if isinstance(value, (bool, int, float)):
                return str(value)
            if isinstance(value, list):
                return "ARRAY[" + ",".join(show(item) for item in value) + "]::" + ("text[]" if value and isinstance(value[0], str) else "bigint[]")
            return "'" + str(value).replace("'", "''") + "'"

        names = ", ".join(f'"{name}"' for name in columns)
        return f'INSERT INTO "{table}" ({names}) VALUES ({", ".join(show(value) for value in columns.values())});\n'

    def tables(self):
        return self.sql(0, "SELECT table_name FROM information_schema.tables WHERE table_schema = 'public' ORDER BY 1").split()

    def empty(self):
        names = ", ".join(f'"{name}"' for name in self.tables() if name not in KEPT)
        self.run_sql(f"TRUNCATE {names} CASCADE;")
        self.names = [Names(), Names()]

    def compare_tables(self, title, tables=None, without=()):
        for table in tables or [name for name in self.tables() if name not in KEPT]:
            rows = []
            for side in (0, 1):
                lines = self.sql(side, f"SET TIME ZONE 'UTC'; SELECT to_jsonb(t) FROM \"{table}\" t").splitlines()
                read = [normalize(json.loads(line), self.names[side], True) for line in lines]
                for row in read:
                    for column in without:
                        row.pop(column, None)
                rows.append(sorted(read, key=lambda row: json.dumps(row, sort_keys=True)))
            self.check(f"{title}: table {table}", rows)


def main():
    settings = json.load(open(sys.argv[1], encoding="utf-8"))
    parity = Parity(settings)
    for case in sys.argv[2:] or CASES:
        parity.empty()
        importlib.import_module(f"parity_{case}").run(parity)
        print(f"{case}: done, {parity.steps} comparisons so far, {parity.failures} differ")
    sys.exit(1 if parity.failures else 0)


if __name__ == "__main__":
    main()
