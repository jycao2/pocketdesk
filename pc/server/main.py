#!/usr/bin/env python3
"""PocketDesk · 手机遥控电脑 —— PC 端本地服务（仅 Python 标准库 + PIL）。"""
from __future__ import annotations

import argparse
import base64
import hashlib
import html
import html.parser
import json
import os
import re
import socket
import struct
import subprocess
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, unquote, urlsplit
import urllib.request

from input_ctl import enable_dpi_awareness
from screen import capture as capture_screen

IS_MAC = sys.platform == "darwin"
IS_WIN = sys.platform == "win32"
_MAC_AX_WARNED = False
_WIN_SEND_WARNED = False

ROOT = Path(__file__).resolve().parent.parent          # pc/
PROJECT = ROOT.parent                                   # 仓库根目录
# 手机端页面在 mobile/web；PyInstaller 打包后位于 _MEIPASS/web
if getattr(sys, "frozen", False):
    WEB = Path(getattr(sys, "_MEIPASS", ROOT)) / "web"
else:
    WEB = PROJECT / "mobile" / "web"
SECRET_PATH = Path.home() / ".pocketdesk" / "secret.json"
def _load_version() -> str:
    """版本号来自项目根的 VERSION 文件（打包时随包携带，每次打包自动 +1）。"""
    bases = [PROJECT, ROOT]
    if getattr(sys, "frozen", False):
        bases.insert(0, Path(getattr(sys, "_MEIPASS", ROOT)))
    for base in bases:
        try:
            v = (base / "VERSION").read_text(encoding="utf-8").strip()
            if v:
                return v
        except Exception:
            pass
    return "1.0.0"


def _load_channel() -> str:
    """构建渠道：只有 CI 正式发布构建设 PD_RELEASE=1，由 build_pc.py 写入 channel.txt 打进包内。
    源码直接运行、本地 build_pc.py 打包一律视为 beta 测试包。"""
    bases = [PROJECT, ROOT]
    if getattr(sys, "frozen", False):
        bases.insert(0, Path(getattr(sys, "_MEIPASS", ROOT)))
    for base in bases:
        try:
            c = (base / "channel.txt").read_text(encoding="utf-8").strip().lower()
            if c in ("release", "beta"):
                return c
        except Exception:
            pass
    return "beta"


APP_VERSION = _load_version()
APP_CHANNEL = _load_channel()
IS_BETA = APP_CHANNEL != "release"
# 展示用版本号：测试包带 -beta 后缀，正式包与 APP_VERSION 一致
APP_VERSION_LABEL = f"{APP_VERSION}-beta" if IS_BETA else APP_VERSION

DISCOVERY_PORT = 8790
DISCOVERY_MAGIC = b"POCKETDESK_DISCOVER"

WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
_LOG_HOOK = None

# ---------------- 应用内更新（GitHub Releases） ----------------
GH_REPO = "jycao2/pocketdesk"
_GH_CACHE: dict = {"t": 0.0, "data": None}


def _gh_request(url: str, timeout: int = 12) -> urllib.request.Request:
    return urllib.request.Request(url, headers={
        "User-Agent": "PocketDesk-Updater",
        "Accept": "application/vnd.github+json",
    })


class _HtmlToText(html.parser.HTMLParser):
    """Release 正文 HTML（atom 兜底路径提供的是 HTML）转纯文本，保留段落与列表结构。"""

    _HEAD = {"h1", "h2", "h3", "h4", "h5", "h6"}
    _BLOCK = {"p", "div", "br", "li", "ul", "ol", "pre", "blockquote", "tr", "table", "hr",
              "h1", "h2", "h3", "h4", "h5", "h6"}

    def __init__(self) -> None:
        super().__init__(convert_charrefs=True)
        self.parts: list[str] = []
        self._skip = 0

    def handle_starttag(self, tag, attrs):
        if tag in ("script", "style"):
            self._skip += 1
        if tag in self._HEAD:
            self.parts.append("\n【")
        elif tag in self._BLOCK:
            self.parts.append("\n")
        if tag == "li":
            self.parts.append("• ")

    def handle_endtag(self, tag):
        if tag in ("script", "style") and self._skip:
            self._skip -= 1
        if tag in self._HEAD:
            self.parts.append("】\n")
        elif tag in self._BLOCK:
            self.parts.append("\n")

    def handle_data(self, data):
        if not self._skip:
            self.parts.append(data)


def _html_to_plain(raw: str) -> str:
    p = _HtmlToText()
    try:
        p.feed(raw or "")
        p.close()
    except Exception:  # noqa: BLE001 — 极端畸形 HTML 时退回正则粗暴剥标签
        return re.sub(r"\n{2,}", "\n", html.unescape(re.sub(r"<[^>]+>", "\n", raw or ""))).strip()
    text = "".join(p.parts).replace("\u00a0", " ")
    text = re.sub(r"[ \t]+", " ", text)
    text = re.sub(r" *\n *", "\n", text)
    text = re.sub(r"\n+• ", "\n• ", text)
    text = re.sub(r"\n{3,}", "\n\n", text)
    lines = [ln for ln in text.split("\n")
             if not re.match(r"^\s*(?:完整对比|Full Changelog|[-*_]{3,})", ln)]
    return "\n".join(lines).strip()


def _md_to_plain(md: str) -> str:
    """把 Release 正文（Markdown）转成适合弹窗直接显示的纯文本。

    更新日志来自 CHANGELOG.md 的对应段落，弹窗是 QPlainTextEdit / <pre>，
    不解析 Markdown，所以这里去掉标记符号，保留层级与项目符号。
    """
    out: list[str] = []
    for line in (md or "").replace("\r\n", "\n").split("\n"):
        s = line.rstrip()
        if re.match(r"^\s*(?:\*\*完整对比\*\*|Full Changelog)", s):
            continue                     # 版本对比链接不进弹窗
        if re.match(r"^\s*#{1,6}\s*安装包说明\s*$", s):
            continue                     # Release 专有的安装包表格，弹窗不展示
        if s.strip().startswith("|"):
            continue                     # Markdown 表格行（含分隔行）不进弹窗
        if re.match(r"^\s*[-*_]{3,}\s*$", s):
            out.append("")               # 分隔线转空行
            continue
        m = re.match(r"^(#{1,6})\s*(.+?)\s*#*$", s)
        if m:
            text = m.group(2)
            out.append(text if len(m.group(1)) >= 4 else f"【{text}】")
            out.append("")
            continue
        s = re.sub(r"^\s*[-*+]\s+", "• ", s)
        s = re.sub(r"!\[[^\]]*\]\([^)]*\)", "", s)          # 图片
        s = re.sub(r"\[([^\]]+)\]\([^)]*\)", r"\1", s)      # 链接留文字
        s = re.sub(r"\*\*([^*]+)\*\*", r"\1", s)
        s = re.sub(r"`([^`]+)`", r"\1", s)
        out.append(s)
    text = "\n".join(out)
    text = re.sub(r"\n{3,}", "\n\n", text).strip()
    return text


def _asset_ready(url: str, timeout: int = 8) -> bool:
    """只发 HEAD 确认安装包真的能下载。

    发版窗口期（Release 刚建、资产还在上传）或草稿状态下，按 tag 拼出来的下载地址会 404。
    以前这里直接信任 atom 里的版本号，客户端就会「弹窗说有新版 → 一点下载 404」。
    """
    try:
        req = urllib.request.Request(url, method="HEAD",
                                     headers={"User-Agent": "PocketDesk-Updater"})
        with urllib.request.urlopen(req, timeout=timeout) as r:
            return 200 <= int(getattr(r, "status", 200) or 200) < 300
    except Exception:  # noqa: BLE001 — 任何失败都视为「还没准备好」
        return False


