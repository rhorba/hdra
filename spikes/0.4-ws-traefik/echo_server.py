"""Story 0.4 spike: minimal WebSocket echo server, Python stdlib only (RFC 6455 subset).

Echoes text/binary frames, answers ping with pong, closes on close. No timeouts of its own,
so any disconnect seen by the client comes from the path (Traefik, conntrack), not from here.
"""

import asyncio
import base64
import hashlib
import struct
import time

GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"


def log(*parts):
    print(time.strftime("%H:%M:%S"), *parts, flush=True)


async def read_frame(reader):
    b1, b2 = await reader.readexactly(2)
    opcode, masked, length = b1 & 0x0F, b2 & 0x80, b2 & 0x7F
    if length == 126:
        (length,) = struct.unpack("!H", await reader.readexactly(2))
    elif length == 127:
        (length,) = struct.unpack("!Q", await reader.readexactly(8))
    mask = await reader.readexactly(4) if masked else b"\0\0\0\0"
    data = bytearray(await reader.readexactly(length))
    for i in range(length):
        data[i] ^= mask[i % 4]
    return opcode, bytes(data)


def frame(opcode, data=b""):
    n = len(data)
    if n < 126:
        header = struct.pack("!BB", 0x80 | opcode, n)
    elif n < 65536:
        header = struct.pack("!BBH", 0x80 | opcode, 126, n)
    else:
        header = struct.pack("!BBQ", 0x80 | opcode, 127, n)
    return header + data


async def handle(reader, writer):
    peer = writer.get_extra_info("peername")
    request = await reader.readuntil(b"\r\n\r\n")
    headers = {}
    for line in request.decode("latin-1").split("\r\n")[1:]:
        if ":" in line:
            k, v = line.split(":", 1)
            headers[k.strip().lower()] = v.strip()
    key = headers.get("sec-websocket-key")
    if headers.get("upgrade", "").lower() != "websocket" or not key:
        writer.write(b"HTTP/1.1 200 OK\r\nContent-Length: 3\r\nConnection: close\r\n\r\nok\n")
        await writer.drain()
        writer.close()
        return
    accept = base64.b64encode(hashlib.sha1((key + GUID).encode()).digest()).decode()
    writer.write(
        (
            "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
            f"Sec-WebSocket-Accept: {accept}\r\n\r\n"
        ).encode()
    )
    await writer.drain()
    opened = time.monotonic()
    log("open", peer)
    try:
        while True:
            opcode, data = await read_frame(reader)
            if opcode in (1, 2):
                writer.write(frame(opcode, data))
            elif opcode == 9:
                writer.write(frame(10, data))
            elif opcode == 8:
                writer.write(frame(8, data[:2]))
                await writer.drain()
                break
            await writer.drain()
    except (asyncio.IncompleteReadError, ConnectionError) as e:
        log("dropped", peer, type(e).__name__)
    log("closed", peer, f"after {time.monotonic() - opened:.0f}s")
    writer.close()


async def main():
    server = await asyncio.start_server(handle, "0.0.0.0", 8080)
    log("listening on 8080")
    async with server:
        await server.serve_forever()


if __name__ == "__main__":
    asyncio.run(main())
