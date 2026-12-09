#!/usr/bin/env python3
"""PocketDesk 冒烟测试：先启动服务（建议 --dry-run），再运行本脚本。"""
from __future__ import annotations

import argparse
import base64
import json
import os
import socket
import struct
import time
import urllib.error
import urllib.request
from pathlib import Path

SECRET = Path.home() / ".pocketdesk" / "secret.json"
PORT = 18788


def req(path: str, method: str = "GET", data: dict | None = None,
        token: str | None = None) -> tuple[int, bytes, dict]:
    url = f"http://127.0.0.1:{PORT}" + path
    headers = {}
    if token:
        headers["Authorization"] = "Bearer " + token
    body = None
    if data is not None:
        body = json.dumps(data).encode()
        headers["Content-Type"] = "application/json"
    r = urllib.request.Request(url, data=body, headers=headers, method=method)
    try:
        with urllib.request.urlopen(r, timeout=5) as resp:
            return resp.status, resp.read(), dict(resp.headers)
    except urllib.error.HTTPError as e:
        return e.code, e.read(), dict(e.headers)


def ws_roundtrip(port: int, token: str) -> dict:
    s = socket.create_connection(("127.0.0.1", port), timeout=5)
    key = base64.b64encode(os.urandom(16)).decode()
    s.sendall((
        f"GET /ws?token={token} HTTP/1.1\r\nHost: 127.0.0.1:{port}\r\n"
        "Upgrade: websocket\r\nConnection: Upgrade\r\n"
        f"Sec-WebSocket-Key: {key}\r\nSec-WebSocket-Version: 13\r\n\r\n"
    ).encode())
    header = b""
    while b"\r\n\r\n" not in header:
        header += s.recv(4096)
    assert header.startswith(b"HTTP/1.1 101"), header[:200]

    payload = json.dumps({"t": "ping", "id": 123}).encode()
    mask = os.urandom(4)
    masked = bytes(b ^ mask[i % 4] for i, b in enumerate(payload))
    s.sendall(bytes([0x81, 0x80 | len(payload)]) + mask + masked)

    b1, b2 = s.recv(2)
    length = b2 & 0x7F
    if length == 126:
        length = struct.unpack("!H", s.recv(2))[0]
    data = b""
    while len(data) < length:
        data += s.recv(length - len(data))
    s.close()
    return json.loads(data.decode())


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--port", type=int, default=18788)
    args = ap.parse_args()
    global PORT
    PORT = args.port
    secret = json.loads(SECRET.read_text(encoding="utf-8"))
    token = secret["token"]

    checks = []

    def check(name: str, ok: bool, detail: str = "") -> None:
        checks.append(ok)
        print(("  PASS  " if ok else "  FAIL  ") + name + ("  " + detail if detail else ""))

    status, body, _ = req("/api/info")
    info = json.loads(body)
    check("GET /api/info", status == 200 and info.get("ok"), str(info))

    status, body, _ = req("/")
    check("GET / (手机页面)", status == 200 and b"PocketDesk" in body)

    status, _, _ = req("/api/check")
    check("未配对访问被拒绝", status == 401)

    status, body, _ = req("/api/pair", "POST", {"code": "000000"})
    check("错误配对码被拒绝", status == 403)

    status, body, _ = req("/api/pair", "POST", {"code": secret["code"]})
    paired = json.loads(body)
    # 配对是异步的：先拿 ticket，再轮询状态（命令行模式无界面，会自动同意）
    ticket = paired.get("ticket", "")
    state = None
    for _ in range(50):
        if not ticket:
            break
        st, sb, _ = req("/api/pair/status?ticket=" + ticket)
        state = json.loads(sb)
        if state.get("state") != "pending":
            break
        time.sleep(0.1)
    check("正确配对码换取令牌",
          status == 200 and bool(ticket) and (state or {}).get("token") == token,
          str(state))

    status, body, _ = req("/api/check", token=token)
    check("令牌校验通过", status == 200)

    status, body, _ = req("/api/command", "POST", {"t": "move", "dx": 4, "dy": -2}, token)
    check("HTTP 指令通道", status == 200)

    reply = ws_roundtrip(PORT, token)
    check("WebSocket 往返", reply.get("t") == "pong" and reply.get("id") == 123, str(reply))

    status, body, headers = req("/api/screen?scale=0.5", token=token)
    check("屏幕截图", status == 200 and body[:3] == b"\xff\xd8\xff",
          f"{len(body)} bytes")

    req("/api/resume", "POST", token=token)
    print(f"\n{sum(checks)}/{len(checks)} 项通过")


if __name__ == "__main__":
    main()