def _release_from_atom() -> dict:
    """GitHub 匿名 API 限流（60 次/小时）时的兜底：解析 releases.atom（不限流）。

    逐个 entry 往下找，只返回安装包已经能下载的那个版本：
    atom 可能比资产上传更早出现新版本，直接取第一条会拿到 404 的地址。
    """
    import xml.etree.ElementTree as ET
    with urllib.request.urlopen(_gh_request(f"https://github.com/{GH_REPO}/releases.atom")) as r:
        root = ET.fromstring(r.read().decode("utf-8"))
    ns = {"a": "http://www.w3.org/2005/Atom"}
    entries = root.findall("a:entry", ns)
    if not entries:
        raise RuntimeError("无发布版本")
    last_version = ""
    for entry in entries:
        link = entry.findtext("a:id", default="", namespaces=ns)
        tag = link.rstrip("/").rsplit("/", 1)[-1] if link else ""
        if not tag:
            continue
        ver = tag.lstrip("v")
        last_version = last_version or ver
        title = entry.findtext("a:title", default="", namespaces=ns).strip()
        # content 为 HTML，转纯文本（保留标题/列表层级）
        raw = entry.findtext("a:content", default="", namespaces=ns) or ""
        notes = _html_to_plain(raw) or title or "暂无更新说明。"
        base = f"https://github.com/{GH_REPO}/releases/download/{tag}"
        apk_name = f"PocketDesk-v{ver}-android.apk"
        if not _asset_ready(f"{base}/{apk_name}"):
            continue  # 该版本安装包还没传上去，退回上一个可用版本
        return {
            "tag": tag,
            "version": ver,
            "notes": notes,
            "htmlUrl": f"https://github.com/{GH_REPO}/releases/tag/{tag}",
            "assets": [],
            "apk": {"name": apk_name, "url": f"{base}/{apk_name}", "size": 0},
        }
    raise RuntimeError(f"v{last_version} 的安装包还没上传完成")


def fetch_release_info(max_age: int = 600) -> dict:
    """查询 GitHub 最新 Release（带 10 分钟缓存），供手机端检查 APK 更新。

    优先走 REST API；被限流/失败时退回 releases.atom 兜底。
    """
    now = time.time()
    if _GH_CACHE["data"] and now - _GH_CACHE["t"] < max_age:
        return _GH_CACHE["data"]
    try:
        with urllib.request.urlopen(
                _gh_request(f"https://api.github.com/repos/{GH_REPO}/releases/latest")) as r:
            data = json.loads(r.read().decode("utf-8"))
        names = [str(a.get("name", "")) for a in data.get("assets", [])]
        apk = None
        for a in data.get("assets", []):
            if str(a.get("name", "")).endswith(".apk"):
                apk = {"name": str(a["name"]), "url": str(a["browser_download_url"]),
                       "size": int(a.get("size", 0))}
                break
        if not apk:
            # 没有安装包说明资产还没传完（或上传失败），不能拿它去提示用户更新
            raise RuntimeError("最新版本尚无安装包资产")
        info = {
            "tag": str(data.get("tag_name", "")),
            "version": str(data.get("tag_name", "")).lstrip("v"),
            "notes": _md_to_plain(str(data.get("body") or "")) or "暂无更新说明。",
            "htmlUrl": str(data.get("html_url", "")),
            "assets": names,
            "apk": apk,
        }
    except Exception:  # noqa: BLE001 — API 限流/断网时退回 atom feed
        info = _release_from_atom()
    _GH_CACHE.update(t=now, data=info)
    return info


def set_log_hook(hook) -> None:
    """GUI 接管日志输出。"""
    global _LOG_HOOK
    _LOG_HOOK = hook


def log(*parts: object) -> None:
    line = f"[{time.strftime('%H:%M:%S')}] " + " ".join(str(p) for p in parts)
    # 控制台默认 GBK（cp936）时，✓ / ✕ 这类符号会让 print 抛 UnicodeEncodeError，
    # 在配对确认线程里直接变成「配对确认线程出错」。这里按目标编码降级替换。
    try:
        enc = getattr(sys.stdout, "encoding", None) or "utf-8"
        print(line.encode(enc, "replace").decode(enc, "replace"), flush=True)
    except Exception:
        pass
    if _LOG_HOOK:
        try:
            _LOG_HOOK(line)
        except Exception:
            pass


class Discovery:
    """UDP 广播应答，让手机 App 自动找到电脑。"""

    def __init__(self, port: int):
        self.port = port
        self.stop_event = threading.Event()
        self.thread: threading.Thread | None = None

    def start(self) -> None:
        if self.thread and self.thread.is_alive():
            return
        self.stop_event.clear()
        self.thread = threading.Thread(target=self._run, daemon=True)
        self.thread.start()

    def stop(self) -> None:
        self.stop_event.set()

    def _run(self) -> None:
        sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
        try:
            sock.bind(("0.0.0.0", DISCOVERY_PORT))
        except OSError as exc:
            log("局域网发现端口绑定失败:", exc)
            sock.close()
            return
        sock.settimeout(0.5)
        ips = lan_addresses()
        while not self.stop_event.is_set():
            try:
                data, addr = sock.recvfrom(1024)
            except socket.timeout:
                continue
            except OSError:
                break
            if DISCOVERY_MAGIC not in data:
                continue
            # 按请求方网段重排：手机和电脑可能接了不同网卡的网段（如以太网 192.168.1.x、
            # Wi-Fi 192.168.31.x），把与手机同 /24 的地址放在最前，避免默认选中连不上的那张网卡。
            src = addr[0]
            ordered = sorted(ips, key=lambda ip: 0 if _same_subnet(ip, src) else 1)
            reply = json.dumps({
                "app": "PocketDesk", "port": self.port,
                "pc": socket.gethostname(), "ips": ordered,
            }, ensure_ascii=False).encode()
            try:
                sock.sendto(reply, addr)
            except OSError:
                pass
        sock.close()


def load_secret(reset: bool = False) -> dict:
    SECRET_PATH.parent.mkdir(parents=True, exist_ok=True)
    if SECRET_PATH.exists() and not reset:
        try:
            data = json.loads(SECRET_PATH.read_text(encoding="utf-8"))
            if data.get("code") and data.get("token"):
                return data
        except Exception:
            pass
    data = {
        "code": "".join(str((os.urandom(1)[0] % 10)) for _ in range(6)),
        "token": base64.urlsafe_b64encode(os.urandom(24)).decode().rstrip("="),
    }
    SECRET_PATH.write_text(json.dumps(data, indent=2), encoding="utf-8")
    return data


def _usable_ipv4(ip: str) -> bool:
    """过滤掉手机连不上、浏览器也打不开的虚拟/保留地址段。"""
    if ip.startswith("127.") or ip.startswith("169.254."):
        return False  # 环回 / 链路本地
    if ip.startswith(("198.18.", "198.19.")):
        return False  # RFC 2544 基准测试段（Clash/VPN TUN 虚拟网卡常用）
    if ip.startswith(("0.", "224.", "225.", "226.", "227.", "228.", "229.", "230.",
                      "231.", "232.", "233.", "234.", "235.", "236.", "237.", "238.",
                      "239.", "240.", "241.", "242.", "243.", "244.", "245.", "246.",
                      "247.", "248.", "249.", "250.", "251.", "252.", "253.", "254.")):
        return False  # 未指定 / 组播 / 保留段
    return True


