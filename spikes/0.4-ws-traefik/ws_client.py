"""Story 0.4 spike client, Python stdlib only.

  python ws_client.py ping <url> <seconds> <interval>   # ping + text echo every <interval> s
  python ws_client.py idle <url> <seconds>              # one echo, silence for <seconds>, one echo

TLS verification is off on purpose: the spike route uses Traefik's default self-signed cert.
Exit code 0 = connection survived and every reply arrived.
"""

import base64
import os
import socket
import ssl
import struct
import sys
import time
from urllib.parse import urlparse

T0 = time.monotonic()


def log(*parts):
    print(f"[{time.monotonic() - T0:7.1f}s]", *parts, flush=True)


def connect(url):
    u = urlparse(url)
    port = u.port or (443 if u.scheme == "wss" else 80)
    sock = socket.create_connection((u.hostname, port), timeout=15)
    if u.scheme == "wss":
        ctx = ssl.create_default_context()
        ctx.check_hostname = False
        ctx.verify_mode = ssl.CERT_NONE
        sock = ctx.wrap_socket(sock, server_hostname=u.hostname)
    key = base64.b64encode(os.urandom(16)).decode()
    sock.sendall(
        (
            f"GET {u.path or '/'} HTTP/1.1\r\nHost: {u.hostname}\r\nUpgrade: websocket\r\n"
            f"Connection: Upgrade\r\nSec-WebSocket-Key: {key}\r\nSec-WebSocket-Version: 13\r\n\r\n"
        ).encode()
    )
    response = b""
    while b"\r\n\r\n" not in response:
        chunk = sock.recv(4096)
        if not chunk:
            raise ConnectionError("closed during handshake")
        response += chunk
    status = response.split(b"\r\n", 1)[0].decode()
    if " 101 " not in status:
        raise ConnectionError(f"handshake refused: {status}")
    sock.settimeout(None)
    return sock


def send(sock, opcode, data=b""):
    mask = os.urandom(4)
    n = len(data)
    header = struct.pack("!BB", 0x80 | opcode, 0x80 | n) if n < 126 else struct.pack("!BBH", 0x80 | opcode, 0xFE, n)
    sock.sendall(header + mask + bytes(b ^ mask[i % 4] for i, b in enumerate(data)))


def recv_exact(sock, n):
    buf = b""
    while len(buf) < n:
        chunk = sock.recv(n - len(buf))
        if not chunk:
            raise ConnectionError("connection closed by peer/path")
        buf += chunk
    return buf


def recv(sock, timeout):
    sock.settimeout(timeout)
    b1, b2 = recv_exact(sock, 2)
    n = b2 & 0x7F
    if n == 126:
        (n,) = struct.unpack("!H", recv_exact(sock, 2))
    data = recv_exact(sock, n)
    return b1 & 0x0F, data


def expect(sock, opcode, payload):
    got_op, got = recv(sock, 10)
    if got_op == 8:
        raise ConnectionError(f"server/path sent close {got[:2].hex()}")
    if (got_op, got) != (opcode, payload):
        raise ConnectionError(f"unexpected frame op={got_op} {got!r}")


def run_ping(url, seconds, interval):
    sock = connect(url)
    log("connected")
    n = 0
    while time.monotonic() - T0 < seconds:
        n += 1
        t = time.monotonic()
        send(sock, 9, f"p{n}".encode())
        expect(sock, 10, f"p{n}".encode())
        send(sock, 1, f"m{n}".encode())
        expect(sock, 1, f"m{n}".encode())
        log(f"round {n}: pong + echo in {1000 * (time.monotonic() - t):.0f} ms")
        time.sleep(interval)
    send(sock, 8, struct.pack("!H", 1000))
    log(f"PASS: {n} rounds, connection held {time.monotonic() - T0:.0f}s")


def run_idle(url, seconds):
    sock = connect(url)
    send(sock, 1, b"before")
    expect(sock, 1, b"before")
    log(f"connected, echo ok; silent for {seconds}s")
    time.sleep(seconds)
    send(sock, 1, b"after")
    expect(sock, 1, b"after")
    send(sock, 8, struct.pack("!H", 1000))
    log(f"PASS: echo after {seconds}s of silence")


if __name__ == "__main__":
    mode, url = sys.argv[1], sys.argv[2]
    try:
        if mode == "ping":
            run_ping(url, int(sys.argv[3]), int(sys.argv[4]))
        else:
            run_idle(url, int(sys.argv[3]))
    except Exception as e:  # noqa: BLE001 — the spike reports whatever broke the connection
        log(f"FAIL: {type(e).__name__}: {e}")
        sys.exit(1)
