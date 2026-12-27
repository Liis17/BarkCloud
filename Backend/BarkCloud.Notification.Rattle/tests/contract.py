"""Local-only Notification contract suite. Requires a dedicated, empty bcn_test vhost."""

import base64
import json
import os
import queue
import socketserver
import ssl
import subprocess
import sys
import tempfile
import threading
import time
import uuid
from concurrent.futures import ThreadPoolExecutor
from contextlib import contextmanager, ExitStack
from email import policy
from email.parser import BytesParser
from pathlib import Path

import grpc
import pika

BACKEND = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(BACKEND / "BarkCloud.Files.Rattle/tests"))

QUEUE = "notifications-email-handler"
EMAIL = "BarkCloud.Shared.Queue.Notifications:EmailNotification"
FAULT = "MassTransit:Fault--" + EMAIL + "--"
PASSWORD = 'test-"secret\\pass'
SENDER = "fixture@example.test"
TO = "recipient@example.test"
TITLE = "Проверка доставки уведомления " * 3
PAYLOAD = dict(
    username="A <ꟿꟿꟿipꟿꟿꟿ> & \"' 😀 é", ip="127.0.0.1", currentyear="1900", confirmation_code="123456"
)


class SMTP(socketserver.StreamRequestHandler):
    def handle(self):
        server = self.server
        sock = self.request
        sock.settimeout(10)

        def secure():
            nonlocal sock
            sock = server.tls.wrap_socket(sock, server_side=True)
            self.rfile = sock.makefile("rb")

        try:
            if server.mode == "implicit":
                secure()
            sock.sendall(b"220 localhost\r\n")
            while line := self.rfile.readline():
                cmd = line.split()[0].upper()
                server.commands.append(cmd)
                if cmd in (b"HELO", b"EHLO"):
                    if (server.mode == "helo" and cmd == b"EHLO") or (
                        server.mode == "tls-helo" and isinstance(sock, ssl.SSLSocket)
                    ):
                        sock.sendall(b"502 Not implemented\r\n")
                        continue
                    sock.sendall(b"250-localhost\r\n")
                    offer_tls = server.mode in ("starttls", "broken", "refused", "fallback", "tls-helo") or (
                        server.mode == "lost-tls" and b"AUTH" not in server.commands
                    )
                    if offer_tls and not isinstance(sock, ssl.SSLSocket):
                        sock.sendall(b"250-STARTTLS\r\n")
                    if server.mode == "login":
                        sock.sendall(b"250-AUTH LOGIN\r\n")
                    elif server.auth:
                        sock.sendall(b"250-AUTH GSSAPI NTLM CRAM-MD5 PLAIN LOGIN\r\n")
                    sock.sendall(b"250 OK\r\n")
                elif cmd == b"STARTTLS":
                    if server.mode == "refused":
                        sock.sendall(b"454 TLS temporarily unavailable\r\n")
                        continue
                    sock.sendall(b"220 Ready\r\n")
                    if server.mode == "broken":
                        return
                    secure()
                elif cmd == b"AUTH":
                    parts = line.split()
                    if server.mode in ("fallback", "lost-tls") and parts[1] == b"PLAIN":
                        sock.sendall(b"535 Rejected\r\n")
                        continue
                    if server.mode in ("login", "fallback") and parts[1] == b"LOGIN":
                        sock.sendall(b"334 VXNlcm5hbWU6\r\n")
                        user = base64.b64decode(self.rfile.readline())
                        sock.sendall(b"334 UGFzc3dvcmQ6\r\n")
                        password = base64.b64decode(self.rfile.readline())
                        if (user, password) == (SENDER.encode(), PASSWORD.encode()):
                            sock.sendall(b"235 OK\r\n")
                        else:
                            sock.sendall(b"535 Rejected\r\n")
                        continue
                    if parts[1] != b"PLAIN":
                        sock.sendall(b"535 Rejected\r\n")
                        continue
                    if len(parts) == 2:
                        sock.sendall(b"334 \r\n")
                        parts.append(self.rfile.readline().strip())
                    credentials = base64.b64decode(parts[-1]).split(b"\0")
                    if credentials[-2:] != [SENDER.encode(), PASSWORD.encode()]:
                        sock.sendall(b"535 Rejected\r\n")
                    else:
                        sock.sendall(b"235 OK\r\n")
                elif cmd == b"RCPT" and server.mode == "idn":
                    if line.strip() == b"RCPT TO:<recipient@xn--80a1acny.xn--p1ai>":
                        sock.sendall(b"250 OK\r\n")
                    else:
                        sock.sendall(b"550 ASCII address required\r\n")
                elif cmd == b"DATA":
                    sock.sendall(b"354 Send\r\n")
                    data = bytearray()
                    while row := self.rfile.readline():
                        if row == b".\r\n":
                            break
                        data.extend(row)
                    if server.mode == "rejected":
                        sock.sendall(b"554 Rejected\r\n")
                        continue
                    server.messages.put(
                        (isinstance(sock, ssl.SSLSocket), BytesParser(policy=policy.default).parsebytes(data))
                    )
                    if server.mode == "term":
                        assert server.release.wait(5)
                    sock.sendall(b"250 Accepted\r\n")
                elif cmd == b"QUIT":
                    if server.mode == "silent":
                        self.rfile.read(1)
                        return
                    sock.sendall(b"221 Bye\r\n")
                    return
                else:
                    sock.sendall(b"250 OK\r\n")
        except (ConnectionError, ssl.SSLError):
            pass
        finally:
            sock.close()