def _same_subnet(ip: str, other: str, bits: int = 24) -> bool:
    """两个 IPv4 是否在同一 /24（家用网段足够，用于发现应答排序）。"""
    try:
        a = socket.inet_aton(ip)
        b = socket.inet_aton(other)
    except OSError:
        return False
    mask = (0xFFFFFFFF << (32 - bits)) & 0xFFFFFFFF
    av = int.from_bytes(a, "big") & mask
    bv = int.from_bytes(b, "big") & mask
    return av == bv


def lan_addresses() -> list[str]:
    ips = []
    try:
        for info in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET):
            ip = info[4][0]
            if ip.startswith("127."):
                continue
            if not _usable_ipv4(ip):
                continue
            if ip not in ips:
                ips.append(ip)
    except Exception:
        pass
    if not ips:
        try:
            s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
            s.connect(("223.5.5.5", 80))
            ips.append(s.getsockname()[0])
            s.close()
        except Exception:
            ips.append("127.0.0.1")
    return ips


def lan_addresses6() -> list[str]:
    """全局作用域 IPv6 地址（2xxx 开头），可用于公网 IPv6 直连。"""
    out = []
    try:
        for info in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET6):
            ip = info[4][0]
            pct = ip.find("%")
            if pct != -1:
                ip = ip[:pct]
            if ip.startswith(("fe80", "::1", "fc", "fd", "ff")):
                continue  # 跳过链路本地/环回/ULA
            if ip not in out:
                out.append(ip)
    except Exception:
        pass
    return out


# ---------- WebSocket 最小实现 ----------

def _recv_exact(sock: socket.socket, n: int) -> bytes:
    buf = bytearray()
    while len(buf) < n:
        chunk = sock.recv(n - len(buf))
        if not chunk:
            raise ConnectionError("client disconnected")
        buf.extend(chunk)
    return bytes(buf)


def _ws_send(sock: socket.socket, payload: bytes, opcode: int = 0x1) -> None:
    n = len(payload)
    header = bytearray([0x80 | opcode])
    if n < 126:
        header.append(n)
    elif n < 65536:
        header.append(126)
        header.extend(struct.pack("!H", n))
    else:
        header.append(127)
        header.extend(struct.pack("!Q", n))
    sock.sendall(bytes(header) + payload)


def _ws_send_text(sock: socket.socket, text: str) -> None:
    _ws_send(sock, text.encode("utf-8"))


def _ws_read(sock: socket.socket) -> tuple[int, str] | None:
    """返回 (opcode, text)，收到 close 返回 None。"""
    b1, b2 = _recv_exact(sock, 2)
    opcode = b1 & 0x0F
    masked = bool(b2 & 0x80)
    length = b2 & 0x7F
    if length == 126:
        length = struct.unpack("!H", _recv_exact(sock, 2))[0]
    elif length == 127:
        length = struct.unpack("!Q", _recv_exact(sock, 8))[0]
    if length > 1 << 20:
        raise ValueError("frame too large")
    mask = _recv_exact(sock, 4) if masked else None
    data = _recv_exact(sock, length)
    if mask:
        data = bytes(b ^ mask[i % 4] for i, b in enumerate(data))
    if opcode == 0x8:
        return None
    if opcode == 0x9:  # ping -> pong
        _ws_send(sock, data, opcode=0xA)
        return (0x9, "")
    if opcode in (0x1, 0x2):
        return (opcode, data.decode("utf-8", errors="replace"))
    return (opcode, "")


# ---------- 指令执行 ----------

