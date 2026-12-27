"""Exercise HTTP/2 cancellation and flow control on the disposable Users database."""
from contextlib import closing, contextmanager
import socket
import subprocess as sp
import time

import grpc


def frame(kind, flags, stream, payload=b""):
    return len(payload).to_bytes(3, "big") + bytes([kind, flags]) + stream.to_bytes(4, "big") + payload


def literal(value):
    data = value.encode()
    size = len(data)
    prefix = bytearray([min(size, 127)])
    if size >= 127:
        size -= 127
        while size >= 128:
            prefix.append(128 + size % 128)
            size //= 128
        prefix.append(size)
    return bytes(prefix) + data


def request(port, path, token, message):
    fields = [(":method", "POST"), (":scheme", "http"), (":authority", f"127.0.0.1:{port}"),
              (":path", path), ("content-type", "application/grpc"), ("x-auth-token", token)]
    headers = b"".join(b"\0" + literal(k) + literal(v) for k, v in fields)
    body = message.SerializeToString()
    # SETTINGS_INITIAL_WINDOW_SIZE = 0.
    return (b"PRI * HTTP/2.0\r\n\r\nSM\r\n\r\n" + frame(4, 0, 0, b"\0\4" + bytes(4))
            + frame(1, 4, 1, headers) + frame(0, 1, 1, b"\0" + len(body).to_bytes(4, "big") + body))


def frames(conn):
    with conn.makefile("rb") as reader:
        while True:
            header = reader.read(9)
            assert len(header) == 9, "connection closed before response completed"
            kind, flags = header[3:5]
            payload = reader.read(int.from_bytes(header[:3], "big"))
            if kind == 4 and not flags:
                conn.sendall(frame(4, 1, 0))
            assert kind not in (3, 7), (kind, payload)
            yield kind, flags, payload


def cancel_queued_write(port, contracts, token, psql, sql):
    # Hold the entire worker pool in SELECT until the reader has processed RST_STREAM.
    with grpc.insecure_channel(f"127.0.0.1:{port}") as channel, sp.Popen(
        psql, stdin=sp.PIPE, stdout=sp.PIPE, text=True
    ) as locker:
        locker.stdin.write('BEGIN; LOCK TABLE "Users" IN ACCESS EXCLUSIVE MODE; SELECT 1;\n')
        locker.stdin.flush()
        assert locker.stdout.readline().strip() == "1"
        path, query, reply = contracts.method("barkcloud.users.UsersApi", "GetUser")
        get = channel.unary_unary(path, query.SerializeToString, reply.FromString)
        reads = [get.future(query(), metadata=[("x-auth-token", token)], timeout=15) for _ in range(32)]
        deadline = time.monotonic() + 10
        while sql("rt", """SELECT count(*) FROM pg_locks WHERE relation='"Users"'::regclass
                           AND mode='AccessShareLock' AND NOT granted""") != "32":
            if time.monotonic() >= deadline:
                raise AssertionError("did not observe all 32 blocked workers")
        path, change, _ = contracts.method("barkcloud.users.UsersApi", "ChangeBio")
        with socket.create_connection(("127.0.0.1", port), timeout=5) as conn:
            conn.sendall(request(port, path, token, change(bio="cancelled"))
                         + frame(3, 0, 1, (8).to_bytes(4, "big")) + frame(6, 0, 0, b"rst done"))
            assert (6, 1, b"rst done") in frames(conn)
            locker.communicate("ROLLBACK;\n", timeout=5)
            for call in reads:
                assert call.result().user.id == 1


@contextmanager
def blocked_response(port, wire):
    with socket.create_connection(("127.0.0.1", port), timeout=5) as conn, closing(frames(conn)) as incoming:
        conn.sendall(wire)
        for kind, flags, _ in incoming:
            assert kind != 0, "DATA sent despite zero window"
            if kind == 1:
                assert not flags & 1
                break
        yield conn, incoming


def drain_response(port, contracts, token, process, log):
    path, query, reply = contracts.method("barkcloud.users.UsersApi", "GetUser")
    wire = request(port, path, token, query())
    # Neither a disconnected client nor a reset stream should delay shutdown.
    with blocked_response(port, wire):
        pass
    with blocked_response(port, wire) as (reset, events), blocked_response(port, wire) as (conn, incoming):
        reset.sendall(frame(3, 0, 1, (8).to_bytes(4, "big")) + frame(6, 0, 0, b"rst done"))
        assert (6, 1, b"rst done") in events
        process.stdin.close()
        deadline = time.monotonic() + 4
        while "SIGTERM received" not in log.read_text(encoding="utf8"):
            if time.monotonic() >= deadline:
                raise AssertionError("SIGTERM was not observed")
            time.sleep(0.01)
        # A partial WINDOW_UPDATE must keep the rest pending through the next write.
        conn.sendall(frame(8, 0, 1, (1).to_bytes(4, "big")))
        first = next(payload for kind, _, payload in incoming if kind == 0)
        assert first == b"\0"
        body = bytearray(first)
        conn.sendall(frame(8, 0, 1, (65535).to_bytes(4, "big")))
        for kind, flags, payload in incoming:
            if kind == 0:
                body.extend(payload)
            if kind == 1 and flags & 1:
                assert literal("grpc-status") + literal("0") in payload
                break
        assert int.from_bytes(body[1:5], "big") == len(body) - 5
        assert reply.FromString(bytes(body[5:])).user.id == 1
        assert process.wait(timeout=4) == 0
