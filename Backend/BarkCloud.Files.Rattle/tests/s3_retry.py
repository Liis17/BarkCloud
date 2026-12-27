"""Script S3 failures and check the actual requests, including the ones that must not repeat."""
import subprocess
import sys
import threading
import zipfile
from collections import Counter
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer


responses = {
    "GET 00000000-0000-0000-0000-000000000001": [200] * 6,
    "GET 00000000-0000-0000-0000-000000000002": [503] * 3,
    "GET 00000000-0000-0000-0000-000000000003": [404],
    "GET 00000000-0000-0000-0000-000000000004": ["truncated"],
    "GET 00000000-0000-0000-0000-000000000005": ["short"],
    "GET 00000000-0000-0000-0000-000000000006": [503, 200],
    "GET 00000000-0000-0000-0000-000000000007": ["long"],
    "GET buffered": ["truncated", 200],
    "GET trailer": ["missing-trailer-end"],
    "GET range": ["disconnect", 206],
    "HEAD head": [408, 200],
    "HEAD missing": [404],
    "GET denied": [403],
    "DELETE delete": [500, 204],
    "PUT buffered": [429, 502, 200],
    "POST start?uploads=": [503],
    "POST complete?uploadId=part": ["disconnect"],
    "PUT part?partNumber=1&uploadId=part": [503],
    "PUT file": [503],
}
calls = Counter()
puts = []
ranges = []


class Handler(BaseHTTPRequestHandler):
    def respond(self):
        key = self.command + " " + self.path.removeprefix("/bucket/")
        body = self.rfile.read(int(self.headers.get("Content-Length", 0)))
        if self.command == "PUT":
            puts.append(body)
        if self.path == "/bucket/range":
            ranges.append(self.headers.get("Range"))
        calls[key] += 1
        sequence = responses.get(key, [])
        if calls[key] > len(sequence):
            self.send_error(400)
            return
        result = sequence[calls[key] - 1]
        if result == "disconnect":
            return
        if result == "missing-trailer-end":
            self.send_response(200)
            self.send_header("Transfer-Encoding", "chunked")
            self.end_headers()
            self.wfile.write(b"3\r\nabc\r\n0\r\n")
            return
        status = result if isinstance(result, int) else 200
        data = b"abc" if status in (200, 206) else b""
        if result in ("truncated", "short"):
            data = b"ab"
        if result == "long":
            data = b"abcd"
        self.send_response(status)
        if result != "short":
            self.send_header("Content-Length", str(3 if result == "truncated" else len(data)))
        if status == 206:
            self.send_header("Content-Range", "bytes 2-4/10")
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(data)

    do_GET = do_HEAD = do_DELETE = do_PUT = do_POST = respond


with ThreadingHTTPServer(("127.0.0.1", 0), Handler) as server:
    thread = threading.Thread(target=server.serve_forever)
    thread.start()
    try:
        settings = dict(ServiceUrl=f"http://127.0.0.1:{server.server_port}", BucketName="bucket",
                        AccessKey="fixture", SecretKey="fixture", Role="files")
        env = {"StorageProfiles__fixture__" + k: v for k, v in settings.items()}
        env["ZIP_PATH"] = sys.argv[2]
        subprocess.run([sys.argv[1]], env=env, check=True, timeout=15)
    finally:
        server.shutdown()
        thread.join()

assert calls == {key: len(values) for key, values in responses.items()}, calls
assert puts == [b"abc"] * 3 + [b"aaa", b"PK\x03"], puts
assert ranges == ["bytes=2-4"] * 2, ranges
with zipfile.ZipFile(sys.argv[2]) as archive:
    assert archive.namelist() == ["first", "second"]
    assert archive.read("first") == archive.read("second") == b"abc"
print("S3 retries, non-replayable requests, header validation and ZIP integrity passed")
