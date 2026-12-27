"""Exercise the actual Files S3 client against an isolated local HTTP(S) endpoint."""
import os
import ssl
import subprocess
import sys
import tempfile
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def do_PUT(self):
        if self.path == "/bucket/multipart?partNumber=1&uploadId=a%2B%2F%3D":
            assert self.rfile.read(int(self.headers["Content-Length"])) == b"aaaaa"
            self.send_response(200)
            self.send_header("ETag", "part")
            self.send_header("Content-Length", "0")
            self.end_headers()
            return
        assert self.path == "/bucket/dir/a%20b.jpg"
        assert self.headers["Authorization"].startswith("AWS4-HMAC-SHA256 Credential=fixture/")
        assert self.headers["Host"] == f"localhost:{self.server.server_port}"
        self.server.data = self.rfile.read(int(self.headers["Content-Length"]))
        self.send_response(200)
        self.send_header("ETag", "fixture")
        self.send_header("Content-Length", "0")
        self.end_headers()

    def xml(self, body):
        self.send_response(200)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_POST(self):
        body = self.rfile.read(int(self.headers["Content-Length"]))
        if self.path == "/bucket/multipart?uploads=":
            assert "x-amz-meta-original-filename" not in self.headers
            self.server.responses = iter([
                b'<Error xmlns="http://s3.amazonaws.com/doc/2006-03-01/"><Message>failed</Message></Error>',
                b"<CompleteMultipartUploadResult/>",
                b"<CompleteMultipartUploadResult><ETag>done</ETag></CompleteMultipartUploadResult>",
            ])
            return self.xml(b"<InitiateMultipartUploadResult><UploadId>a+/=</UploadId></InitiateMultipartUploadResult>")
        assert self.path == "/bucket/multipart?uploadId=a%2B%2F%3D"
        assert b"<PartNumber>1</PartNumber>" in body
        return self.xml(next(self.server.responses))

    def do_GET(self):
        if self.path == "/bucket/multipart?uploadId=a%2B%2F%3D":
            return self.xml(b"<ListPartsResult><Part><PartNumber>1</PartNumber><Size>5</Size><ETag>part</ETag></Part></ListPartsResult>")
        if self.path == "/bucket/ignored":
            return self.xml(b"full object")
        data = self.server.data
        if "Range" in self.headers:
            assert self.headers["Range"] == ("bytes=3-10" if self.path == "/bucket/short" else "bytes=3-7")
            data = data[3:8]
            self.send_response(206)
            total = 8 if self.path == "/bucket/short" else len(self.server.data)
            self.send_header("Content-Range", f"bytes 3-7/{total}")
            self.send_header("Transfer-Encoding", "chunked")
            self.end_headers()
            self.wfile.write(b"5\r\n" + data + b"\r\n0\r\n\r\n")
            return
        else:
            self.send_response(200)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)


def run(url, port, expected):
    settings = dict(ServiceUrl=url, BucketName="bucket", Role="files", AccessKey="fixture", SecretKey="fixture")
    env = {"StorageProfiles__fixture__" + k: v for k, v in settings.items()}
    env["FILES_TLS_PORT"] = port
    env["UPLOAD_PATH"] = str(payload)
    result = subprocess.run([sys.argv[1]], env=env, timeout=15)
    assert result.returncode == expected, (url, result.returncode)


with tempfile.TemporaryDirectory() as folder:
    payload = Path(folder) / "upload"
    payload.write_bytes(b"a" * 955392)
    cert, key, ready = (Path(folder) / name for name in ("cert", "key", "port"))
    subprocess.run(["openssl", "req", "-x509", "-nodes", "-newkey", "rsa:2048", "-days", "1",
                    "-subj", "/CN=localhost", "-addext", "subjectAltName=DNS:localhost",
                    "-keyout", key, "-out", cert], check=True, stderr=subprocess.DEVNULL)
    for secure in (False, True):
        with ThreadingHTTPServer(("127.0.0.1", 0), Handler) as server:
            if secure:
                ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
                ctx.load_cert_chain(cert, key)
                server.socket = ctx.wrap_socket(server.socket, server_side=True)
            threading.Thread(target=server.serve_forever, daemon=True).start()
            if not secure:
                run(f"http://localhost:{server.server_port}", "", 0)
            else:
                for trusted in (False, True):
                    ready.unlink(missing_ok=True)
                    env = os.environ.copy()
                    env["SSL_CERT_FILE"] = str(cert if trusted else "/dev/null")
                    worker = subprocess.Popen([sys.executable, "-I", "tls.py", ready], env=env)
                    try:
                        for _ in range(100):
                            if ready.exists() and ready.stat().st_size:
                                break
                            time.sleep(0.05)
                        port = ready.read_text()
                        run(f"https://localhost:{server.server_port}", port, 0 if trusted else 3)
                        if trusted:
                            run(f"https://127.0.0.1:{server.server_port}", port, 3)
                    finally:
                        worker.terminate()
                        worker.wait(timeout=5)
            server.shutdown()
print("S3 HTTP, verified TLS, PUT, GET, chunked Range, multipart, untrusted CA and hostname mismatch passed")
