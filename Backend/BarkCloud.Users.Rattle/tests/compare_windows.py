"""Compare Release binaries on Windows and WSL1 with two dedicated local RabbitMQ vhosts."""

import contextlib
import json
import os
import secrets
import subprocess as sp
import sys
import tempfile
import time
from collections import Counter
from pathlib import Path

import grpc
import parity
import pika

base = Path(__file__).resolve().parent
proto, binary = sys.argv[1:]
pg = Path(os.environ["PG_BIN"])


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
        "55826",
        "-U",
        "users_test",
        "-d",
        db,
        "-c",
        stmt,
    ).strip()


with tempfile.TemporaryDirectory() as td, contextlib.ExitStack() as stack:
    d = Path(td) / "data"
    parity.Signer(td)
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
        "users_test",
        "-A",
        "scram-sha-256",
        "--pwfile",
        f,
    )
    run("pg_ctl", "-D", d, "-o", "-h 127.0.0.1 -p 55826", "-l", Path(td) / "log", "-w", "start")
    stack.callback(run, "pg_ctl", "-D", d, "-w", "stop")
    os.environ["PGPASSWORD"] = pw

    def subscribe(vhost):
        mq = pika.BlockingConnection(pika.ConnectionParameters("127.0.0.1", virtual_host=vhost))
        stack.callback(mq.close)
        ch = mq.channel()
        q = ch.queue_declare(queue="", exclusive=True).method.queue
        for event in [
            "UserChangedName",
            "UserChangedUsername",
            "UserChangedBio",
            "UserChangedAvatar",
            "UserDeleted",
        ]:
            exchange = "BarkCloud.Shared.Queue.Users:" + event
            ch.exchange_declare(exchange, exchange_type="fanout", durable=True)
            ch.queue_bind(queue=q, exchange=exchange)
        return ch, q

    queues = []

    def start(name, args, **kwargs):
        log = stack.enter_context(open(Path(td) / ("bc-users-" + name + ".log"), "w"))
        p = sp.Popen(args, stdout=log, stderr=sp.STDOUT, **kwargs)

        def stop():
            if p.poll() is None:
                if name == "rt":
                    p.stdin.close()
                else:
                    p.terminate()
                p.wait(timeout=10)

        stack.callback(stop)
        return p

    jobs = []
    for i, db in enumerate(["net", "rt"]):
        sql("postgres", "CREATE DATABASE " + db)
        vhost = "users_test_" + db
        queues.append(subscribe(vhost))
        port = 57111 + i
        url = "http://127.0.0.1:" + str(port)
        pub = Path(td) / "jwt.pub"
        settings = {
            "UsersDb": f"Host=127.0.0.1;Port=55826;Username=users_test;Password={pw};Database={db}",
            "IdentityService:Host": url,
            "FilesService:Host": url,
            "JwtSettings:Issuer": "test-issuer",
            "JwtSettings:Audience": "test-audience",
            "JwtSettings:PublicKeyFile": str(pub)
            if not i
            else "/mnt/" + pub.drive[0].lower() + pub.as_posix()[2:],
            "ReservedNames:Usernames": " Admin , , Owner ",
            "RabbitMQ:Host": "127.0.0.1",
            "RabbitMQ:Username": "guest",
            "RabbitMQ:Password": "guest",
            "RabbitMQ:VirtualHost": vhost,
            "RunSettings:Port": str(57004 + i),
        }
        cfg = Path(td) / (db + ".json")
        cfg.write_text(json.dumps(dict(settings=settings, revoked=[1])))
        jobs.append(
            start("dep" + db, [sys.executable, "-B", base / "dependencies.py", proto, td, str(port), cfg])
        )
        grpc.channel_ready_future(grpc.insecure_channel("127.0.0.1:" + str(port))).result(timeout=12)
        env = dict(
            CONFIGURATION_SERVICE_URL=url,
            CONFIGURATION_ACCESS_KEY="isolated",
            SERVICE_CREDENTIAL="isolated",
            SERVICE_PORT=str(57004 + i),
        )
        if i == 0:
            jobs.append(
                start(
                    db,
                    ["dotnet", "BarkCloud.Users.dll"],
                    cwd=base.parents[1] / "BarkCloud.Users/bin/Release/net10.0",
                    env=dict(os.environ, **env),
                )
            )
        else:
            jobs.append(
                start(
                    db,
                    [
                        "wsl",
                        "-d",
                        "rattle",
                        "--exec",
                        "bash",
                        "-c",
                        "export "
                        + " ".join(k + "=" + v for k, v in env.items())
                        + '; "$1" & pid=$!; read -r line; kill $pid; wait $pid',
                        "bash",
                        binary,
                    ],
                    stdin=sp.PIPE,
                )
            )
    for port in [57004, 57005]:
        with grpc.insecure_channel(f"127.0.0.1:{port}") as c:
            ready = grpc.channel_ready_future(c)
            deadline = time.monotonic() + 100
            while not ready.done():
                if time.monotonic() > deadline:
                    raise RuntimeError(port)
                if any(p.poll() is not None for p in jobs):
                    raise RuntimeError([p.poll() for p in jobs])
                try:
                    ready.result(timeout=1)
                except grpc.FutureTimeoutError:
                    pass
    print("both ready", flush=True)
    parity.compare(proto, td, 57004, 57005)
    for table in ["Users", "UserContacts", "UserPrivacies", "UserDevices", "__EFMigrationsHistory"]:
        stmt = f"""SELECT (to_jsonb(t)-'RegistrationDate'-'AuthorizedAt'-'ProductVersion')::text FROM "{table}" t ORDER BY 1"""
        a, b = [sql(db, stmt) for db in ["net", "rt"]]
        assert a == b, (table, a, b)
    print("DB matched", flush=True)

    def collect(ch, q):
        events = []
        until = time.monotonic() + 22
        while time.monotonic() < until:
            method, _, body = ch.basic_get(queue=q, auto_ack=True)
            if method:
                payload = json.loads(body)
                events.append((payload["messageType"][0], json.dumps(payload["message"], sort_keys=True)))
            elif len(events) >= 7:
                break
            else:
                time.sleep(0.1)
        assert len(events) == 7, events
        return Counter(events)

    net, rt = [collect(*pair) for pair in queues]
    assert net == rt, (net, rt)
    print("7 matching events")
    for db in ["net", "rt"]:
        assert sql(db, 'SELECT count(*) FROM "OutboxMessage"') == "0"
        assert sql(db, 'SELECT count(*) FROM "OutboxState"') == "0"
    # A failed event insert must roll the update back.
    contracts = parity.load(proto)
    path, request, response = contracts.method("barkcloud.users.UsersApi", "ChangeBio")
    token = parity.Signer(td).user(1)
    for db, port in [("net", 57004), ("rt", 57005)]:
        sql(db, 'ALTER TABLE "OutboxMessage" ADD CONSTRAINT simulate_failure CHECK (false)')
        with grpc.insecure_channel(f"127.0.0.1:{port}") as c:
            try:
                c.unary_unary(path, request.SerializeToString, response.FromString)(
                    request(bio="must roll back"), metadata=[("x-auth-token", token)], timeout=10
                )
            except grpc.RpcError as err:
                assert err.code() == grpc.StatusCode.UNKNOWN, err
            else:
                raise AssertionError("expected failure")
        assert sql(db, 'SELECT "Bio" FROM "Users" WHERE "Id"=1') == "About"
        sql(db, 'ALTER TABLE "OutboxMessage" DROP CONSTRAINT simulate_failure')
    print("rollback passed")
    jobs[-1].stdin.close()
    jobs[-1].wait(timeout=10)
    settings["UsersDb"] = settings["UsersDb"].replace("Database=rt", "Database=net")
    # Start Rattle over the database migrated by .NET, keeping .NET stopped.
    jobs[1].terminate()
    jobs[1].wait(timeout=10)
    cfg.write_text(json.dumps(dict(settings=settings, revoked=[1])))
    jobs[-2].terminate()
    jobs[-2].wait(timeout=10)
    start("dep2", [sys.executable, "-B", base / "dependencies.py", proto, td, str(57112), cfg])
    with grpc.insecure_channel("127.0.0.1:57112") as c:
        grpc.channel_ready_future(c).result(timeout=15)
    start("rt", jobs[-1].args, stdin=sp.PIPE)
    with grpc.insecure_channel("127.0.0.1:57005") as c:
        grpc.channel_ready_future(c).result(timeout=30)
        path, request, response = contracts.method("barkcloud.users.UsersApi", "GetUser")
        result = c.unary_unary(path, request.SerializeToString, response.FromString)(
            request(), metadata=[("x-auth-token", token)], timeout=10
        )
        assert result.user.username == "alice123"
    print("restart over .NET database passed")