@contextmanager
def configuration(protoc, settings):
    from common import load

    contracts = load(protoc)
    name = "barkcloud.configuration.ConfigurationApi"
    handlers = {}
    for method in ["GetReadiness", "GetConfiguration"]:
        _, request, response = contracts.method(name, method)

        def answer(req, ctx, response=response, method=method):
            assert dict(ctx.invocation_metadata())["x-config-access-key"] == "fixture"
            result = response()
            if method == "GetReadiness":
                result.ready = True
            else:
                assert req.service_id == 3
                for key, value in settings.items():
                    section, _, key = key.partition(":")
                    result.configurations.add(section=section, key=key, value=str(value), has_value=True)
            return result

        handlers[method] = grpc.unary_unary_rpc_method_handler(
            answer, request.FromString, response.SerializeToString
        )
    server = grpc.server(ThreadPoolExecutor(3))
    server.add_generic_rpc_handlers([grpc.method_handlers_generic_handler(name, handlers)])
    port = server.add_insecure_port("127.0.0.1:0")
    server.start()
    try:
        yield f"http://127.0.0.1:{port}"
    finally:
        server.stop(0).wait()


@contextmanager
def service(binary, url, ca):
    env = dict(CONFIGURATION_SERVICE_URL=url, CONFIGURATION_ACCESS_KEY="fixture", SERVICE_PORT="58227")
    if binary == "dotnet":
        process = subprocess.Popen(
            ["dotnet", "BarkCloud.Notification.dll"],
            env=dict(os.environ, **env),
            cwd=BACKEND / "BarkCloud.Notification/bin/Release/net10.0",
            stdout=subprocess.DEVNULL,
        )
    else:
        if ca:
            env["CURL_CA_BUNDLE"] = (
                subprocess.check_output(
                    ["wsl", "-d", "rattle", "--exec", "wslpath", "-a", str(ca)], text=True
                ).strip()
                if os.name == "nt"
                else str(ca)
            )
        command = [
            "env",
            *[f"{k}={v}" for k, v in env.items()],
            "bash",
            "-c",
            'bash ../BarkCloud.Notification.Rattle/run.sh "$1" & pid=$!; read -r line; kill "$pid"; echo TERM; wait "$pid"',
            "bash",
            binary,
        ]
        if os.name == "nt":
            command = ["wsl", "-d", "rattle", "--exec", *command]
        process = subprocess.Popen(
            command, cwd=BACKEND / "BarkCloud.Notification", stdin=subprocess.PIPE, stdout=subprocess.PIPE
        )
    try:
        yield process
    finally:
        if binary == "dotnet":
            process.terminate()
        else:
            process.stdin.close()
        process.wait(timeout=10)