class Controller:
    """把手机发来的 JSON 指令翻译成本机输入动作。"""

    SAFE_COMMANDS = (
        {"notepad": ["open", "-a", "TextEdit"],
         "explorer": ["open", "-a", "Finder"],
         "calc": ["open", "-a", "Calculator"]}
        if IS_MAC else
        {"notepad": "notepad.exe",
         "explorer": "explorer.exe",
         "calc": "calc.exe",
         "writepad": "write.exe"}
    )

    def __init__(self, dry_run: bool = False, quality: int = 72,
                 max_scale: float = 1.0,
                 custom_apps: list[dict] | None = None):
        self.dry_run = dry_run
        self.enabled = True
        self.lock = threading.RLock()
        self.clients = 0
        self.quality = max(20, min(95, int(quality)))
        self.max_scale = max(0.25, min(1.0, float(max_scale)))
        # 自定义打开程序：{name: path}，由电脑端设置注入，手机只能按 name 触发
        self.custom_apps: dict[str, str] = {}
        for app in (custom_apps or []):
            name = str(app.get("name", "")).strip()
            path = str(app.get("path", "")).strip()
            if name and path:
                self.custom_apps[name] = path
        self.sessions: dict[int, dict] = {}
        self._session_seq = 0
        self._last_ping = time.monotonic()
        # 自定义程序图标（base64 data URL），后台线程提取，避免阻塞启动
        self._app_icons: dict[str, str] = {}
        if self.custom_apps:
            threading.Thread(target=self._load_app_icons, daemon=True).start()

    # ---------- 自定义程序：去重 + 图标 ----------
    @staticmethod
    def _app_is_running(path: str) -> bool:
        """检查指定程序是否已在运行（按程序名匹配进程），已运行则不重复启动。"""
        try:
            exe = Path(path).name
            if not exe:
                return False
            if IS_MAC:
                r = subprocess.run(
                    ["pgrep", "-fl", exe], capture_output=True, timeout=4)
                return r.returncode == 0 and bool(r.stdout.strip())
            r = subprocess.run(
                ["tasklist", "/FI", f"IMAGENAME eq {exe}", "/FO", "CSV", "/NH"],
                capture_output=True, timeout=4,
                creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
            )
            # 中文 Windows 的 tasklist 输出是 GBK；有匹配时 CSV 行含 exe 名
            out = r.stdout.decode("gbk", "replace")
            return exe.lower() in out.lower()
        except Exception:
            return False  # 检查失败时保守启动，避免程序打不开

    def _load_app_icons(self) -> None:
        """后台提取各程序图标，转 PNG base64 data URL 缓存（Windows 专用）。"""
        if IS_MAC:
            return  # macOS 应用图标由 GUI 通过 NSWorkspace/文件图标提供，不做 PowerShell 提取
        for name, path in list(self.custom_apps.items()):
            if Path(path).is_dir():
                continue
            esc = str(path).replace("'", "''")
            script = (
                "Add-Type -AssemblyName System.Drawing;"
                f"$p='{esc}';"
                "try{ $ico=[System.Drawing.Icon]::ExtractAssociatedIcon($p);"
                "if($ico){ $ms=New-Object System.IO.MemoryStream;"
                "$bmp=$ico.ToBitmap();"
                "$bmp.Save($ms,[System.Drawing.Imaging.ImageFormat]::Png);"
                "Write-Output ([Convert]::ToBase64String($ms.ToArray()));"
                "$ms.Dispose(); $bmp.Dispose(); $ico.Dispose() } }catch{}"
            )
            try:
                encoded = base64.b64encode(script.encode("utf-16le")).decode("ascii")
                r = subprocess.run(
                    ["powershell", "-NoProfile", "-EncodedCommand", encoded],
                    capture_output=True, timeout=8,
                    creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
                )
                b64 = r.stdout.decode("utf-8", "replace").strip()
                if b64 and not b64.startswith("#") and len(b64) > 40:
                    self._app_icons[name] = "data:image/png;base64," + b64
            except Exception:
                pass

    # ---------- 设备会话 ----------
    @staticmethod
    def _device_model(ua: str) -> str:
        """从 User-Agent 解析设备型号，如 `22127PN0CC` / `M2102J20SG`。"""
        if not ua:
            return ""
        m = re.search(r"\(\s*Linux;\s*Android[^;]*;\s*([^)]+)\)", ua)
        if not m:
            return ""
        tok = m.group(1).split(";")[0].strip()
        tok = re.sub(r"\s*Build/.*$", "", tok).strip()
        return tok

    def add_session(self, ip: str, sock: socket.socket, ua: str = "") -> int:
        with self.lock:
            # 同一 IP 只保留一个连接：手机重连/网络切换会留下半开的旧连接，
            # 若不去重，同一台手机会被累加成 N 台（界面显示几十条、Toast 刷屏）。
            for old_sid in [s["id"] for s in self.sessions.values() if s["ip"] == ip]:
                old = self.sessions.pop(old_sid, None)
                if old:
                    try:
                        old["sock"].shutdown(socket.SHUT_RDWR)
                    except OSError:
                        pass
                    try:
                        old["sock"].close()
                    except OSError:
                        pass
                    log(f"清理同 IP 旧连接 {ip}（会话 {old_sid}）")
            self._session_seq += 1
            sid = self._session_seq
            model = self._device_model(ua)
            self.sessions[sid] = {
                "id": sid, "ip": ip, "sock": sock,
                "model": model or "未知设备",
                "since": time.time(), "last": time.time(),
                "kicked": False,
            }
            self.clients = len(self.sessions)
            name = model or "未知设备"
            log(f"{name} 已连接 {ip}（当前 {self.clients} 台）")
            return sid

    def touch_session(self, sid: int) -> bool:
        """收到客户端消息时刷新活动时间；返回 False 表示该设备已被强制断开。"""
        with self.lock:
            s = self.sessions.get(sid)
            if not s:
                return False
            s["last"] = time.time()
            return not s["kicked"]

    def poll_session(self, sid: int, max_idle: float = 30.0) -> bool:
        """socket 读超时轮询调用：仅在确实空闲过久/被踢时判死，不刷新活动时间。
        这样手机断网留下的半开连接会在超时后被清理，不会累积成多台。"""
        with self.lock:
            s = self.sessions.get(sid)
            if not s or s["kicked"]:
                return False
            if time.time() - s["last"] > max_idle:
                log(f"会话 {sid} 空闲超时，清理")
                return False
            return True

    def remove_session(self, sid: int) -> None:
        with self.lock:
            self.sessions.pop(sid, None)
            self.clients = len(self.sessions)
            log(f"手机已断开（当前 {self.clients} 台）")

    def kick(self, sid: int) -> bool:
        with self.lock:
            s = self.sessions.get(sid)
            if not s:
                return False
            s["kicked"] = True
            try:
                s["sock"].shutdown(socket.SHUT_RDWR)
            except OSError:
                pass
            try:
                s["sock"].close()
            except OSError:
                pass
            log(f"已强制断开设备 {s['ip']}")
            return True

    def session_info(self) -> list[dict]:
        with self.lock:
            return [
                {"id": s["id"], "ip": s["ip"], "model": s.get("model", "未知设备"),
                 "since": time.strftime("%H:%M:%S", time.localtime(s["since"])),
                 "last": time.strftime("%H:%M:%S", time.localtime(s["last"]))}
                for s in sorted(self.sessions.values(), key=lambda x: x["id"])
            ]

    def dispatch(self, msg: dict) -> dict | None:
        t = msg.get("t")
        if t == "ping":
            return {"t": "pong", "id": msg.get("id")}
        if not self.enabled:
            return {"t": "error", "message": "电脑端已紧急停止，需在电脑窗口输入 resume 恢复"}
        with self.lock:
            self._execute(msg)
        return None

    def _record(self, label: str, **kwargs: object) -> None:
        if self.dry_run:
            log("DRY-RUN", label, kwargs if kwargs else "")

    def _execute(self, msg: dict) -> None:
        global _MAC_AX_WARNED, _WIN_SEND_WARNED
        t = msg.get("t")
        if IS_WIN and not self.dry_run:
            import input_ctl
            input_ctl.reset_send_error()
        if IS_MAC and not self.dry_run and not _MAC_AX_WARNED:
            import input_ctl
            if not input_ctl.accessibility_trusted():
                _MAC_AX_WARNED = True
                log("⚠️ macOS 辅助功能未授权：点击/键盘输入会被系统忽略；"
                    "请到「系统设置 → 隐私与安全性 → 辅助功能」勾选 PocketDesk 并重启软件")
        if t == "move":
            dx = max(-2000, min(2000, int(msg.get("dx", 0))))
            dy = max(-2000, min(2000, int(msg.get("dy", 0))))
            self._record("move", dx=dx, dy=dy)
            if not self.dry_run:
                import input_ctl
                input_ctl.move(dx, dy)
        elif t == "move_abs":
            nx, ny = float(msg.get("x", 0.5)), float(msg.get("y", 0.5))
            self._record("move_abs", x=nx, y=ny)
            if not self.dry_run:
                import input_ctl
                input_ctl.move_abs(nx, ny)
        elif t == "click":
            btn = str(msg.get("button", "left"))
            self._record("click", button=btn)
            if not self.dry_run:
                import input_ctl
                input_ctl.click(btn)
        elif t in ("down", "up"):
            btn = str(msg.get("button", "left"))
            self._record(t, button=btn)
            if not self.dry_run:
                import input_ctl
                (input_ctl.button_down if t == "down" else input_ctl.button_up)(btn)
        elif t == "scroll":
            delta = max(-1200, min(1200, int(msg.get("delta", 0))))
            self._record("scroll", delta=delta)
            if not self.dry_run:
                import input_ctl
                input_ctl.scroll(delta)
        elif t == "key":
            names = msg.get("keys") or [msg.get("key")]
            names = [str(n) for n in names if n]
            self._record("key", keys=names)
            if not self.dry_run:
                import input_ctl
                input_ctl.combo(names)
        elif t == "keydown":
            self._record("keydown", key=msg.get("key"))
            if not self.dry_run:
                import input_ctl
                input_ctl.key_down(str(msg.get("key", "")))
        elif t == "keyup":
            self._record("keyup", key=msg.get("key"))
            if not self.dry_run:
                import input_ctl
                input_ctl.key_up(str(msg.get("key", "")))
        elif t == "text":
            self._record("text", length=len(str(msg.get("s", ""))))
            if not self.dry_run:
                import input_ctl
                input_ctl.type_text(str(msg.get("s", "")))
        elif t == "action":
            self._action(str(msg.get("name", "")))
        elif t == "stop":
            self.enabled = False
            log("!! 手机端触发紧急停止；在电脑窗口输入 resume 恢复")
        elif t == "resume":
            self.enabled = True
            log("控制已恢复")
        else:
            self._record("unknown", t=t)
        if IS_WIN and not self.dry_run and not _WIN_SEND_WARNED:
            import input_ctl
            err = input_ctl.last_send_error()
            if err:
                _WIN_SEND_WARNED = True
                log(f"⚠️ Windows SendInput 被系统拒绝（错误码 {err}）："
                    "若目标是管理员权限窗口，请以管理员身份运行 PocketDesk；"
                    "若处于远程桌面 / 锁屏会话，请回到本机交互桌面再试")

    def _power(self, label: str, cmd: list[str]) -> None:
        """关机 / 休眠：执行后手机端连接会断开，仅由手机端二次确认后触发。"""
        try:
            log(f"执行{label}：{' '.join(cmd)}")
            # shutdown / rundll32 都是控制台程序，隐藏它们的控制台窗口，
            # 否则手机端点「关机 / 休眠」会先闪一下黑框
            subprocess.Popen(cmd, shell=False, stdin=subprocess.DEVNULL,
                             creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
        except Exception as exc:  # noqa: BLE001
            log(f"{label}失败:", exc)

    def _action(self, name: str) -> None:
        self._record("action", name=name)
        if self.dry_run:
            return
        import input_ctl
        if IS_MAC:
            def _osascript(script: str) -> None:
                subprocess.Popen(
                    ["osascript", "-e", script], shell=False,
                    stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
                    stderr=subprocess.DEVNULL, start_new_session=True)

            actions = {
                "lock": lambda: _osascript(
                    'tell application "System Events" to keystroke "q" '
                    'using {control down, command down}'),
                "desktop": lambda: _osascript(
                    'tell application "System Events" to key code 103'),
                "taskview": lambda: input_ctl.combo(["CTRL", "UP"]),
                "taskmgr": lambda: subprocess.Popen(
                    ["open", "-a", "Activity Monitor"], shell=False),
                "screenshot": lambda: subprocess.Popen(
                    ["screencapture", "-x", str(
                        Path.home() / "Desktop" /
                        f"PocketDesk-{time.strftime('%Y%m%d-%H%M%S')}.png")],
                    shell=False),
                "mute": lambda: input_ctl.tap_key("VOLMUTE"),
                "volup": lambda: input_ctl.tap_key("VOLUP"),
                "voldown": lambda: input_ctl.tap_key("VOLDOWN"),
                "playpause": lambda: input_ctl.tap_key("PLAYPAUSE"),
                "next": lambda: input_ctl.tap_key("MEDIANEXT"),
                "prev": lambda: input_ctl.tap_key("MEDIAPREV"),
                "alt_tab": lambda: input_ctl.combo(["CMD", "TAB"]),
                "search": lambda: input_ctl.combo(["CMD", "SPACE"]),
                # 关机 / 休眠会让手机立刻断连，手机端已做二次确认后才下发
                "shutdown": lambda: self._power(
                    "关机", ["osascript", "-e",
                             'tell application "System Events" to shut down']),
                "sleep": lambda: self._power(
                    "休眠", ["osascript", "-e",
                             'tell application "System Events" to sleep']),
            }
        else:
            actions = {
                "lock": lambda: input_ctl.combo(["WIN", "L"]),
                "desktop": lambda: input_ctl.combo(["WIN", "D"]),
                "taskview": lambda: input_ctl.combo(["WIN", "TAB"]),
                "taskmgr": lambda: input_ctl.combo(["CTRL", "SHIFT", "ESC"]),
                "screenshot": lambda: input_ctl.tap_key("PRINTSCREEN"),
                "mute": lambda: input_ctl.tap_key("VOLMUTE"),
                "volup": lambda: input_ctl.tap_key("VOLUP"),
                "voldown": lambda: input_ctl.tap_key("VOLDOWN"),
                "playpause": lambda: input_ctl.tap_key("PLAYPAUSE"),
                "next": lambda: input_ctl.tap_key("MEDIANEXT"),
                "prev": lambda: input_ctl.tap_key("MEDIAPREV"),
                "alt_tab": lambda: input_ctl.combo(["ALT", "TAB"]),
                "search": lambda: input_ctl.combo(["WIN", "S"]),
                # 关机 / 休眠会让手机立刻断连，手机端已做二次确认后才下发
                "shutdown": lambda: self._power("关机", ["shutdown", "/s", "/t", "0"]),
                "sleep": lambda: self._power(
                    "休眠", ["rundll32.exe", "powrprof.dll,SetSuspendState", "0,1,0"]),
            }
        if name in actions:
            actions[name]()
        elif name.startswith("custom:"):
            # 自定义程序：手机只传名字，路径始终以电脑端配置为准（不接受手机传路径）
            app_name = name[len("custom:"):]
            path = self.custom_apps.get(app_name)
            if not path:
                log(f"自定义程序不存在或已被移除: {app_name}")
                return
            try:
                if Path(path).is_dir():
                    subprocess.Popen(
                        ["open", path] if IS_MAC else ["explorer.exe", path],
                        shell=False)
                    log(f"打开目录: {app_name} -> {path}")
                elif self._app_is_running(path):
                    log(f"程序已在运行，不重复启动: {app_name} -> {path}")
                else:
                    subprocess.Popen(path, shell=False)
                    log(f"启动自定义程序: {app_name} -> {path}")
            except Exception as exc:
                log(f"启动自定义程序失败 {app_name}:", exc)
        elif name in self.SAFE_COMMANDS:
            try:
                subprocess.Popen(self.SAFE_COMMANDS[name], shell=False)
            except Exception as exc:
                log("启动程序失败:", exc)


# ---------- HTTP 服务 ----------

class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    server_version = "PocketDesk/1.0"

    @property
    def app(self) -> "AppServer":
        return self.server  # type: ignore[return-value]

    def log_message(self, fmt: str, *args: object) -> None:
        # 静音默认访问日志，仅保留关键事件
        return

    def _json(self, obj: object, status: int = 200) -> None:
        body = json.dumps(obj, ensure_ascii=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(body)

    def _bytes(self, body: bytes, content_type: str, status: int = 200,
               extra: dict[str, str] | None = None) -> None:
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(body)))
        for k, v in (extra or {}).items():
            self.send_header(k, v)
        self.end_headers()
        self.wfile.write(body)

    def _token(self) -> str:
        auth = self.headers.get("Authorization", "")
        if auth.lower().startswith("bearer "):
            return auth[7:].strip()
        return parse_qs(urlsplit(self.path).query).get("token", [""])[0]

    def _authorized(self) -> bool:
        token = self._token()
        return bool(token) and token == self.app.secret["token"]

    def _body_json(self) -> dict:
        try:
            n = int(self.headers.get("Content-Length", "0"))
            return json.loads(self.rfile.read(n) or b"{}")
        except Exception:
            return {}

    def do_GET(self) -> None:
        path = urlsplit(self.path).path
        if path == "/ws":
            self._websocket()
            return
        if path in ("/", "/index.html"):
            self._serve_file(WEB / "index.html", "text/html; charset=utf-8")
            return
        if path == "/icon.svg":
            self._serve_file(WEB / "icon.svg", "image/svg+xml")
            return
        if path == "/manifest.webmanifest":
            manifest = {
                "name": "PocketDesk 掌中桌面",
                "short_name": "PocketDesk",
                "start_url": "/",
                "display": "standalone",
                "background_color": "#0b1020",
                "theme_color": "#0b1020",
                "icons": [{"src": "/icon.svg", "sizes": "any", "type": "image/svg+xml"}],
            }
            self._json(manifest)
            return
        if path == "/api/info":
            self._json({
                "ok": True, "app": "PocketDesk", "version": APP_VERSION,
                "pc": socket.gethostname(), "inputEnabled": self.app.controller.enabled,
                "platform": sys.platform,  # win32 / darwin：手机端可据此显示 Cmd 键等差异
                "dryRun": self.app.controller.dry_run,
                "saveDir": str(self.app.save_dir),
                # 自定义程序列表给手机端动态渲染按钮，只传名字不传路径；图标为 PNG data URL
                "customApps": [
                    {"name": n, "icon": self.app.controller._app_icons.get(n, "")}
                    for n in self.app.controller.custom_apps
                ],
            })
            return
        if path == "/api/pair/status":
            # 手机轮询异步配对结果（无需 token，配对前调用）
            ticket = parse_qs(urlsplit(self.path).query).get("ticket", [""])[0]
            if not ticket:
                self._json({"error": "缺少参数"}, 400)
                return
            self._json(self.app.pair_status(ticket))
            return
        if path == "/api/check":
            if not self._authorized():
                self._json({"error": "未配对"}, 401)
            else:
                self._json({"ok": True})
            return
        if path == "/api/update/check":
            # 手机端检查 APK 更新：由电脑代理查询 GitHub（手机可能连不上 GitHub）
            if not self._authorized():
                self._json({"error": "未配对"}, 401)
                return
            try:
                self._json({"ok": True, "release": fetch_release_info()})
            except Exception as exc:  # noqa: BLE001
                self._json({"ok": False, "error": f"查询发布信息失败：{exc}"})
            return
        if path == "/api/update/download":
            # 代理下载 GitHub Release 里的 APK：流式转发给手机（DownloadManager 拉取）
            if not self._authorized():
                self._json({"error": "未配对"}, 401)
                return
            self._proxy_update_download()
            return
        if path == "/api/screen":
            if not self._authorized():
                self._json({"error": "未配对"}, 401)
                return
            query = parse_qs(urlsplit(self.path).query)
            try:
                scale = min(self.app.controller.max_scale,
                            max(0.25, min(1.0, float(query.get("scale", ["0.75"])[0]))))
                # 流式刷新时可请求更低画质换流畅度，上限仍是设置里的清晰度
                try:
                    quality = max(30, min(95, int(query.get("quality",
                                    [self.app.controller.quality])[0])))
                    quality = min(quality, self.app.controller.quality)
                except ValueError:
                    quality = self.app.controller.quality
                # 分辨率档位：按目标高度等比缩放（480p/720p/1080p），上限受设置里的清晰度约束
                target_height = 0
                th = query.get("height", [None])[0]
                if th:
                    try:
                        target_height = max(240, min(2160, int(th)))
                    except ValueError:
                        target_height = 0
                body, w, h = capture_screen(scale, quality, target_height)
                self._bytes(body, "image/jpeg", extra={
                    "Cache-Control": "no-store",
                    "X-Screen-Size": f"{w}x{h}",
                })
            except Exception as exc:
                self._json({"error": f"截图失败: {exc}"}, 500)
            return
        self.send_error(404)

    def _serve_file(self, path: Path, content_type: str) -> None:
        try:
            self._bytes(path.read_bytes(), content_type, extra={"Cache-Control": "no-store"})
        except FileNotFoundError:
            self.send_error(404)

    def _proxy_update_download(self) -> None:
        """流式代理 GitHub Release 的 APK 给手机端（手机可能无法直连 GitHub）。"""
        query = parse_qs(urlsplit(self.path).query)
        asset = (query.get("asset", [""])[0] or "").strip()
        allowed = (f"https://github.com/{GH_REPO}/releases/download/",
                   "https://objects.githubusercontent.com/")
        if not asset.startswith(allowed):
            self._json({"error": "非法下载地址"}, 400)
            return
        name = asset.split("?")[0].rstrip("/").rsplit("/", 1)[-1] or "PocketDesk-update.apk"
        try:
            up = urllib.request.urlopen(_gh_request(asset, timeout=30))
        except Exception as exc:  # noqa: BLE001
            self._json({"error": f"获取更新包失败：{exc}"}, 502)
            return
        try:
            self.send_response(200)
            self.send_header("Content-Type", "application/vnd.android.package-archive")
            self.send_header("Content-Disposition", f'attachment; filename="{name}"')
            clen = up.headers.get("Content-Length")
            if clen:
                self.send_header("Content-Length", clen)
            self.end_headers()
            while True:
                chunk = up.read(1024 * 1024)
                if not chunk:
                    break
                self.wfile.write(chunk)
        except (ConnectionError, BrokenPipeError):
            pass  # 手机中途取消下载
        finally:
            up.close()

    def _upload(self) -> None:
        """手机传文件：原始字节流，文件名放 X-Filename 头（URL 编码）。"""
        raw_name = self.headers.get("X-Filename", "")
        name = os.path.basename(unquote(raw_name)).strip() if raw_name else ""
        if not name:
            self._json({"error": "缺少文件名"}, 400)
            return
        name = re.sub(r'[\\/:*?"<>|]', "_", name) or "file"
        try:
            n = int(self.headers.get("Content-Length", "0"))
        except ValueError:
            n = 0
        if n <= 0:
            self._json({"error": "空的文件内容"}, 400)
            return
        if n > 4 * 1024 * 1024 * 1024:
            self._json({"error": "文件超过 4GB 上限"}, 413)
            return
        ip = self.client_address[0]
        if self.app.upload_confirm and not self.app.upload_allowed(ip):
            # 批次确认已过期/未走确认流程：单文件再确认一次
            if not self.app.request_upload_approval(ip, 1, n):
                self._json({"error": "电脑端已拒绝接收该文件"}, 403)
                return
            self.app.approve_upload(ip)
        save_dir = self.app.save_dir
        try:
            save_dir.mkdir(parents=True, exist_ok=True)
            target = save_dir / name
            stem, suffix = target.stem, target.suffix
            i = 1
            while target.exists():
                target = save_dir / f"{stem} ({i}){suffix}"
                i += 1
            with open(target, "wb") as f:
                remaining = n
                while remaining > 0:
                    chunk = self.rfile.read(min(1 << 20, remaining))
                    if not chunk:
                        break
                    f.write(chunk)
                    remaining -= len(chunk)
        except OSError as exc:
            log(f"!! 保存文件失败: {exc}")
            self._json({"error": f"保存失败: {exc}"}, 500)
            return
        log(f"已接收文件 {name}（{n / 1024:.0f} KB）→ {target}")
        self._json({"ok": True, "path": str(target), "size": n})

    def do_POST(self) -> None:
        path = urlsplit(self.path).path
        if path == "/api/pair":
            ip = self.client_address[0]
            attempts = self.app.pair_attempts.setdefault(ip, [])
            attempts[:] = [t for t in attempts if time.time() - t < 300]
            if len(attempts) >= 10:
                self._json({"error": "尝试次数过多，5 分钟后再试"}, 429)
                return
            data = self._body_json()
            if str(data.get("code", "")) != self.app.secret["code"]:
                attempts.append(time.time())
                self._json({"error": "配对码不正确"}, 403)
                return
            attempts.clear()
            # 配对码正确不等于放行：首次配对需在电脑端确认（显示设备 IP 与型号）。
            # 关键：确认过程可能要等用户走到电脑点「允许」几十秒，不能同步阻塞这个 HTTP
            # 请求——移动网络 NAT 会回收长时间无数据的空闲连接，导致手机端 fetch 失败
            # （表现为「电脑弹了窗、点了允许，手机却提示无法连接」）。改为立即返回
            # 一个 ticket，后台线程负责弹窗确认，手机轮询 /api/pair/status 取结果。
            model = Controller._device_model(self.headers.get("User-Agent", ""))
            ip_clean = self.client_address[0].replace("::ffff:", "")
            ticket = self.app.begin_pair(ip_clean, model)
            self._json({"ok": True, "pending": True, "ticket": ticket})
            return
        if not self._authorized():
            self._json({"error": "未配对"}, 401)
            return
        if path == "/api/upload-ask":
            # 手机端上传前的批量确认：{count, total, names?} -> {ok: bool}
            data = self._body_json()
            try:
                count = max(1, int(data.get("count", 1)))
                total = max(0, int(data.get("total", 0)))
            except (TypeError, ValueError):
                count, total = 1, 0
            if not self.app.upload_confirm:
                self._json({"ok": True, "auto": True})
                return
            ok = self.app.request_upload_approval(
                self.client_address[0], count, total, data.get("names"))
            if ok:
                self.app.approve_upload(self.client_address[0])
            self._json({"ok": ok})
            return
        if path == "/api/upload":
            self._upload()
            return
        data = self._body_json()
        if path == "/api/command":
            reply = self.app.controller.dispatch(data)
            self._json(reply or {"ok": True})
            return
        if path == "/api/stop":
            self.app.controller.enabled = False
            log("!! 手机端触发紧急停止；在电脑窗口输入 resume 恢复")
            self._json({"ok": True})
            return
        if path == "/api/resume":
            self.app.controller.enabled = True
            self._json({"ok": True})
            return
        self.send_error(404)

    def _websocket(self) -> None:
        query = parse_qs(urlsplit(self.path).query)
        token = query.get("token", [""])[0]
        if token != self.app.secret["token"]:
            self.send_error(401)
            return
        key = self.headers.get("Sec-WebSocket-Key", "")
        accept = base64.b64encode(
            hashlib.sha1((key + WS_GUID).encode()).digest()).decode()
        handshake = (
            "HTTP/1.1 101 Switching Protocols\r\n"
            "Upgrade: websocket\r\n"
            "Connection: Upgrade\r\n"
            f"Sec-WebSocket-Accept: {accept}\r\n\r\n"
        )
        self.connection.sendall(handshake.encode())
        self.close_connection = True
        sid = self.app.controller.add_session(
            self.client_address[0], self.connection,
            self.headers.get("User-Agent", ""))
        try:
            while True:
                # 短超时轮询：让电脑端「断开设备」能及时生效，不必等客户端发消息
                self.connection.settimeout(0.5)
                try:
                    frame = _ws_read(self.connection)
                except socket.timeout:
                    if not self.app.controller.poll_session(sid):
                        break
                    continue
                if frame is None:
                    break
                if not self.app.controller.touch_session(sid):
                    break
                opcode, text = frame
                if opcode != 0x1 or not text:
                    continue
                try:
                    msg = json.loads(text)
                    reply = self.app.controller.dispatch(msg)
                    if reply:
                        _ws_send_text(self.connection, json.dumps(reply, ensure_ascii=False))
                except Exception as exc:
                    _ws_send_text(self.connection,
                                  json.dumps({"t": "error", "message": str(exc)}, ensure_ascii=False))
        except (ConnectionError, socket.timeout, ValueError, OSError):
            pass
        finally:
            self.app.controller.remove_session(sid)
            try:
                self.connection.close()
            except OSError:
                pass


