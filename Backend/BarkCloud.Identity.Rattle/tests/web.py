"""gRPC-Web over the Identity server's cleartext HTTP/2 listener, without browser dependencies."""

import base64
import socket

_API = "/barkcloud.identity.IdentityApi/"
_BINARY = "application/grpc-web"
_TEXT = "application/grpc-web-text"
_EMPTY = b"\0" * 5


def _frame(kind, flags, stream, payload=b""):
    return len(payload).to_bytes(3, "big") + bytes([kind, flags]) + stream.to_bytes(4, "big") + payload


def _literal(value):
    data = value.encode()
    length = len(data)
    prefix = bytearray([min(length, 127)])
    if length >= 127:
        length -= 127
        while length >= 128:
            prefix.append(128 + length % 128)
            length //= 128
        prefix.append(length)
    return bytes(prefix) + data


def _field(key, value):
    # The shared HPACK encoder emits literal fields without indexing.
    return b"\0" + _literal(key) + _literal(value)


def _request(port, path, headers, body=_EMPTY, method="POST"):
    fields = [
        (":method", method),
        (":scheme", "http"),
        (":authority", f"127.0.0.1:{port}"),
        (":path", path),
        ("origin", "https://example.invalid"),
        *headers,
    ]
    block = b"".join(_field(k, v) for k, v in fields)
    wire = b"PRI * HTTP/2.0\r\n\r\nSM\r\n\r\n" + _frame(4, 0, 0)
    wire += _frame(1, 4 if body else 5, 1, block)
    if body:
        wire += _frame(0, 1, 1, body)
    with socket.create_connection(("127.0.0.1", port), timeout=5) as conn, conn.makefile("rb") as reader:
        conn.sendall(wire)
        first = None
        content = bytearray()
        while True:
            frame = reader.read(9)
            assert len(frame) == 9
            length = int.from_bytes(frame[:3], "big")
            kind, flags = frame[3:5]
            payload = reader.read(length)
            assert len(payload) == length
            if kind == 4 and flags == 0:
                conn.sendall(_frame(4, 1, 0))
            if int.from_bytes(frame[5:], "big") != 1:
                assert kind != 7
                continue
            if kind == 1 and first is None:
                first = payload
            if kind == 0:
                content.extend(payload)
            assert kind != 3
            if flags & 1:
                assert _field("access-control-allow-origin", "*") in first
                return first, bytes(content)


def check_web(port, token):
    path = _API + "ListOtpVerification"
    headers = [
        ("access-control-request-method", "POST"),
        ("access-control-request-headers", "x-auth-token,content-type"),
    ]
    head, body = _request(port, path, headers, b"", "OPTIONS")
    assert _field(":status", "204") in head and not body
    assert _field("access-control-allow-methods", "POST") in head
    assert _field("access-control-allow-headers", "x-auth-token,content-type") in head
    expected = b"\0\0\0\0\x02\x08\x01\x80\0\0\0\x10grpc-status: 0\r\n"
    padded = base64.b64encode(_EMPTY[:2]) + base64.b64encode(_EMPTY[2:])
    for content, accept, envelope in (
        (_BINARY, _BINARY, _EMPTY),
        (_TEXT, _TEXT, padded),
        (_TEXT, None, base64.b64encode(_EMPTY)),
        (_BINARY, _TEXT, _EMPTY),
    ):
        headers = [("content-type", content + "+proto"), ("x-auth-token", token)]
        if accept:
            headers.append(("accept", accept))
        head, body = _request(port, path, headers, envelope)
        assert head.startswith(b"\x88") and _field("content-type", accept or _BINARY) in head
        assert (
            _field(
                "access-control-expose-headers",
                "grpc-status,grpc-message,grpc-status-details-bin,x-error-code",
            )
            in head
        )
        assert (base64.b64decode(body, validate=True) if accept == _TEXT else body) == expected
    head, body = _request(port, path, [("content-type", _BINARY)])
    assert _field(":status", "401") in head and _field("www-authenticate", "Bearer") in head and not body
    head, body = _request(port, _API + "ResetPassword", [("content-type", _BINARY)])
    assert not body and _field("grpc-status", "9") in head
    assert _field("x-error-code", "55872FA3-4F77-4C5A-B471-C25699BA20C0") in head and b"grpc-message" in head
    # No RST_STREAM here. The server has to honor the timeout itself.
    head, body = _request(port, _API + "ResetPassword", [("content-type", _BINARY), ("grpc-timeout", "1n")])
    assert not body and _field("grpc-status", "4") in head
    head, body = _request(port, _API + "ResetPassword", [("content-type", _TEXT)], b"AA==x")
    assert not body and _field("grpc-status", "13") in head
    for service in (
        "identity.ServiceCredentialsApi/GetServiceToken",
        "session_revocation.SessionRevocationApi/GetRevokedSessions",
    ):
        head, body = _request(port, "/barkcloud." + service, [("content-type", _BINARY)])
        assert _field(":status", "415") in head and not body
