"""Local TLS transport for Files. The Rattle process handles HTTP and SigV4."""
import asyncio
import ssl
import sys
from pathlib import Path

context = ssl.create_default_context()


async def copy(reader, writer, tls=None):
    while data := await reader.read(65536):
        writer.write(data if tls is None else len(data).to_bytes(4, "big") + data)
        await writer.drain()
    if tls is not None:
        # asyncio also signals EOF on a TCP FIN without close_notify. Only confirm
        # a clean end to Files if the TLS shutdown handshake actually completed.
        tls.unwrap()
        writer.write(bytes(4))
        await writer.drain()


async def tunnel(reader, writer):
    remote = None
    tasks = []
    try:
        async with asyncio.timeout(15):
            address = (await reader.readuntil(b"\n"))[:-1].decode("ascii")
            host, port = address.rsplit(":", 1)
            host = host.removeprefix("[").removesuffix("]")
            if not host or not 1 <= int(port) <= 65535:
                raise ValueError("Invalid destination")
            upstream, remote = await asyncio.open_connection(
                host, int(port), ssl=context, server_hostname=host
            )
        # Version 2 frames the response only. No credentials before a verified handshake.
        tls = remote.get_extra_info("ssl_object")
        if tls is None:
            raise OSError("Missing TLS session")
        writer.write(b"\x02")
        await writer.drain()
        tasks = [asyncio.create_task(copy(reader, remote)), asyncio.create_task(copy(upstream, writer, tls))]
        done, pending = await asyncio.wait(tasks, return_when=asyncio.FIRST_COMPLETED)
        # S3 may reject a PUT before consuming the body. Let its response drain.
        if tasks[0] in done and tasks[0].exception() and tasks[1] in pending:
            await asyncio.wait(pending, timeout=2)
    except (OSError, ValueError, asyncio.IncompleteReadError, asyncio.LimitOverrunError) as exc:
        print(f"S3 TLS connection failed: {exc}", file=sys.stderr)
    finally:
        for task in tasks:
            task.cancel()
        if tasks:
            for result in await asyncio.gather(*tasks, return_exceptions=True):
                if isinstance(result, Exception):
                    print(f"S3 TLS transfer failed: {result}", file=sys.stderr)
        writer.close()
        if remote:
            remote.close()


async def main():
    async with await asyncio.start_server(tunnel, "127.0.0.1", 0, limit=512) as server:
        Path(sys.argv[1]).write_text(str(server.sockets[0].getsockname()[1]))
        await server.serve_forever()


if __name__ == "__main__":
    asyncio.run(main())
