"""WSL/Linux only. Run with python3 tests/location.py /path/to/rattle. No external requests."""

import http.server
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import threading
import time

HARNESS = """
#![targets("x86_64-linux")]
mod location;
mod config;
mod id;
mod rpc;
mod uri;
mod bytes;
mod clock;
mod crypto;
mod failure;
mod hpack;
mod frames;
mod http;
mod json;
mod log;
mod metrics;
mod proto;
mod text;

#[unconfined]
fn main() -> u8 {
    let ip = config::variable("TEST_IP").unwrap_or_default();
    let value = location::lookup(&ip, &metrics::Metrics::new());
    println!("{}", value);
    0
}
"""


class Handler(http.server.BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_GET(self):
        self.server.received.append(self.path)
        if self.path == "/json/192.0.2.1?lang=ru":
            self.send_response(200)
            self.send_header("Transfer-Encoding", "chunked")
            self.end_headers()
            body = '{"country":"Канада","regionName":"Онтарио","city":"Торонто"}'.encode()
            self.wfile.write(f"{len(body):x}\r\n".encode() + body + b"\r\n0\r\n\r\n")
        elif self.path == "/json/192.0.2.2?lang=ru":
            self.send_error(503)
        elif self.path == "/json/192.0.2.3?lang=ru":
            self.send_response(200)
            self.end_headers()
            self.wfile.write(b"bad json")
        elif self.path == "/json/192.0.2.4?lang=ru":
            time.sleep(4)
        else:
            self.send_response(200)
            self.end_headers()
            self.wfile.write(b'{"country":"Canada"}')


def run(compiler):
    project = Path(__file__).resolve().parents[1]
    with (
        tempfile.TemporaryDirectory() as folder,
        http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler) as server,
    ):
        server.received = []
        root = Path(folder)
        stage = root / "identity"
        src = stage / "src"
        src.mkdir(parents=True)
        for name in ("BarkCloud.Files.Rattle", "BarkCloud.Users.Rattle"):
            (root / name).symlink_to(project.parent / name, target_is_directory=True)
        shutil.copyfile(project / "build.sh", stage / "build.sh")
        shutil.copyfile(project.parent / "BarkCloud.Files.Rattle/src/http.rt", src / "http.rt")
        (src / "main.rt").write_text(HARNESS)
        source = (project / "src/location.rt").read_text()
        address = 'const ADDRESS: &str = "ip-api.com:80";'
        if source.count(address) != 1:
            raise RuntimeError("Expected a single production endpoint")
        source = source.replace(address, f'const ADDRESS: &str = "127.0.0.1:{server.server_port}";')
        (src / "location.rt").write_text(source)
        binary = root / "location-test"
        subprocess.run(["bash", stage / "build.sh", compiler, binary], check=True)

        def check(ip, expected, production=True):
            env = dict(os.environ, TEST_IP=ip, IDENTITY_PRODUCTION=str(production).lower())
            value = subprocess.check_output([binary], env=env, text=True, timeout=6).strip()
            assert value == expected, (ip, value)

        worker = threading.Thread(target=server.serve_forever)
        worker.start()
        try:
            check("192.0.2.1", "-", False)
            check("", "-")
            check("192.0.2.1\r\nX-Header: value", "-")
            assert not server.received
            check("192.0.2.1", "Канада, Онтарио, Торонто")
            check("192.0.2.2", "-")
            check("192.0.2.3", "-")
            check("2001:db8::1", "Canada, ,")
            started = time.monotonic()
            check("192.0.2.4", "-")
            assert 1.9 <= time.monotonic() - started < 3.5
            assert len(server.received) == 5
        finally:
            server.shutdown()
            worker.join()
        print("Location tests passed")


if __name__ == "__main__":
    run(sys.argv[1])