class AppServer(ThreadingHTTPServer):
    daemon_threads = True
    allow_reuse_address = True
    # IPv6 双栈：绑定 :: 时同时接受 IPv4 映射地址（V6ONLY=0），公网 IPv6 可直连
    address_family = socket.AF_INET6

    def server_bind(self) -> None:
        try:
            self.socket.setsockopt(socket.IPPROTO_IPV6, socket.IPV6_V6ONLY, 0)
        except OSError:
            pass
        super().server_bind()

    def handle_error(self, request, client_address) -> None:
        """手机扫码探测/切换页面时会主动断开，属于正常行为，不打整段堆栈。
        只把真正需要关注的异常交给基类打印，避免日志被 ConnectionResetError 刷屏。
        """
        exc = sys.exc_info()[1]
        if isinstance(exc, (ConnectionResetError, ConnectionAbortedError, BrokenPipeError)):
            return
        super().handle_error(request, client_address)

    def __init__(self, addr: tuple[str, int], secret: dict, controller: Controller,
                 save_dir: Path | None = None):
        if addr[0] == "::" and not socket.has_ipv6:
            addr = ("0.0.0.0", addr[1])
        super().__init__(addr, Handler)
        self.secret = secret
        self.controller = controller
        self.pair_attempts: dict[str, list[float]] = {}
        self.save_dir = save_dir or Path.home() / "Downloads" / "PocketDesk"
        # 文件接收：confirm=True 时手机上传前需电脑端确认
        self.upload_confirm = True
        self.upload_prompt = None  # 由界面注入: fn(device, ip, count, total) -> bool
        self.upload_lock = threading.Lock()
        self._upload_approved: dict[str, float] = {}  # ip -> 批准过期时间
        # 首次配对确认：由界面注入 fn(device, ip) -> bool；无界面时视为同意
        self.pair_prompt = None
        # 同一 IP 的并发配对请求只弹一次窗，其余共享同一次结果
        self._pair_pending: dict[str, dict] = {}
        self._pair_pending_lock = threading.Lock()
        # 异步配对：POST /api/pair 立即返回 ticket，手机轮询 /api/pair/status 取结果，
        # 避免「同步阻塞等电脑端点允许」期间移动网络 NAT 回收空闲连接导致手机端失败。
        self._pair_tickets: dict[str, dict] = {}  # ticket -> {state, token, ts}
        self._pair_tickets_lock = threading.Lock()

    def device_name(self, ip: str) -> str:
        """根据客户端 IP 找已连接会话的设备型号，找不到就用 IP。"""
        if ip.startswith("::ffff:"):
            ip = ip[7:]  # IPv4 映射地址还原成点分格式
        try:
            with self.controller.lock:
                for s in self.controller.sessions.values():
                    if s["ip"] == ip or s["ip"].replace("::ffff:", "") == ip:
                        return s.get("model", "未知设备")
        except Exception:
            pass
        return f"设备 {ip}"

    def request_upload_approval(self, ip: str, count: int, total: int,
                                names: list[str] | None = None) -> bool:
        """弹窗询问电脑端是否接收；无界面（命令行模式）时视为同意。"""
        if ip.startswith("::ffff:"):
            ip = ip[7:]  # IPv4 映射地址还原成点分格式
        prompt = self.upload_prompt
        if prompt is None:
            return True
        device = self.device_name(ip)
        try:
            ok = bool(prompt(device, ip, count, total))
        except Exception as exc:
            log(f"!! 文件接收确认出错（按同意处理）: {exc}")
            return True
        detail = f"{count} 个文件，共 {total / 1048576:.1f} MB"
        log(f"{'✓ 已同意' if ok else '✕ 已拒绝'}来自 {device}（{ip}）的文件传输（{detail}）")
        return ok

    def approve_upload(self, ip: str, seconds: float = 300) -> None:
        with self.upload_lock:
            self._upload_approved[ip] = time.time() + seconds

    def request_pair_approval(self, ip: str, model: str):
        """首次配对需电脑端确认；无界面（命令行模式）时视为同意。

        返回三态：True=允许 / False=用户拒绝 / None=电脑端等待超时（未响应）。
        超时与拒绝必须区分，否则手机端会把「没来得及点」误报成「被拒绝」。

        同一 IP 的并发请求只弹一次窗，其余请求等待并共享同一次结果，
        避免手机端重复点「配对」造成弹窗排队（点了允许又弹一个的假死感）。
        """
        prompt = self.pair_prompt
        if prompt is None:
            log(f"命令行模式：允许 {model or '未知设备'}（{ip}）配对")
            return True
        with self._pair_pending_lock:
            entry = self._pair_pending.get(ip)
            owner = entry is None
            if owner:
                entry = {"ev": threading.Event(), "result": [None]}
                self._pair_pending[ip] = entry
        if not owner:
            entry["ev"].wait(95)
            return entry["result"][0]
        try:
            entry["result"][0] = prompt(model or "未知设备", ip)
            ok = entry["result"][0]
        except Exception as exc:
            log(f"!! 配对确认出错（按拒绝处理）: {exc}")
            ok = False
            entry["result"][0] = False
        finally:
            entry["ev"].set()
            with self._pair_pending_lock:
                self._pair_pending.pop(ip, None)
        if ok is None:
            log(f"… {model or '未知设备'}（{ip}）的配对请求未确认（超时）")
        else:
            log(f"{'✓ 已允许' if ok else '✕ 已拒绝'} {model or '未知设备'}（{ip}）的配对请求")
        return ok

    def begin_pair(self, ip: str, model: str) -> str:
        """开始一次异步配对：返回 ticket，后台线程弹窗确认，结果存入 _pair_tickets。

        这样 POST /api/pair 立刻返回，不被「等用户点允许」阻塞；HTTP 连接不会因
        长时间空闲被移动网络 NAT 回收。
        """
        import secrets as _secrets
        ticket = _secrets.token_hex(12)
        with self._pair_tickets_lock:
            # 清掉 3 分钟前的旧票据，避免无限增长
            cutoff = time.time() - 180
            for t in [k for k, v in self._pair_tickets.items() if v["ts"] < cutoff]:
                self._pair_tickets.pop(t, None)
            self._pair_tickets[ticket] = {"state": "pending", "token": None, "ts": time.time()}

        def worker() -> None:
            try:
                ok = self.request_pair_approval(ip, model)
            except Exception as exc:  # noqa: BLE001
                log(f"!! 配对确认线程出错: {exc}")
                ok = False
            state = "timeout" if ok is None else ("approved" if ok else "denied")
            with self._pair_tickets_lock:
                entry = self._pair_tickets.get(ticket)
                if entry is not None:
                    entry["state"] = state
                    entry["token"] = self.secret["token"] if ok else None
                    entry["ts"] = time.time()
            if ok:
                log(f"新设备配对成功 ({ip})")

        threading.Thread(target=worker, name="pd-pair", daemon=True).start()
        return ticket

    def pair_status(self, ticket: str) -> dict:
        """查询异步配对结果：pending / approved（带 token）/ denied / expired。"""
        with self._pair_tickets_lock:
            entry = self._pair_tickets.get(ticket)
            if entry is None:
                return {"state": "expired"}
            state = entry["state"]
            token = entry["token"]
            # 已出结果后短暂可重复读取（手机可能重试轮询），过期清理由 begin_pair 负责
            if state != "pending" and time.time() - entry["ts"] > 120:
                self._pair_tickets.pop(ticket, None)
                return {"state": "expired"}
        resp = {"state": state}
        if state == "approved" and token:
            resp["token"] = token
        return resp

    def upload_allowed(self, ip: str) -> bool:
        with self.upload_lock:
            return time.time() < self._upload_approved.get(ip, 0)


