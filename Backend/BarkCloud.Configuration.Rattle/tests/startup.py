"""Run with grpcio, PostgreSQL tools on PATH and CONFIGURATION_BINARY set to the Linux binary.

On Windows the binary runs in WSL1 (rattle). Only a new temporary PostgreSQL cluster is used.
"""
import contextlib
import os
from pathlib import Path
import re
import secrets
import socket
import subprocess
import tempfile
import time
import unittest

import grpc


def free_port():
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        return str(sock.getsockname()[1])


def command(env):
    return ["env", "-i", *(f"{k}={v}" for k, v in env.items() if v is not None),
            os.environ["CONFIGURATION_BINARY"]]


WSL = ["wsl", "-d", "rattle", "--exec"] if os.name == "nt" else []


class Startup(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        td = tempfile.TemporaryDirectory()
        cls.addClassCleanup(td.cleanup)
        cls.root = Path(td.name)
        data = cls.root / "data"
        password = secrets.token_hex(16)
        pwfile = cls.root / "pw"
        pwfile.write_text(password)
        port = free_port()
        subprocess.run(["initdb", "-D", data, "--locale=C", "-E", "UTF8", "-U", "tester",
                        "-A", "scram-sha-256", "--pwfile", pwfile], stdout=subprocess.DEVNULL, check=True)
        cls.ctl = ["pg_ctl", "-D", data, "-w", "-l", cls.root / "pg.log"]
        subprocess.run([*cls.ctl, "-o", f"-h 127.0.0.1 -p {port}", "start"], check=True)
        cls.addClassCleanup(subprocess.run, [*cls.ctl, "stop"], check=True)
        cls.env = dict(DOTNET_ENVIRONMENT="Development", CONFIGURATION_HOST="127.0.0.1",
                       CONFIGURATION_DBPORT=port, CONFIGURATION_DATABASE="postgres",
                       CONFIGURATION_USERNAME="tester", CONFIGURATION_PASSWORD=password,
                       CONFIGURATION_ACCESS_KEYS="Web=test", CONFIGURATION_PORT=free_port())
        for name in ("IDENTITY", "USERS", "FILES", "TORRENT"):
            cls.env[name + "_DB_PASSWORD"] = "test"
            cls.env["RABBITMQ_" + name + "_PASSWORD"] = "test"
        cls.env["RABBITMQ_NOTIFICATION_PASSWORD"] = "test"

    def sql(self, query):
        return subprocess.check_output(
            ["psql", "-XAt", "-v", "ON_ERROR_STOP=1", "-U", "tester", "-h", "127.0.0.1",
             "-p", self.env["CONFIGURATION_DBPORT"], "-d", "postgres", "-c", query],
            env=dict(os.environ, PGPASSWORD=self.env["CONFIGURATION_PASSWORD"]), text=True).strip()

    @contextlib.contextmanager
    def server(self, **options):
        args = command(dict(self.env, **options))
        if WSL:
            # Closing stdin ends just this WSL child, including on assertion failure.
            args = [*WSL, "bash", "-c", '"$@" & pid=$!; read -r line; kill %1 2>/dev/null; wait "$pid"',
                    "bash", *args]
        log = self.root / "service.log"
        with log.open("wb") as output, subprocess.Popen(args, stdin=subprocess.PIPE, stdout=output,
                                                       stderr=subprocess.STDOUT) as app:
            try:
                deadline = time.monotonic() + 30
                while time.monotonic() < deadline:
                    text = log.read_text(encoding="utf8")
                    match = re.search(r"Now listening on: http://0.0.0.0:(\d+)", text)
                    if match or "[ERR]" in text or app.poll() is not None:
                        yield match[1] if match else None, text
                        return
                    time.sleep(0.05)
                self.fail("Startup timed out")
            finally:
                if WSL:
                    app.stdin.close()
                else:
                    app.terminate()
                app.wait(timeout=10)

    def test_startup_errors(self):
        for key, value in (("ConsoleOutput", "1"), ("SeqEnable", ""), ("LognaraEnable", "yes"),
                           ("POSTGRES_PORT", "0"), ("POSTGRES_PORT", "-1"),
                           ("CONFIGURATION_PORT", "-1"), ("CONFIGURATION_PORT", "65536")):
            with self.subTest(key=key, value=value), self.server(**{key: value}) as (port, log):
                self.assertIsNone(port)
                self.assertIn(key, log)

    def test_ports_and_credentials(self):
        run, service = free_port(), free_port()
        with self.server(CONFIGURATION_PORT=None, RunSettings__Port=run, SERVICE_PORT=service) as (port, log):
            self.assertEqual(run, port, log)
        with self.server(CONFIGURATION_PORT="bad", RunSettings__Port=run, SERVICE_PORT=service,
                         CONFIGURATION_ACCESS_KEYS="private-bare;private-name=abc;private-empty=;Web=test",
                         ConsoleOutput=" True ", SeqEnable="FALSE", LognaraEnable="false") as (port, log):
            self.assertNotIn("private", log)
            self.assertIn("CONFIGURATION_ACCESS_KEYS", log)
            self.assertEqual(service, port)
        with self.server(CONFIGURATION_PORT="0", RunSettings__Port=run, SERVICE_PORT=service) as (port, log):
            self.assertIsNotNone(port, log)
            self.assertNotEqual(port, "0")
            with grpc.insecure_channel("127.0.0.1:" + port) as channel:
                grpc.channel_ready_future(channel).result(timeout=5)

    def test_restart_and_interrupted_write(self):
        with self.server() as (port, log):
            self.assertEqual(self.env["CONFIGURATION_PORT"], port, log)
            with grpc.insecure_channel("127.0.0.1:" + port) as channel:
                def call(method, data=b""):
                    rpc = channel.unary_unary("/barkcloud.configuration.ConfigurationApi/" + method)
                    return rpc(data, metadata=(("x-config-access-key", "test"),), timeout=10)

                for _ in range(64):
                    call("GetReservedNames")
                sessions = "SELECT count(*) FROM pg_stat_activity WHERE application_name='BarkCloud.Configuration.Rattle'"
                self.assertEqual("32", self.sql(sessions))
                subprocess.run([*self.ctl, "restart"], check=True)
                self.assertTrue(call("AddReservedName", b"\x0a\x04test").startswith(b"\x08\x01"))
                for _ in range(64):
                    self.assertIn(b"test", call("GetReservedNames"))

                # nextval survives rollback and counts attempts even if the connection dies.
                self.sql('''
                    CREATE SEQUENCE attempts;
                    CREATE FUNCTION interrupt() RETURNS trigger LANGUAGE plpgsql AS $$
                    BEGIN
                        PERFORM nextval('attempts');
                        PERFORM pg_terminate_backend(pg_backend_pid());
                        RETURN NEW;
                    END $$;
                    CREATE TRIGGER interrupt BEFORE INSERT ON "ReservedNames"
                        FOR EACH ROW EXECUTE FUNCTION interrupt();
                ''')
                self.assertFalse(call("AddReservedName", b"\x0a\x04fail").startswith(b"\x08\x01"))
                self.assertEqual("1", self.sql("SELECT last_value FROM attempts WHERE is_called"))


if __name__ == "__main__":
    unittest.main()
