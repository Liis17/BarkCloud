"""Run the Files adapter twice on one disposable, loopback-only broker."""
import json
import os
from pathlib import Path
import re
import secrets
import select
import signal
import socket
import subprocess
import sys
import time
from contextlib import contextmanager

import pika

work = Path(sys.argv[1])
host = "127.0.0.1"
queues = ("process-uploaded-file", "user-deleted-files", "files-upload-scheduler")
files_password = secrets.token_hex()
observer_password = secrets.token_hex()


@contextmanager
def running(command, **kwargs):
    with subprocess.Popen(command, cwd=work, start_new_session=True, **kwargs) as process:
        try:
            yield process
        finally:
            if process.poll() is None:
                process.terminate()
                try:
                    process.wait(timeout=15)
                except subprocess.TimeoutExpired:
                    # The RabbitMQ launcher can still have a child Erlang VM.
                    os.killpg(process.pid, signal.SIGKILL)


def wait_for_port(process, port):
    deadline = time.monotonic() + 40
    while process.poll() is None and time.monotonic() < deadline:
        try:
            with socket.create_connection((host, port), timeout=1):
                return
        except OSError:
            time.sleep(0.1)
    raise RuntimeError(f"{process.args} did not start on port {port}")


@contextmanager
def broker():
    with socket.socket() as a, socket.socket() as b, socket.socket() as c:
        for sock in (a, b, c):
            sock.bind((host, 0))
        port, dist, epmd = (sock.getsockname()[1] for sock in (a, b, c))

    (work / "definitions.json").write_text(json.dumps({
        "vhosts": [{"name": "/"}],
        "users": [
            {"name": "barkcloud_files", "password": files_password, "tags": []},
            {"name": "observer", "password": observer_password, "tags": []},
        ],
        "permissions": [
            {"user": "barkcloud_files", "vhost": "/", "configure": os.environ["ACL_CONFIGURE"],
             "write": os.environ["ACL_WRITE"], "read": os.environ["ACL_READ"]},
            {"user": "observer", "vhost": "/", "configure": ".*", "write": ".*", "read": ".*"},
        ],
    }))
    config = work / "rabbitmq.conf"
    config.write_text(f"""listeners.tcp.1 = {host}:{port}
distribution.listener.interface = {host}
definitions.import_backend = local_filesystem
definitions.local.path = {work}/definitions.json
log.console = true
""")
    env = dict(PATH=os.environ["PATH"], HOME=str(work), ERL_EPMD_PORT=str(epmd), ERL_EPMD_ADDRESS=host,
               RABBITMQ_NODENAME=f"acl_{os.getpid()}@localhost", RABBITMQ_DIST_PORT=str(dist),
               RABBITMQ_CONFIG_FILE=str(config), RABBITMQ_CONF_ENV_FILE=str(work / "env.conf"),
               RABBITMQ_MNESIA_BASE=str(work / "data"), RABBITMQ_LOG_BASE=str(work),
               RABBITMQ_ENABLED_PLUGINS_FILE=str(work / "plugins"),
               # Also apply to the child VM used by RabbitMQ to start epmd.
               ERL_FLAGS="+S 2:2 -start_epmd false")
    with (work / "broker.log").open("w") as log, running(
        ["epmd", "-address", host, "-port", str(epmd)], stderr=log
    ) as mapper:
        wait_for_port(mapper, epmd)
        with running(
            ["/usr/lib/rabbitmq/bin/rabbitmq-server"], env=env, stdout=log, stderr=subprocess.STDOUT
        ) as server:
            try:
                wait_for_port(server, port)
                yield port
            except Exception:
                print((work / "broker.log").read_text()[-3000:], file=sys.stderr)
                raise


def exercise(channel, port, attempt):
    env = dict(RabbitMQ__Host=host, RabbitMQ__VirtualHost="/", RabbitMQ__Username="barkcloud_files",
               RabbitMQ__Password=files_password, TEST_PORT=str(port))
    with running([work / "test"], env=env, stdout=subprocess.PIPE, text=True) as adapter:
        if not select.select([adapter.stdout], [], [], 15)[0]:
            raise TimeoutError("Files did not start")
        ready = adapter.stdout.readline().strip()
        assert ready.endswith("Consumers ready"), ready
        for queue in queues:
            state = channel.queue_declare(queue, passive=True).method
            assert (state.consumer_count, state.message_count) == (1, 0), state
            for suffix in ("error", "skipped"):
                channel.basic_publish(queue, "", f"{attempt}:{queue}_{suffix}".encode())
        status = adapter.wait(timeout=15)
        assert status == 0, adapter.stdout.read()

    exchanges = {}
    for queue in queues:
        for suffix, reason in (("error", "fault"), ("skipped", "dead-letter")):
            name = f"{queue}_{suffix}"
            method, properties, body = channel.basic_get(name, auto_ack=True)
            assert body == f"{attempt}:{name}".encode(), (name, body)
            assert properties.headers["MT-Reason"] == reason, (name, properties.headers)
            assert re.fullmatch(r"bark-files-bus-[0-9a-f]{32}_" + suffix, method.exchange), method
            assert channel.basic_get(name, auto_ack=True)[0] is None, f"Extra delivery to {name}"
            exchanges[name] = method.exchange
    assert len(set(exchanges.values())) == 6, exchanges
    return exchanges


with broker() as port:
    credentials = pika.PlainCredentials("observer", observer_password)
    with pika.BlockingConnection(pika.ConnectionParameters(host, port, credentials=credentials)) as connection:
        channel = connection.channel()
        first = exercise(channel, port, 1)
        second = exercise(channel, port, 2)
        assert first == second, (first, second)
        print("PASS: 3 consumers, 6 isolated routes, stable exchanges after reconnect")