def console_loop(server: AppServer) -> None:
    log("电脑端命令: resume 恢复控制 / pause 暂停 / code 查看配对码 / quit 退出")
    for line in sys.stdin:
        cmd = line.strip().lower()
        if cmd == "resume":
            server.controller.enabled = True
            log("控制已恢复")
        elif cmd == "pause":
            server.controller.enabled = False
            log("控制已暂停")
        elif cmd == "code":
            log("配对码:", server.secret["code"])
        elif cmd == "quit":
            log("正在退出...")
            threading.Thread(target=server.shutdown, daemon=True).start()
            break
        elif cmd:
            log("未知命令:", cmd)


def main() -> None:
    parser = argparse.ArgumentParser(description="PocketDesk 掌中桌面 · PC 端服务")
    parser.add_argument("--port", type=int, default=18788)
    parser.add_argument("--host", default="::",
                        help="监听地址，默认 :: 双栈（IPv4+IPv6）")
    parser.add_argument("--dry-run", action="store_true", help="只打印指令，不真正控制电脑")
    parser.add_argument("--reset-pair", action="store_true", help="重置配对码并清除已配对设备")
    args = parser.parse_args()

    enable_dpi_awareness()
    # Windows 上 SO_REUSEADDR 允许多个进程绑定同一端口，先探测避免静默抢不到连接
    probe = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    probe.settimeout(0.4)
    occupied = probe.connect_ex(("127.0.0.1", args.port)) == 0
    probe.close()
    if occupied:
        log(f"端口 {args.port} 已被占用，请换端口，例如 --port 8789")
        sys.exit(1)

    secret = load_secret(args.reset_pair)
    controller = Controller(dry_run=args.dry_run)

    try:
        server = AppServer((args.host, args.port), secret, controller)
    except OSError as exc:
        if args.host == "::":
            log("IPv6 双栈启动失败，回退 IPv4:", exc)
            try:
                server = AppServer(("0.0.0.0", args.port), secret, controller)
            except OSError as exc2:
                log("端口启动失败:", exc2)
                sys.exit(1)
        else:
            log("端口启动失败:", exc)
            sys.exit(1)

    print()
    print("  ╔═══════════════════════════════════════════════╗")
    print("  ║   PocketDesk · 掌中桌面                      ║")
    print("  ╚═══════════════════════════════════════════════╝")
    print(f"  配对码:   {secret['code']}")
    print(f"  本机地址: http://localhost:{args.port}")
    for ip in lan_addresses():
        print(f"  手机访问: http://{ip}:{args.port}")
    for ip6 in lan_addresses6():
        print(f"  公网IPv6: http://[{ip6}]:{args.port}  （手机流量上网可用，需路由器防火墙放行）")
    if args.dry_run:
        print("  模式:     DRY-RUN（不会真的操作鼠标键盘）")
    print("  提示:     手机与电脑需连同一个 Wi-Fi；首次打开输入上面的配对码")
    print()

    discovery = Discovery(args.port)
    discovery.start()
    threading.Thread(target=console_loop, args=(server,), daemon=True).start()
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        log("收到中断，正在退出...")
    finally:
        discovery.stop()
        server.server_close()
        log("已退出")


if __name__ == "__main__":
    main()