def publish(channel, kind, address=TO, message_type=EMAIL):
    key = str(uuid.uuid4())
    envelope = dict(
        messageId=key,
        conversationId=str(uuid.uuid4()),
        messageType=["urn:message:" + message_type],
        message=dict(type=kind, title=TITLE, address=address, payload=PAYLOAD, transportId="Email"),
    )
    channel.basic_publish(
        EMAIL,
        "",
        json.dumps(envelope).encode(),
        pika.BasicProperties(
            content_type="application/vnd.masstransit+json", message_id=key, delivery_mode=2
        ),
        mandatory=True,
    )
    return key


def receive(channel, name):
    until = time.monotonic() + 12
    while time.monotonic() < until:
        method, props, body = channel.basic_get(name, auto_ack=True)
        if method:
            return json.loads(body), props.headers
        time.sleep(0.05)
    raise TimeoutError(name)


def run(
    binary, protoc, tls, mode="plain", insecure=True, auth=True, success=True, all_templates=False, ca=None
):
    with (
        socketserver.ThreadingTCPServer(("127.0.0.1", 465 if mode == "implicit" else 0), SMTP) as server,
        ExitStack() as cleanup,
    ):
        server.commands = []
        server.auth = auth
        server.messages = queue.Queue()
        server.release = threading.Event()
        server.tls = tls
        server.mode = mode
        threading.Thread(target=server.serve_forever, daemon=True).start()
        cleanup.callback(server.shutdown)
        settings = {
            "Email:Host": "127.0.0.1",
            "Email:Port": server.server_address[1],
            "Email:AllowInsecure": insecure,
            "Email:SenderEmail": SENDER,
            "Email:SenderPassword": PASSWORD,
            "RabbitMQ:Username": "bcn_test",
            "RabbitMQ:Password": "fixture-only",
            "RabbitMQ:Host": "127.0.0.1",
            "RabbitMQ:VirtualHost": "bcn_test",
        }
        with pika.BlockingConnection(pika.ConnectionParameters("127.0.0.1", virtual_host="bcn_test")) as mq:
            channel = mq.channel()
            channel.confirm_delivery()
            channel.queue_declare(QUEUE, durable=True)
            assert not channel.queue_declare(QUEUE, passive=True).method.consumer_count
            with configuration(protoc, settings) as url, service(binary, url, ca) as proc:
                end = time.monotonic() + 30
                while not channel.queue_declare(QUEUE, passive=True).method.consumer_count:
                    if proc.poll() is not None or time.monotonic() > end:
                        raise RuntimeError("Consumer not ready")
                    time.sleep(0.1)
                results = []
                if success:
                    kinds = range(1, 11) if all_templates else (1, 2) if mode == "silent" else (1,)
                    for kind in kinds:
                        publish(channel, kind, "recipient@почта.рф" if mode == "idn" else TO)
                        encrypted, msg = server.messages.get(timeout=5 if mode == "silent" else 12)
                        if mode == "term":
                            proc.stdin.close()
                            assert proc.stdout.readline().strip() == b"TERM"
                            server.release.set()
                        assert encrypted == (mode in ("starttls", "implicit", "fallback"))
                        expected_to = "recipient@xn--80a1acny.xn--p1ai" if mode == "idn" else TO
                        assert (
                            msg["To"].addresses[0].addr_spec == expected_to
                            and msg["From"].addresses[0].addr_spec == SENDER
                        )
                        assert str(msg["Subject"]).rstrip() == TITLE.rstrip(), msg["Subject"]
                        assert msg.get_content_type() == "text/html"
                        html = msg.get_content().replace("\r\n", "\n").strip()
                        results.append(html)
                    assert (b"AUTH" in server.commands) == auth
                    if mode == "fallback":
                        assert server.commands.count(b"AUTH") == 2
                    if mode == "helo":
                        assert b"HELO" in server.commands
                    if binary != "dotnet" and all_templates:
                        key = publish(channel, 1, message_type="Different")
                        assert receive(channel, QUEUE + "_skipped")[0]["messageId"] == key
                else:
                    fault = channel.queue_declare("", exclusive=True).method.queue
                    channel.queue_bind(fault, FAULT)
                    key = publish(channel, 1)
                    error, headers = receive(channel, QUEUE + "_error")
                    assert error["messageId"] == key and headers["MT-Reason"] == "fault", (
                        error["messageId"],
                        key,
                        headers,
                    )
                    if mode == "refused":
                        assert "curl 64" in headers["MT-Fault-Message"]
                    event = receive(channel, fault)[0]
                    assert event["message"]["faultedMessageId"] == key
                    assert event["messageType"] == [
                        f"urn:message:MassTransit:Fault[[{EMAIL}]]",
                        "urn:message:MassTransit:Fault[[BarkCloud.Shared.Queue.Notifications:Notification]]",
                        "urn:message:MassTransit:Fault",
                    ]
                    assert server.messages.empty()
                    assert server.commands.count(b"AUTH") == (1 if mode == "lost-tls" else 0)
                if binary == "dotnet":
                    mq.sleep(0.3)
            if binary != "dotnet":
                end = time.monotonic() + 5
                while (state := channel.queue_declare(QUEUE, passive=True).method).consumer_count:
                    assert time.monotonic() < end
                    mq.sleep(0.05)
                assert state.message_count == 0, "Delivery requeued on shutdown"
                assert channel.queue_declare(QUEUE + "_error", passive=True).method.message_count == 0
            print(binary, mode, insecure, auth, "sent" if success else "rejected", len(results), flush=True)
            return results


