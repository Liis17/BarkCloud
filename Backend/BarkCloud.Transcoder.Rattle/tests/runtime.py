"""Run against a local service binary with private launcher state and fake tools."""
import http.client
import json
import os
from pathlib import Path
import socket
import subprocess
import sys
import tempfile
import time
import unittest


def until(check):
    deadline = time.monotonic() + 5
    while time.monotonic() < deadline:
        if result := check():
            return result
        time.sleep(.02)
    raise TimeoutError(check)


class RuntimeTests(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        temp = Path(directory.name)
        volume = tempfile.TemporaryDirectory(dir="/mnt/transcode")
        self.addCleanup(volume.cleanup)
        self.work = Path(volume.name)
        (self.work / "source").touch()
        probe = temp / "ffprobe"
        probe.write_text("#!/bin/bash\necho 10\n")
        probe.chmod(0o700)
        tool = temp / "ffmpeg"
        tool.write_text('''#!/bin/bash
if [[ -f "$TMPDIR/block" ]]; then touch "$TRANSCODER_RUNTIME/started"; exec sleep 30; fi
head -c 65536 /dev/zero >&2 || exit 2
echo diagnostic >&2
exit 7
''')
        tool.chmod(0o700)
        with socket.socket() as sock:
            sock.bind(("127.0.0.1", 0))
            self.port = sock.getsockname()[1]
        env = dict(os.environ, TMPDIR=str(temp), PATH=f"{temp}:{os.environ['PATH']}",
                   ASPNETCORE_HTTP_PORTS=str(self.port), TRANSCODER_TOKEN="test")
        launcher = Path(__file__).resolve().parents[1] / "run.sh"
        self.server = subprocess.Popen(["bash", launcher, binary], env=env)
        self.addCleanup(self.stop)

        def ready():
            if self.server.poll() is not None:
                self.fail("Launcher exited")
            try:
                self.call("GET", expected=404)
                return True
            except ConnectionRefusedError:
                return False

        until(ready)
        self.runtime, = [item for item in temp.iterdir() if item.is_dir()]

    def stop(self):
        self.server.terminate()
        self.server.wait(timeout=5)

    def call(self, method, path="/jobs", body=None, expected=200):
        client = http.client.HTTPConnection("127.0.0.1", self.port, timeout=3)
        try:
            client.request(method, path, json.dumps(body) if body else None,
                           {"X-Transcoder-Token": "test", "Content-Type": "application/json"})
            response = client.getresponse()
            data = response.read()
            self.assertEqual(response.status, expected, data)
            return json.loads(data) if data else None
        finally:
            client.close()

    def start(self):
        job = self.call("POST", body=dict(input=f"{self.work.name}/source",
                        output=f"{self.work.name}/out.webm", height=360, generation=1), expected=202)
        return "/jobs/" + job["id"]

    def test_stderr(self):
        error = self.runtime / "error"
        error.mkdir()
        path = self.start()
        until(lambda: self.call("GET", path)["status"] != "running")
        failed = self.call("GET", path)
        self.assertEqual(failed["status"], "failed")
        self.assertIn("7", failed["error"])
        error.rmdir()
        path = self.start()
        until(lambda: self.call("GET", path)["status"] != "running")
        self.assertIn("diagnostic", self.call("GET", path)["error"])

    def test_cancel(self):
        (self.runtime.parent / "block").touch()
        path = self.start()
        started = self.runtime / "started"
        until(started.exists)
        started.unlink()
        cancel = self.runtime / "cancel"
        cancel.mkdir()
        self.call("DELETE", path, expected=503)
        self.assertEqual(self.call("GET", path)["status"], "running")
        cancel.rmdir()
        self.assertEqual(self.call("DELETE", path)["status"], "cancelled")


if __name__ == "__main__":
    binary = sys.argv.pop(1)
    unittest.main()
