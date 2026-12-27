"""Exercise close-delimited S3 downloads over plain HTTP and the real TLS tunnel."""
import os
import socket
import ssl
import struct
import subprocess
import sys
import tempfile
import time
from pathlib import Path


def request(server, context, expected):
    connection, _ = server.accept()
    connection.settimeout(5)
    if context:
        connection = context.wrap_socket(connection, server_side=True)
    with connection.makefile("rb") as stream:
        assert stream.readline().startswith(expected)
        while stream.readline() not in (b"\r\n", b""):
            pass
    return connection


def check(context=None, port="", reset=True):
    with socket.create_server(("127.0.0.1", 0)) as server:
        server.settimeout(5)
        scheme = "https" if context else "http"
        url = f"{scheme}://localhost:{server.getsockname()[1]}"
        settings = dict(ServiceUrl=url, BucketName="bucket", Role="files", AccessKey="fixture", SecretKey="fixture")
        env = {"StorageProfiles__fixture__" + k: v for k, v in settings.items()}
        env.update(TEST_EOF="1", FILES_TLS_PORT=port)
        client = subprocess.Popen([sys.argv[1]], env=env)
        try:
            with request(server, context, b"GET /bucket/clean ") as clean:
                clean.sendall(b"HTTP/1.1 200 OK\r\nConnection: close\r\n\r\nabc")
                if context:
                    clean.unwrap().close()
            with request(server, context, b"GET /bucket/broken ") as broken:
                broken.sendall(b"HTTP/1.1 200 OK\r\nConnection: close\r\n\r\nab")
                with request(server, context, b"HEAD /bucket/received ") as ack:
                    ack.sendall(b"HTTP/1.1 200 OK\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                    if context:
                        ack.unwrap().close()
                if not context:
                    # Leave the response unfinished until the client's test-only read timeout.
                    assert not broken.recv(1)
                elif reset:
                    broken.setsockopt(socket.SOL_SOCKET, socket.SO_LINGER, struct.pack("ii", 1, 0))
                # For TLS without a reset, close TCP without sending close_notify.
            return client.wait(timeout=5)
        finally:
            if client.poll() is None:
                client.kill()
                client.wait()


results = {"HTTP timeout": check()}
with tempfile.TemporaryDirectory() as folder:
    cert, key, ready = (Path(folder) / name for name in ("cert", "key", "port"))
    subprocess.run(["openssl", "req", "-x509", "-nodes", "-newkey", "rsa:2048", "-days", "1",
                    "-subj", "/CN=localhost", "-addext", "subjectAltName=DNS:localhost",
                    "-keyout", key, "-out", cert], check=True, stderr=subprocess.DEVNULL)
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.load_cert_chain(cert, key)
    worker = subprocess.Popen([sys.executable, "-I", "tls.py", ready], env={**os.environ, "SSL_CERT_FILE": str(cert)})
    try:
        for _ in range(100):
            if ready.exists() and ready.stat().st_size:
                break
            time.sleep(0.05)
        port = ready.read_text()
        results["TLS reset"] = check(context, port)
        results["TLS missing close_notify"] = check(context, port, reset=False)
    finally:
        worker.terminate()
        worker.wait(timeout=5)

assert all(code == 0 for code in results.values()), results
print("HTTP and TLS clean EOF, reset and truncated TLS passed")