def main():
    binary, protoc = sys.argv[1:]
    with tempfile.TemporaryDirectory() as tmp:
        key = Path(tmp) / "key.pem"
        cert = Path(tmp) / "cert.pem"
        subprocess.run(
            [
                "openssl",
                "req",
                "-x509",
                "-newkey",
                "rsa:2048",
                "-nodes",
                "-keyout",
                key,
                "-out",
                cert,
                "-addext",
                "subjectAltName=IP:127.0.0.1",
                "-days",
                "1",
                "-subj",
                "/CN=localhost",
            ],
            stderr=subprocess.DEVNULL,
            check=True,
        )
        tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        tls.load_cert_chain(cert, key)
        original = run("dotnet", protoc, tls, all_templates=True)
        actual = run(binary, protoc, tls, all_templates=True)
        assert original == actual, [n for n, (x, y) in enumerate(zip(original, actual), 1) if x != y]
        run(binary, protoc, tls, auth=False)
        run(binary, protoc, tls, mode="login")
        run(binary, protoc, tls, mode="fallback", insecure=False, ca=cert)
        run(binary, protoc, tls, mode="lost-tls", success=False)
        run(binary, protoc, tls, mode="idn")
        run(binary, protoc, tls, mode="helo", auth=False)
        run(binary, protoc, tls, mode="helo", auth=False, insecure=False, success=False)
        run(binary, protoc, tls, mode="tls-helo", success=False)
        run(binary, protoc, tls, mode="rejected", auth=False, success=False)
        run(binary, protoc, tls, mode="silent")
        run(binary, protoc, tls, mode="term")
        run(binary, protoc, tls, mode="starttls")
        run(binary, protoc, tls, mode="implicit")
        run(binary, protoc, tls, mode="starttls", insecure=False, ca=cert)
        run(binary, protoc, tls, insecure=False, success=False)
        run(binary, protoc, tls, mode="starttls", insecure=False, success=False)
        run(binary, protoc, tls, mode="broken", success=False)
        run(binary, protoc, tls, mode="refused", success=False)
        print("All ten templates and SMTP modes passed")


if __name__ == "__main__":
    main()
