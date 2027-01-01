#!/usr/bin/env python3
"""PocketDesk 桌面端：Qt 卡片式界面 + 本地控制服务。"""
from __future__ import annotations

import ctypes
import html
import json
import os
import re
import shutil
import socket
import subprocess
import sys
import tempfile
import threading
import time
import urllib.error
import urllib.request
import webbrowser
from pathlib import Path

ROOT = Path(__file__).resolve().parent
sys.path.insert(0, str(ROOT))
sys.path.insert(0, str(ROOT / "server"))

from qt import *  # noqa: F401,F403,E402 — PySide6（Win10+ 主包）/ PySide2（Win7 兼容包）统一导入层

from server import main as srv  # noqa: E402

CONFIG_PATH = Path.home() / ".pocketdesk" / "gui.json"
# 安装版（Inno Setup 安装，exe 同目录有 installed.flag）才有应用内热更新；
# 免安装版只提供「检查更新 → 打开发布页手动下载」，不做自替换。
def app_version_short() -> str:
    """界面展示用版本号：BETA 后缀由角标/说明承担，避免出现「v1.0.43-beta BETA」这种重复。"""
    v = srv.APP_VERSION_LABEL
    return v[:-5] if v.endswith("-beta") else v


IS_WIN = sys.platform == "win32"
IS_MAC = sys.platform == "darwin"

# macOS 用 .dmg 分发（拖入应用程序），不做进程内 exe 自替换；
# Windows 安装版同目录有 installed.flag 才启用热更新。
IS_INSTALLED = (not IS_MAC and (Path(sys.executable).resolve().parent / "installed.flag").exists())
ABOUT_TEXT = (
    f"<b>PocketDesk · 掌中桌面 v{app_version_short()}</b><br>"
    + ("<span style='color:#f59e0b'>当前为本地构建的测试版（BETA），非正式发布包</span><br>"
       if srv.IS_BETA else "")
    + "支持局域网与公网双模式：局域网与电脑连同一 Wi-Fi 自动发现；"
    "公网经 IPv6 点对点直连，手机用流量即可访问家中电脑。<br>"
    "配对码鉴权，通信全程不经过任何外部服务器。")
DEFAULT_PORT = 18788   # 冷门、且不在 Windows 动态端口段（49152+），撞车概率更低；
                      # 8788 是 1.0.46 及更早的默认口，手机端仍作兼容兜底
DEFAULT_CONFIG = {
    "port": DEFAULT_PORT, "port_auto": True, "autostart": False, "boot_autostart": False,
    "discovery": True,
    "quality": 72, "max_scale": 0.75,
    "save_dir": str(Path.home() / "Downloads" / "PocketDesk"),
    "conn_mode": "lan",  # lan = 局域网（默认） / wan = 公网 IPv6
    "upload_confirm": True,  # True = 接收时确认 / False = 自动接收
    "custom_apps": [],  # 自定义打开程序：[{"name": 显示名, "path": 可执行文件路径}]
}

# 开机自启动：Windows 用 HKCU Run 键（无需管理员权限）；
# macOS 用当前用户的 LaunchAgent plist（~/Library/LaunchAgents，同样无需管理员权限）。
# 注意与 DEFAULT_CONFIG["autostart"] 区分：那个是「打开软件时自动开启服务」，
# 本项才是「登录系统时自动运行 PocketDesk」。
BOOT_RUN_KEY = r"Software\Microsoft\Windows\CurrentVersion\Run"
BOOT_RUN_NAME = "PocketDesk"
BOOT_PLIST = Path.home() / "Library" / "LaunchAgents" / "com.pocketdesk.app.plist"


def boot_command() -> str:
    """生成写进启动项的启动命令；--boot 让窗口最小化并立即拉起服务。"""
    if IS_MAC:
        # 用 shlex.join 与 read_boot_command() 的回读格式保持一致，避免误判路径变化
        import shlex
        args = [str(Path(sys.executable).resolve())]
        if not getattr(sys, "frozen", False):
            args.append(str(Path(__file__).resolve()))
        args.append("--boot")
        return shlex.join(args)
    if getattr(sys, "frozen", False):
        return f'"{Path(sys.executable).resolve()}" --boot'
    py = Path(sys.executable).resolve()
    if IS_WIN:
        pyw = py.with_name("pythonw.exe")  # 源码运行避免弹出控制台黑框
        if pyw.is_file():
            py = pyw
    return f'"{py}" "{Path(__file__).resolve()}" --boot'


def _launchctl(*args: str) -> None:
    try:
        subprocess.run(["launchctl", *args], capture_output=True, timeout=8)
    except Exception as exc:
        srv.log(f"launchctl {args[0]} 失败: {exc}")


def read_boot_command() -> str | None:
    """读启动项里实际登记的命令；未登记返回 None。"""
    if IS_MAC:
        try:
            import plistlib
            import shlex
            if not BOOT_PLIST.is_file():
                return None
            data = plistlib.loads(BOOT_PLIST.read_bytes())
            args = data.get("ProgramArguments") or []
            return shlex.join(str(a) for a in args) if args else None
        except Exception as exc:
            srv.log(f"读取开机自启失败: {exc}")
            return None
    if IS_WIN:
        try:
            import winreg
            with winreg.OpenKey(winreg.HKEY_CURRENT_USER, BOOT_RUN_KEY) as key:
                value, _ = winreg.QueryValueEx(key, BOOT_RUN_NAME)
            return str(value)
        except FileNotFoundError:
            return None
        except Exception as exc:
            srv.log(f"读取开机自启失败: {exc}")
            return None
    return None


def write_boot_autostart(enabled: bool) -> dict:
    """写/删开机自启项（Windows HKCU Run / macOS LaunchAgent）。"""
    if IS_MAC:
        try:
            import plistlib
            import shlex
            if enabled:
                BOOT_PLIST.parent.mkdir(parents=True, exist_ok=True)
                payload = {
                    "Label": "com.pocketdesk.app",
                    "ProgramArguments": shlex.split(boot_command()),
                    "RunAtLoad": True,
                    "ProcessType": "Background",
                }
                BOOT_PLIST.write_bytes(plistlib.dumps(payload))
                uid = os.getuid()
                _launchctl("bootout", f"gui/{uid}", str(BOOT_PLIST))
                _launchctl("bootstrap", f"gui/{uid}", str(BOOT_PLIST))
            else:
                uid = os.getuid()
                _launchctl("bootout", f"gui/{uid}", str(BOOT_PLIST))
                _launchctl("unload", "-w", str(BOOT_PLIST))
                BOOT_PLIST.unlink(missing_ok=True)
            return {"ok": True}
        except Exception as exc:
            srv.log(f"设置开机自启失败: {exc}")
            return {"ok": False, "message": f"设置开机自启失败：{exc}"}
    if IS_WIN:
        try:
            import winreg
            if enabled:
                with winreg.CreateKeyEx(winreg.HKEY_CURRENT_USER, BOOT_RUN_KEY,
                                        0, winreg.KEY_SET_VALUE) as key:
                    winreg.SetValueEx(key, BOOT_RUN_NAME, 0, winreg.REG_SZ, boot_command())
            else:
                with winreg.OpenKey(winreg.HKEY_CURRENT_USER, BOOT_RUN_KEY,
                                    0, winreg.KEY_SET_VALUE) as key:
                    try:
                        winreg.DeleteValue(key, BOOT_RUN_NAME)
                    except FileNotFoundError:
                        pass
            return {"ok": True}
        except Exception as exc:
            srv.log(f"设置开机自启失败: {exc}")
            return {"ok": False, "message": f"设置开机自启失败：{exc}"}
    return {"ok": False, "message": "当前系统不支持开机自启"}


def resource(rel: str) -> Path:
    base = getattr(sys, "_MEIPASS", None)
    return (Path(base) if base else ROOT) / rel


def app_icon_path() -> Path:
    """macOS 优先用 icns，找不到回退 ico（Qt 自带 ico 插件）。"""
    if IS_MAC:
        icns = resource("app.icns")
        if icns.is_file():
            return icns
    return resource("app.ico")


def _refresh_icon(color: str = "#6fdcff", size_px: int = 96) -> QIcon:
    """QPainter 自绘刷新（循环箭头）图标，高 DPI 下依然清晰。"""
    pm = QPixmap(size_px, size_px)
    pm.fill(Qt.transparent)
    p = QPainter(pm)
    p.setRenderHint(QPainter.RenderHint.Antialiasing)
    col = QColor(color)
    pen = QPen(col)
    pen.setWidthF(size_px * 0.085)
    pen.setCapStyle(Qt.PenCapStyle.RoundCap)
    p.setPen(pen)
    m = size_px * 0.16
    r = QRectF(m, m, size_px - 2 * m, size_px - 2 * m)
    cx, cy = size_px / 2, size_px / 2
    rad = (size_px - 2 * m) / 2
    # 圆弧：从 75° 逆时针扫 300° 到 15°，右上留 60° 缺口
    p.drawArc(r, 75 * 16, 300 * 16)

    # 箭头放在 15° 端点（右侧），顺时针切线方向 (sin15, cos15)
    import math
    th = math.radians(15)
    px, py = cx + rad * math.cos(th), cy - rad * math.sin(th)
    tx, ty = math.sin(th), math.cos(th)          # 切线（顺时针前进方向）
    nx, ny = -ty, tx                              # 法线
    L = size_px * 0.20
    tip = QPointF(px + tx * L, py + ty * L)
    b = QPointF(px - tx * size_px * 0.02, py - ty * size_px * 0.02)
    p1 = QPointF(b.x() + nx * size_px * 0.085, b.y() + ny * size_px * 0.085)
    p2 = QPointF(b.x() - nx * size_px * 0.085, b.y() - ny * size_px * 0.085)
    p.setBrush(QBrush(col))
    p.setPen(Qt.PenStyle.NoPen)
    p.drawPolygon(QPolygonF([tip, p1, p2]))
    p.end()
    return QIcon(pm)


def load_config() -> dict:
    cfg = dict(DEFAULT_CONFIG)
    try:
        raw = json.loads(CONFIG_PATH.read_text(encoding="utf-8"))
    except Exception:
        return cfg
    if isinstance(raw, dict):
        cfg.update(raw)
        # 老配置里没有 port_auto：那个端口是用户当年自己定的（可能还做过端口映射），
        # 不能按「自动」处理，否则升级后悄悄换了口，公网访问就断了。
        if "port_auto" not in raw:
            cfg["port_auto"] = False
    return cfg


class Api:
    def __init__(self) -> None:
        self.config = load_config()
        self.secret = srv.load_secret()
        self.server: srv.AppServer | None = None
        self.discovery: srv.Discovery | None = None
        # 服务未启动时的控制权限真源（不持久化，软件重启后默认恢复允许）
        self.input_enabled = True
        self.logs: list[str] = []
        self.lock = threading.Lock()
        self.upload_prompt_cb = None  # 由界面注入；无界面时服务端自动同意
        self.pair_prompt_cb = None  # 由界面注入；无界面时服务端自动同意
        srv.set_log_hook(self.log)
        self.sync_boot_autostart()

    def sync_boot_autostart(self) -> None:
        """以启动项实际状态为准同步开关，并自愈升级/搬家后的 exe 路径变化。

        安装向导勾选「开机自动启动」时只写了启动项、gui.json 还是默认值 false，
        所以不能以配置为唯一真源，否则首次启动就把启动项删掉了。
        """
        if not (IS_WIN or IS_MAC):
            return
        actual = read_boot_command()
        cfg_on = bool(self.config.get("boot_autostart"))
        if actual is None:
            if cfg_on:
                self.save_config(boot_autostart=False)
                srv.log("开机自启项已被移除，已同步关闭开关")
            return
        expected = boot_command()
        if actual != expected:
            res = write_boot_autostart(True)  # 路径变了：改写为当前 exe
            if not res.get("ok"):
                return
        if not cfg_on:
            self.save_config(boot_autostart=True)

    def save_config(self, **changes: object) -> None:
        self.config.update(changes)
        try:
            CONFIG_PATH.parent.mkdir(parents=True, exist_ok=True)
            CONFIG_PATH.write_text(json.dumps(self.config, indent=2), encoding="utf-8")
        except Exception as exc:
            srv.log(f"配置保存失败: {exc}")

    def log(self, line: str) -> None:
        with self.lock:
            self.logs.append(line)
            if len(self.logs) > 500:
                self.logs = self.logs[-500:]

    def clear_logs(self) -> dict:
        with self.lock:
            self.logs = []
        srv.log("[界面] 日志已清空")
        return {"ok": True}

    def state(self) -> dict:
        s = self.server
        with self.lock:
            logs = list(self.logs)
        return {
            "code": self.secret["code"],
            "port": s.server_address[1] if s else int(self.config["port"]),
            "running": bool(s),
            "clients": len(s.controller.sessions) if s else 0,
            "sessions": s.controller.session_info() if s else [],
            "enabled": s.controller.enabled if s else self.input_enabled,
            "attempts": len(s.pair_attempts) if s else 0,
            "addresses": (
                [{"url": f"http://{ip}:{s.server_address[1]}", "tag": "局域网"}
                 for ip in srv.lan_addresses()]
                + [{"url": f"http://[{ip6}]:{s.server_address[1]}", "tag": "公网IPv6"}
                   for ip6 in srv.lan_addresses6()]
            ) if s else [],
            "logs": logs,
            **self.config,
        }

    @staticmethod
    def port_busy(port: int) -> bool:
        """本机 TCP 端口是否已被监听。"""
        probe = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        probe.settimeout(0.35)
        try:
            return probe.connect_ex(("127.0.0.1", int(port))) == 0
        finally:
            probe.close()

    @classmethod
    def port_owner(cls, port: int) -> str:
        """谁占着端口：'self' 自己、'other' 其它程序、'unknown' 连上但没回包、'' 空闲。

        发一个最简 GET 看首页标题即可判断，老版本实例也能认出来，不依赖新增接口。
        """
        if not cls.port_busy(port):
            return ""
        try:
            with socket.create_connection(("127.0.0.1", int(port)), timeout=1.0) as sock:
                sock.sendall(b"GET / HTTP/1.0\r\nHost: 127.0.0.1\r\n\r\n")
                sock.settimeout(1.0)
                data = b""
                while len(data) < 8192:
                    chunk = sock.recv(2048)
                    if not chunk:
                        break
                    data += chunk
        except (ConnectionResetError, ConnectionAbortedError, TimeoutError, socket.timeout):
            # 端口还在 listen 但已经没人应答：典型是上个版本正在退出、socket 还没来得及关
            return "unknown"
        except OSError:
            return "other"
        if not data:
            return "unknown"
        # 只认首页标题这个稳定特征；用裸 "PocketDesk" 会被目录列表里的
        # PocketDesk-*.apk 文件名误伤，把「其它程序」误判成自己
        return "self" if b"<title>PocketDesk" in data else "other"

    @classmethod
    def free_port(cls, start: int = DEFAULT_PORT, tries: int = 40) -> int:
        """从 start 起找一个可监听的端口；全都占用时回落到 start。"""
        first = max(1024, min(65535, int(start)))
        for port in range(first, min(65535, first + tries) + 1):
            if cls.port_busy(port):
                continue
            test = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
            try:
                test.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
                test.bind(("0.0.0.0", port))
                return port
            except OSError:
                continue
            finally:
                test.close()
        return first

    def set_port(self, port: int) -> dict:
        """校验并保存监听端口（真正生效在下次启动服务时）。"""
        try:
            port = int(port)
        except (TypeError, ValueError):
            return {"ok": False, "message": "端口必须是数字"}
        if not 1024 <= port <= 65535:
            return {"ok": False, "message": "端口范围 1024-65535，请重新填写"}
        active = int(self.server.server_address[1]) if self.server else 0
        self.save_config(port=port, port_auto=False)   # 用户亲手指定，以后不再自动改口
        if port == active:
            return {"ok": True, "message": f"当前正在使用 {port} 端口"}
        if self.port_busy(port):
            who = "另一个 PocketDesk " if self.port_owner(port) == "self" else "其它程序"
            return {"ok": True, "message": f"已保存 {port}，但该端口正被{who}占用，启动会失败"}
        tail = "，重启服务后生效" if self.server else ""
        return {"ok": True, "message": f"已保存，端口 {port} 可用{tail}"}

    def start(self, port: int = DEFAULT_PORT, wait: float = 1.6,
              auto: bool = False) -> dict:
        if self.server:
            return {"ok": True}
        try:
            port = int(port)
        except (TypeError, ValueError):
            return {"ok": False, "message": "端口必须是数字"}
        moved_from = 0
        if self.port_busy(port):
            # 自动升级/旧版退出时，监听口从「还在 listen」到真正释放有几十~几百毫秒的
            # 延迟；一探测到占用就报错，升级后的第一次启动会莫名弹「端口被占用」。
            # 这里给一小段窗口（调用方可传更长），期间保持安静，只等真正的占用者。
            deadline = time.time() + max(0.0, float(wait))
            while self.port_busy(port) and time.time() < deadline:
                time.sleep(0.2)
        if self.port_busy(port) and auto and self.port_owner(port) != "self":
            # 没被用户指定过的端口（port_auto），被别的程序占了就直接让开，
            # 换一个空的接着起来——比弹「端口被占用」让用户自己折腾好得多。
            alt = self.free_port(port + 1)
            if alt != port and not self.port_busy(alt):
                moved_from, port = port, alt
                srv.log(f"端口 {moved_from} 已被占用，自动改用 {port}")
        if self.port_busy(port):
            alt = self.free_port(port + 1)
            return {"ok": False, "port": port, "alt": alt, "message": (
                f"端口 {port} 已被占用：可能已有一个 PocketDesk 正在运行，"
                f"或其它程序占用了该端口。可改用 {alt} 端口启动，"
                "或到「设置」里手动改端口")}
        self.save_config(port=port)
        controller = srv.Controller(
            quality=int(self.config["quality"]),
            max_scale=float(self.config["max_scale"]),
            custom_apps=self.config.get("custom_apps", []),
        )
        controller.enabled = self.input_enabled
        save_dir = str(self.config.get("save_dir") or "").strip()
        try:
            server = srv.AppServer(("::", port), self.secret, controller,
                                   save_dir=Path(save_dir) if save_dir else None)
        except OSError as exc:
            if "::" in str(exc) or exc.errno in (10022, 10048, 10049, 97):
                try:
                    server = srv.AppServer(("0.0.0.0", port), self.secret, controller,
                                           save_dir=Path(save_dir) if save_dir else None)
                except OSError as exc2:
                    return {"ok": False, "message": str(exc2)}
            else:
                return {"ok": False, "message": str(exc)}
        self.server = server
        server.upload_confirm = bool(self.config.get("upload_confirm", True))
        server.upload_prompt = self.confirm_upload
        server.pair_prompt = self.confirm_pair
        if self.config["discovery"]:
            self.discovery = srv.Discovery(port)
            self.discovery.start()
        threading.Thread(target=server.serve_forever, daemon=True).start()
        srv.log(f"服务已启动，端口 {port}；手机 App 可自动发现本机")
        out = {"ok": True, "port": port}
        if moved_from:
            out["moved_from"] = moved_from
        return out

    def stop(self) -> dict:
        if not self.server:
            return {"ok": True}
        server, discovery = self.server, self.discovery
        self.input_enabled = server.controller.enabled
        self.server = None
        self.discovery = None
        if discovery:
            discovery.stop()
        threading.Thread(target=server.shutdown, daemon=True).start()
        srv.log("服务已停止")
        return {"ok": True}

    def set_enabled(self, enabled: bool) -> dict:
        enabled = bool(enabled)
        self.input_enabled = enabled
        if self.server:
            self.server.controller.enabled = enabled
        srv.log("控制已恢复" if enabled else "!! 已紧急停止所有手机控制")
        return {"ok": True}

    def reset_pair(self) -> dict:
        self.secret = srv.load_secret(reset=True)
        srv.set_log_hook(self.log)
        if self.server:
            self.server.secret = self.secret
            self.server.pair_attempts.clear()
            # 旧 token 已随刷新作废：断开所有已连接设备，杜绝旧令牌继续控制
            with self.server.controller.lock:
                sids = list(self.server.controller.sessions.keys())
            for sid in sids:
                self.server.controller.kick(sid)
                self.server.controller.remove_session(sid)  # 立即从列表移除，界面马上更新
            with self.server.upload_lock:
                self.server._upload_approved.clear()
            if sids:
                srv.log(f"已断开 {len(sids)} 台已连接设备（配对码已刷新，旧令牌失效）")
        srv.log(f"配对码已刷新为 {self.secret['code']}，所有手机需重新配对")
        return {"ok": True}

    def kick(self, sid: int) -> dict:
        if not self.server or not self.server.controller.kick(int(sid)):
            return {"ok": False, "message": "设备已断开"}
        return {"ok": True}

    def clear_attempts(self) -> dict:
        if self.server:
            self.server.pair_attempts.clear()
        srv.log("配对失败记录已清空")
        return {"ok": True}

    def set_conn_mode(self, mode: str) -> dict:
        mode = "wan" if mode == "wan" else "lan"
        self.save_config(conn_mode=mode)
        srv.log("连接模式切换为：" + ("公网 IPv6 直连" if mode == "wan" else "局域网直连"))
        return {"ok": True}

    # ---------- 公网模式通路检测 ----------

    _FW_FIX = (
        "Windows 防火墙拦住了入站连接：\n"
        "① 右键开始菜单 →「Windows 终端(管理员)」；\n"
        "② cd 进入程序所在目录，运行 allow_firewall.bat（会清理自动生成的阻止规则并放行端口）；\n"
        "③ 完成后回到这里点「重新检测」。\n"
        "注意：首次弹出的防火墙询问务必点「允许」，点「取消」会生成阻止规则。")

    def run_diag(self) -> list[dict]:
        """逐项检测公网 IPv6 链路，返回 [{name, ok(None=提示), note}]；在线程中调用。"""
        out: list[dict] = []
        port = int(self.config.get("port", DEFAULT_PORT))

        # 1. 服务监听
        if self.server is None:
            out.append({"name": "服务监听", "ok": False,
                        "note": "服务未启动，先点「启动服务」",
                        "fix": "服务没有运行：\n① 回到上方点「启动服务」，等右上角圆球变绿；\n② 再点这里的「重新检测」。"})
        else:
            out.append({"name": "服务监听", "ok": True,
                        "note": f"正常（双栈端口 {port}）"})

        # 2. 全球公网 IPv6 地址
        addrs = srv.lan_addresses6()
        if addrs:
            out.append({"name": "公网 IPv6 地址", "ok": True,
                        "note": f"找到 {len(addrs)} 个（2409:… 等）"})
        else:
            out.append({"name": "公网 IPv6 地址", "ok": False,
                        "note": "没有全球 IPv6 地址——宽带/光猫未开通 IPv6",
                        "fix": "宽带没拿到全球 IPv6 地址：\n"
                               "① 重启光猫，等 1–2 分钟后点「重新检测」；\n"
                               "② 登录光猫管理页（192.168.1.1），确认 IPv6 已开启；\n"
                               "③ 还没有就打运营商电话（移动 10086），要求给宽带开通 IPv6。"})

        # 3. IPv6 出口连通（连国内公共 IPv6 DNS 的 53 端口）
        ok3 = False
        for host in ("240c::6644", "2400:3200::1", "2402:4e00::"):
            try:
                s = socket.socket(socket.AF_INET6, socket.SOCK_STREAM)
                s.settimeout(3)
                if s.connect_ex((host, 53)) == 0:
                    ok3 = True
                s.close()
                if ok3:
                    break
            except OSError:
                continue
        out.append({"name": "IPv6 出口连通", "ok": ok3,
                    "note": "正常，可访问 IPv6 互联网" if ok3
                    else "不通——检查光猫是否关闭 IPv6 / 是否全局代理接管了流量",
                    "fix": "电脑访问不了 IPv6 互联网：\n"
                           "① 若开着全局代理 / 加速器 / VPN，先关掉再测；\n"
                           "② 登录光猫管理页，确认 IPv6 协议已启用；\n"
                           "③ 路由器侧 IPv6 设置是否正常（可先重启路由器）。"})

        # 4. 本机回环验证（模拟一次到自身公网地址的连接）
        if self.server is not None and addrs:
            try:
                s = socket.socket(socket.AF_INET6, socket.SOCK_STREAM)
                s.settimeout(2.5)
                ok4 = s.connect_ex((addrs[0], port)) == 0
                s.close()
            except OSError:
                ok4 = False
            out.append({"name": "本机绑定验证", "ok": ok4,
                        "note": "正常，端口可访问" if ok4 else "连接自身地址失败，服务可能只绑定了 IPv4",
                        "fix": "服务连不上自身的 IPv6 地址：\n"
                               "① 先「停止服务」再「启动服务」，重启一次；\n"
                               "② 检查是否有安全软件（管家/杀毒）接管了网络；\n"
                               "③ 仍失败的话重启电脑再试。"})

        # 5. 防火墙规则（Windows）
        fw = self._diag_firewall()
        if fw is not None:
            out.append(fw)

        # 6. 光猫入站：本机无法检测，给提示
        out.append({"name": "光猫/运营商入站", "ok": None,
                    "note": "本机无法检测：手机关 Wi-Fi 用流量打开上方地址试试，"
                            "打不开就是光猫 IPv6 防火墙拦截（找运营商关或改桥接）",
                    "fix": "这一项本机查不出来，需要真机验证 + 光猫设置：\n"
                           "① 手机关掉 Wi-Fi 用流量，打开上方公网地址——能打开说明链路已通；\n"
                           "② 打不开就是光猫 IPv6 防火墙在拦，登录光猫关闭：\n"
                           "　• 浏览器打开 192.168.1.1\n"
                           "　• 账号 CMCCAdmin（移动超级管理员，密码看光猫贴纸或问装维师傅）\n"
                           "　• 找「安全 / 攻击保护」设置，取消勾选 IPv6 防火墙（Ipv6Spi / IPv6Session）\n"
                           "　• 保存后重新检测\n"
                           "③ 不敢改或找不到选项：打 10086 转人工，要求「远程关闭光猫 IPv6 防火墙」或改桥接。"})
        return out

    def _diag_firewall(self) -> dict | None:
        """查询防火墙规则；macOS 给系统防火墙提示，其它平台返回 None。"""
        if IS_MAC:
            return {
                "name": "系统防火墙", "ok": None,
                "note": "macOS 首次收到手机连接时会弹「允许传入网络连接」，请点「允许」",
                "fix": "手机连不上且没弹授权框：\n"
                       "① 打开 系统设置 → 网络 → 防火墙，确认防火墙未开启或已允许 PocketDesk；\n"
                       "② 若之前误点了「拒绝」，在防火墙选项里删除 PocketDesk 的阻止记录后重试。",
            }
        if os.name != "nt":
            return None
        try:
            def query(name: str) -> str:
                # netsh 是控制台程序：必须 CREATE_NO_WINDOW，否则每次调用都会
                # 弹一下黑色控制台窗口（公网模式诊断每 30 秒跑一轮，用户看到的
                # 就是屏幕上一闪而逝的黑框）
                r = subprocess.run(
                    ["netsh", "advfirewall", "firewall", "show", "rule", f"name={name}"],
                    capture_output=True, timeout=10, stdin=subprocess.DEVNULL,
                    creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
                return r.stdout.decode("gbk", "ignore")

            allow_txt = query("PocketDesk TCP")
            has_allow = "允许" in allow_txt or "Allow" in allow_txt
            block_txt = query("pocketdesk") + query("pocketdesk.old")
            has_block = ("阻止" in block_txt or "Block" in block_txt)
            if has_allow and has_block:
                return {"name": "防火墙规则", "ok": False,
                        "note": "存在自动生成的阻止规则，管理员运行 allow_firewall.bat 清理",
                        "fix": _FW_FIX}
            if has_allow:
                return {"name": "防火墙规则", "ok": True, "note": "正常，已放行入站"}
            if has_block:
                return {"name": "防火墙规则", "ok": False,
                        "note": "被阻止规则拦截，管理员运行 allow_firewall.bat 清理",
                        "fix": _FW_FIX}
            return {"name": "防火墙规则", "ok": False,
                    "note": "未放行——管理员运行 allow_firewall.bat（首次弹窗也要点允许）",
                    "fix": _FW_FIX}
        except Exception:
            return None

    def set_upload_confirm(self, enabled: bool) -> dict:
        enabled = bool(enabled)
        self.save_config(upload_confirm=enabled)
        if self.server:
            self.server.upload_confirm = enabled
        srv.log("文件接收模式：" + ("接收时确认" if enabled else "自动接收"))
        return {"ok": True}

    def confirm_upload(self, device: str, ip: str, count: int, total: int) -> bool:
        """服务线程调用；转发给界面弹窗，无界面时自动同意。"""
        cb = self.upload_prompt_cb
        if cb is None:
            return True
        return bool(cb(device, ip, count, total))

    def confirm_pair(self, device: str, ip: str):
        """服务线程调用；首次配对确认，转发给界面弹窗。

        返回三态：True=用户允许 / False=用户拒绝 / None=等待超时（未响应），
        让上层能把「超时」和「主动拒绝」区分开，不再误报成用户拒绝。
        """
        cb = self.pair_prompt_cb
        if cb is None:
            return True
        return cb(device, ip)

    def set_discovery(self, enabled: bool) -> dict:
        enabled = bool(enabled)
        self.save_config(discovery=enabled)
        if not self.server:
            return {"ok": True}
        if enabled and not self.discovery:
            self.discovery = srv.Discovery(self.server.server_address[1])
            self.discovery.start()
            srv.log("局域网发现已开启")
        elif not enabled and self.discovery:
            self.discovery.stop()
            self.discovery = None
            srv.log("局域网发现已关闭")
        return {"ok": True}

    def set_quality(self, value: int) -> dict:
        q = max(20, min(95, int(value)))
        self.save_config(quality=q)
        if self.server:
            self.server.controller.quality = q
        return {"ok": True}

    def set_max_scale(self, value: float) -> dict:
        v = max(0.25, min(1.0, float(value)))
        self.save_config(max_scale=round(v, 2))
        if self.server:
            self.server.controller.max_scale = v
        return {"ok": True}

    def set_autostart(self, enabled: bool) -> dict:
        self.save_config(autostart=bool(enabled))
        srv.log("启动时自动开启服务：" + ("已开启" if enabled else "已关闭"))
        return {"ok": True}

    def set_boot_autostart(self, enabled: bool) -> dict:
        res = write_boot_autostart(bool(enabled))
        if not res.get("ok"):
            return res
        self.save_config(boot_autostart=bool(enabled))
        srv.log("开机自动启动：" + ("已开启" if enabled else "已关闭"))
        return {"ok": True}

    def set_save_dir(self, path: str) -> dict:
        path = str(path).strip()
        if not path or not Path(path).is_dir():
            return {"ok": False, "message": "目录不存在"}
        self.save_config(save_dir=path)
        if self.server:
            self.server.save_dir = Path(path)
        srv.log(f"手机上传文件将保存到 {path}")
        return {"ok": True}

    def set_custom_apps(self, apps: list[dict]) -> dict:
        """保存自定义程序列表，并实时同步到服务端 Controller。"""
        clean = []
        for a in apps:
            name = str(a.get("name", "")).strip()
            path = str(a.get("path", "")).strip()
            if name and path:
                clean.append({"name": name, "path": path})
        self.save_config(custom_apps=clean)
        if self.server:
            self.server.controller.custom_apps = {a["name"]: a["path"] for a in clean}
        srv.log(f"自定义程序已更新：{len(clean)} 个")
        return {"ok": True}

    def copy(self, text: str) -> dict:
        try:
            if IS_MAC:
                subprocess.run(["pbcopy"], input=str(text), text=True, encoding="utf-8",
                               check=True)
            else:
                subprocess.run(["clip"], input=str(text), text=True, encoding="utf-8",
                               check=True, creationflags=subprocess.CREATE_NO_WINDOW)
        except Exception:
            return {"ok": False}
        return {"ok": True}

    def firewall(self) -> dict:
        if IS_MAC:
            # macOS 应用防火墙是「允许/阻止传入连接」的系统设置，无需管理员批处理
            subprocess.Popen(
                ["open", "x-apple.systempreferences:com.apple.preference.security?Firewall"],
                shell=False)
            return {"ok": True, "message": "已打开系统防火墙设置"}
        bat = resource("allow_firewall.bat")
        if not bat.exists():
            return {"ok": False, "message": "找不到防火墙脚本"}
        try:
            os.startfile(str(bat), "runas")  # type: ignore[attr-defined]
        except Exception as exc:
            srv.log(f"防火墙脚本启动失败: {exc}")
            return {"ok": False, "message": str(exc)}
        return {"ok": True}


COMBO_ARROW = str(resource("combo_arrow.png")).replace("\\", "/")
STYLE = """
QWidget { color:#eaf1ff; font-family:'Microsoft YaHei UI','Segoe UI','PingFang SC','Helvetica Neue',sans-serif; font-size:13px; }
QMainWindow, QWidget#central, QWidget#pageContent { background:#080d18; }
QWidget#sidebar { background:qlineargradient(x1:0,y1:0,x2:0,y2:1,stop:0 #0d1526,stop:1 #090f1d);
                  border-right:1px solid #1d2b47; }
QLabel { background:transparent; }
#brandName { font-size:18px; font-weight:700; }
#brandSub { color:#8b9ab8; font-size:11px; }
#betaTag { color:#1b1200; background:#f5a524; border-radius:4px;
           padding:1px 5px; font-size:9px; font-weight:800; }
#pageTitle { font-size:21px; font-weight:700; }
#pageSub { color:#8b9ab8; font-size:12px; }
#nav QPushButton { text-align:left; padding:11px 14px; border-radius:11px; color:#8b9ab8;
                   background:transparent; border:0; font-weight:600; }
#nav QPushButton:hover { background:rgba(255,255,255,10); color:#eaf1ff; }
#nav QPushButton:checked { color:#ffffff; background:qlineargradient(x1:0,y1:0,x2:1,y2:0,
                           stop:0 rgba(84,214,255,45),stop:1 rgba(124,108,255,30));
                           border:1px solid rgba(84,214,255,55); }
QFrame#card { background:qlineargradient(x1:0,y1:0,x2:1,y2:1,stop:0 #17223a,stop:1 #10182a);
              border:1px solid #24314f; border-radius:18px; }
QFrame#hero { background:qlineargradient(x1:0,y1:0,x2:1,y2:1,stop:0 #1a2b4c,stop:0.6 #12192e,stop:1 #29204c);
              border:1px solid #2b3a60; border-radius:18px; }
QFrame#statusCard { background:rgba(255,255,255,12); border:1px solid #24314f; border-radius:14px; }
QFrame#orb { border-radius:70px; border:1px solid #3d6a99;
             background:qradialgradient(cx:0.5,cy:0.5,radius:0.5,stop:0 #54d6ff,stop:0.35 #3c7fb8,stop:1 #16223a); }
QFrame#orbInner { border-radius:42px; border:1px solid rgba(124,108,255,150);
                  background:qlineargradient(x1:0,y1:0,x2:1,y2:1,stop:0 #54d6ff,stop:1 #7c6cff); }
QFrame#orbOff { border-radius:70px; border:1px solid #35405a;
                background:qradialgradient(cx:0.5,cy:0.5,radius:0.5,stop:0 #5d6b85,stop:0.35 #3a445e,stop:1 #131a2b); }
QFrame#orbInnerOff { border-radius:42px; border:1px solid rgba(120,134,163,140);
                     background:qlineargradient(x1:0,y1:0,x2:1,y2:1,stop:0 #77839d,stop:1 #4c5877); }
#eyebrow { color:#54d6ff; font-size:11px; font-weight:700; letter-spacing:2px; }
#code { font-family:'Consolas',monospace; font-size:44px; font-weight:700; letter-spacing:9px; color:#ffffff; }
#desc, #muted, #sideNote { color:#8b9ab8; font-size:12px; }
#sideNote { color:#63718f; font-size:11px; }
#cardTitle { font-size:13px; font-weight:700; }
#step { color:#b9c7e2; font-size:12px; }
#stepNum { color:#54d6ff; font-weight:700; }
#address { font-family:'Consolas',monospace; color:#bcd8ff; font-size:12px;
           background:#080e1b; border:1px solid #24314f; border-radius:11px; padding:8px; }
#address[sel="true"] { border:1px solid #54d6ff; color:#eaf6ff; background:#0c1729; }
#pathLink { color:#54d6ff; }
#pathLink:hover { text-decoration:underline; }
QComboBox { background:#0d1526; border:1px solid #2b3a5c; border-radius:11px;
            padding:6px 14px; color:#dbe6ff; font-size:12px; font-weight:600; }
QComboBox:hover { border-color:#54d6ff; background:#101a30; }
QComboBox::drop-down { border:0; width:26px; }
QComboBox::down-arrow { image:url("__COMBO_ARROW__"); width:16px; height:16px; }
QComboBox QAbstractItemView { background:#101828; border:1px solid #2b3a5c; border-radius:10px;
    color:#dbe6ff; outline:0; padding:4px;
    selection-background-color:rgba(84,214,255,50); selection-color:#ffffff; }
QPushButton { border-radius:11px; padding:9px 15px; font-weight:700; }
QPushButton#primary { background:qlineargradient(x1:0,y1:0,x2:1,y2:0,stop:0 #54d6ff,stop:1 #7c6cff);
                      color:#07101e; border:0; }
QPushButton#primary:hover { background:qlineargradient(x1:0,y1:0,x2:1,y2:0,stop:0 #78e2ff,stop:1 #9283ff); }
QPushButton#danger { color:#ffc5cd; background:rgba(251,113,133,25); border:1px solid rgba(251,113,133,90); }
QPushButton#danger:hover { background:rgba(251,113,133,50); }
QPushButton#ghost { color:#dbe6ff; background:rgba(255,255,255,18); border:1px solid #2b3a5c; }
QPushButton#ghost:hover { background:rgba(255,255,255,32); }
QPushButton#ghostOk { color:#4ade80; background:rgba(74,222,128,14); border:1px solid rgba(74,222,128,90); }
QPushButton#ghostOk:hover { background:rgba(74,222,128,26); }
QPushButton#mini { color:#54d6ff; background:rgba(84,214,255,30); border:1px solid rgba(84,214,255,70);
                   padding:5px 10px; font-size:11px; }
QPushButton#segBtn { color:#a9bbda; background:rgba(255,255,255,14); border:1px solid #2b3a5c;
                     border-radius:14px; padding:2px 14px; font-size:11px; }
QPushButton#segBtn:hover { background:rgba(255,255,255,26); }
QPushButton#segBtn:checked { color:#07101e; font-weight:700;
    background:qlineargradient(x1:0,y1:0,x2:1,y2:0,stop:0 #54d6ff,stop:1 #7c6cff);
    border:1px solid transparent; }
QFrame#warnBox { background:rgba(246,166,35,22); border:1px solid rgba(246,166,35,90);
                 border-radius:12px; }
#warnTitle { color:#ffcb6b; font-size:12px; font-weight:700; }
#warnText { color:#d6bc98; font-size:11px; }
QPushButton#warnPrimary { color:#1b1200; font-size:11px; padding:6px 12px;
    background:qlineargradient(x1:0,y1:0,x2:1,y2:0,stop:0 #f6a623,stop:1 #ffc46b); border:0; }
QPushButton#warnPrimary:hover { background:qlineargradient(x1:0,y1:0,x2:1,y2:0,stop:0 #ffb740,stop:1 #ffd493); }
QPushButton#warnGhost { color:#f0d9b5; background:rgba(246,166,35,20); font-size:11px;
    padding:6px 12px; border:1px solid rgba(246,166,35,80); }
QPushButton#warnGhost:hover { background:rgba(246,166,35,40); }
QPushButton:pressed { padding-top:10px; padding-bottom:8px; }
QPlainTextEdit { background:#080e1b; border:1px solid #24314f; border-radius:12px;
                 font-family:'Consolas',monospace; font-size:11px; color:#a9bbda; padding:8px; }
QLineEdit { background:#0a1120; border:1px solid #24314f; border-radius:10px; padding:8px;
            font-family:'Consolas',monospace; text-align:center; }
QScrollArea { border:0; background:transparent; }
QScrollBar:vertical { background:transparent; width:9px; margin:3px; }
QScrollBar::handle:vertical { background:rgba(84,214,255,70); border-radius:4px;
                              min-height:36px; }
QScrollBar::handle:vertical:hover { background:rgba(84,214,255,130); }
QScrollBar::handle:vertical:pressed { background:rgba(124,108,255,150); }
QScrollBar::add-line:vertical, QScrollBar::sub-line:vertical { height:0; width:0; }
QScrollBar::add-page:vertical, QScrollBar::sub-page:vertical { background:transparent; }
QScrollBar:horizontal { background:transparent; height:9px; margin:3px; }
QScrollBar::handle:horizontal { background:rgba(84,214,255,70); border-radius:4px;
                                min-width:36px; }
QScrollBar::handle:horizontal:hover { background:rgba(84,214,255,130); }
QScrollBar::handle:horizontal:pressed { background:rgba(124,108,255,150); }
QScrollBar::add-line:horizontal, QScrollBar::sub-line:horizontal { height:0; width:0; }
QScrollBar::add-page:horizontal, QScrollBar::sub-page:horizontal { background:transparent; }
#pill { border-radius:15px; padding:0 14px; color:#f6a623; background:rgba(246,166,35,24);
        border:1px solid rgba(246,166,35,64); font-weight:600; }
#pillOn { color:#4ade80; background:rgba(74,222,128,22); border-color:rgba(74,222,128,80); }
#pillOff { color:#fb7185; background:rgba(251,113,133,22); border-color:rgba(251,113,133,80); }
#bigCount { font-family:'Consolas',monospace; font-size:36px; font-weight:700; color:#54d6ff; }
#switchStateOn { color:#54d6ff; font-size:11px; font-weight:700; padding-right:6px; }
#switchStateOff { color:#fb7185; font-size:11px; font-weight:700; padding-right:6px; }
QFrame#devRow { background:rgba(255,255,255,16); border:1px solid #24314f; border-radius:12px; }
#devName { color:#e8f1ff; font-size:13px; font-weight:700; }
/* 自定义程序网格卡片 */
QFrame#appCell { background:rgba(255,255,255,26); border:1px solid #32436a; border-radius:12px; }
QFrame#appCell:hover { background:rgba(255,255,255,42); border-color:#4a6ba0; }
#appCellName { color:#e2ecff; font-size:12px; font-weight:600; }
QPushButton#appDel { color:#7f92b3; background:transparent; border:0; font-size:11px; padding:0; }
QPushButton#appDel:hover { color:#fb7185; background:rgba(251,113,133,22); border-radius:4px; }
#addrTag { color:#4ade80; font-size:10px; font-weight:700; padding:2px 7px;
           background:rgba(74,222,128,15); border:1px solid rgba(74,222,128,60);
           border-radius:8px; }
#devIp { font-family:'Consolas',monospace; font-size:13px; font-weight:700; color:#cfe4ff; }
#devMeta { color:#8b9ab8; font-size:11px; }
#emptyHint { color:#63718f; font-size:12px; padding:12px 2px; }
/* 应用内更新弹窗 */
#updateLog { background:rgba(10,16,30,70); border:1px solid #2b3a5c; border-radius:10px;
             color:#c9d6f0; font-size:12px; padding:8px; }
#updateLog QScrollBar { width:6px; background:transparent; }
#updateLog QScrollBar::handle { background:#32436a; border-radius:3px; }
#updateBar { background:rgba(255,255,255,20); border:1px solid #2b3a5c; border-radius:8px;
             color:#cfe4ff; font-size:11px; text-align:center; min-height:16px; }
#updateBar::chunk { background:#4dd4ff; border-radius:7px; }
QSlider::groove:horizontal { height:6px; background:#24314f; border-radius:3px; }
QSlider::sub-page:horizontal { background:qlineargradient(x1:0,y1:0,x2:1,y2:0,stop:0 #54d6ff,stop:1 #7c6cff); border-radius:3px; }
QSlider::handle:horizontal { width:18px; max-width:18px; height:18px; margin:-6px 0;
                             border-radius:9px;
                             background:qlineargradient(x1:0,y1:0,x2:0,y2:1,
                               stop:0 #ffffff, stop:0.55 #eef4ff, stop:1 #d5e2ff);
                             border:2px solid #54d6ff; }
QSlider::handle:horizontal:hover { border:2px solid #7c6cff; }
QSlider::handle:horizontal:pressed { background:qlineargradient(x1:0,y1:0,x2:0,y2:1,
                               stop:0 #dbe8ff, stop:1 #bcd0ff); border:2px solid #54d6ff; }
"""
STYLE = STYLE.replace("__COMBO_ARROW__", COMBO_ARROW)


class FlatButton(QPushButton):
    """绘制时去掉系统虚线焦点框（hover / 按下反馈仍由 QSS 提供）。"""

    def paintEvent(self, event) -> None:
        opt = QStyleOptionButton()
        self.initStyleOption(opt)
        opt.state &= ~QStyle.State.State_HasFocus
        p = QPainter(self)
        self.style().drawControl(QStyle.ControlElement.CE_PushButton, opt, p, self)


class RoundDialog(QDialog):
    """无边框圆角深色对话框。

    WA_TranslucentBackground 下样式表的 QDialog background 不会绘制，
    必须在 paintEvent 里自己画圆角背景，否则弹窗是透明的。
    """

    def __init__(self, parent: QWidget | None = None, width: int = 400) -> None:
        super().__init__(parent)
        self.setModal(True)
        self.setWindowFlags(Qt.Dialog | Qt.FramelessWindowHint)
        self.setAttribute(Qt.WA_TranslucentBackground)
        self.setFixedWidth(width)

    def paintEvent(self, event) -> None:
        p = QPainter(self)
        p.setRenderHint(QPainter.Antialiasing)
        g = QLinearGradient(0, 0, self.width(), self.height())
        g.setColorAt(0, QColor("#17223a"))
        g.setColorAt(1, QColor("#10182a"))
        p.setPen(QPen(QColor("#2b3a5c"), 1))
        p.setBrush(g)
        p.drawRoundedRect(self.rect().adjusted(0, 0, -1, -1), 18, 18)


class FlowLayout(QLayout):
    """流式布局：子部件按自身尺寸横向排列，一行放不下自动顺延到下一行。"""

    def __init__(self, parent: QWidget | None = None, margin: int = 0, spacing: int = 8) -> None:
        super().__init__(parent)
        if parent is not None:
            self.setContentsMargins(margin, margin, margin, margin)
        self._items: list = []
        self._spacing = spacing

    def addItem(self, item) -> None:
        self._items.append(item)

    def count(self) -> int:
        return len(self._items)

    def itemAt(self, index: int):
        return self._items[index] if 0 <= index < len(self._items) else None

    def takeAt(self, index: int):
        return self._items.pop(index) if 0 <= index < len(self._items) else None

    def expandingDirections(self):
        return Qt.Orientation(0)

    def hasHeightForWidth(self) -> bool:
        return True

    def heightForWidth(self, width: int) -> int:
        return self._do_layout(QRect(0, 0, width, 0), True)

    def setGeometry(self, rect: QRect) -> None:
        super().setGeometry(rect)
        self._do_layout(rect, False)

    def sizeHint(self) -> QSize:
        return self.minimumSize()

    def minimumSize(self) -> QSize:
        size = QSize()
        for item in self._items:
            size = size.expandedTo(item.minimumSize())
        m = self.contentsMargins()
        return size + QSize(m.left() + m.right(), m.top() + m.bottom())

    def _do_layout(self, rect: QRect, test_only: bool) -> int:
        left, top, right, bottom = self.getContentsMargins()
        x, y = rect.x() + left, rect.y() + top
        line_h = 0
        sp = self._spacing
        for item in self._items:
            w = item.sizeHint().width()
            h = item.sizeHint().height()
            next_x = x + w + sp
            if next_x - sp > rect.right() - right and line_h > 0:
                x, y, line_h = rect.x() + left, y + line_h + sp, 0
                next_x = x + w + sp
            if not test_only:
                item.setGeometry(QRect(QPoint(x, y), item.sizeHint()))
            x = next_x
            line_h = max(line_h, h)
        return y + line_h - rect.y() + bottom


class ScanIcon(QLabel):
    """自绘状态图标：扫描中旋转环 / 暂无程序空状态盒。"""

    def __init__(self, mode: str = "loading") -> None:
        super().__init__()
        self.mode = mode
        self._angle = 0
        self.setFixedSize(88, 88)
        self.setAlignment(Qt.AlignHCenter)
        if mode == "loading":
            self._timer = QTimer(self)
            self._timer.timeout.connect(self._tick)
            self._timer.start(70)

    def _tick(self) -> None:
        self._angle = (self._angle + 22) % 360
        self.update()

    def paintEvent(self, event) -> None:
        p = QPainter(self)
        p.setRenderHint(QPainter.Antialiasing)
        if self.mode == "loading":
            pen = QPen(QColor("#2b3a5c"), 7)
            pen.setCapStyle(Qt.PenCapStyle.RoundCap)
            p.setPen(pen)
            p.drawArc(14, 14, 60, 60, 0, 360 * 16)
            pen = QPen(QColor("#6fdcff"), 7)
            pen.setCapStyle(Qt.PenCapStyle.RoundCap)
            p.setPen(pen)
            p.drawArc(14, 14, 60, 60, -self._angle * 16, 250 * 16)
            p.setPen(Qt.PenStyle.NoPen)
            p.setBrush(QColor("#6fdcff"))
            p.drawEllipse(QPoint(44, 44), 5, 5)
        else:
            # 空状态：虚线圆角框 + 程序窗口轮廓
            p.setPen(QPen(QColor("#3a4d73"), 2, Qt.PenStyle.DashLine))
            p.setBrush(QColor("#111c30"))
            p.drawRoundedRect(QRect(14, 14, 60, 60), 12, 12)
            p.setPen(QPen(QColor("#5a6f96"), 3))
            p.setBrush(Qt.BrushStyle.NoBrush)
            p.drawRoundedRect(QRect(26, 25, 36, 30), 4, 4)
            p.drawLine(26, 35, 62, 35)
            p.setPen(Qt.PenStyle.NoPen)
            p.setBrush(QColor("#5a6f96"))
            p.drawEllipse(QPoint(32, 30), 2, 2)
            p.drawEllipse(QPoint(38, 30), 2, 2)


class ScanWorker(QThread):
    """后台扫描已安装程序：避免 PowerShell/注册表扫描阻塞 UI 线程。"""

    result = Signal(list)

    def run(self) -> None:
        try:
            self.result.emit(scan_installed_apps())
        except Exception:
            self.result.emit([])


# ---------------- 应用内更新（GitHub Releases） ----------------

GH_REPO = "jycao2/pocketdesk"
GH_API_LATEST = f"https://api.github.com/repos/{GH_REPO}/releases/latest"


def ver_tuple(v: str) -> tuple[int, ...]:
    """'v1.2.3' / '1.2.3-beta' → (1, 2, 3)，用于比较版本大小。"""
    m = re.match(r"v?(\d+(?:\.\d+)*)", (v or "").strip())
    return tuple(int(x) for x in m.group(1).split(".")) if m else (0,)


def _pc_asset_name(ver: str) -> str | None:
    """按当前系统挑选合适的 PC 安装包：
    Win10/11 → win64（PySide6 主包）；Win7/8/8.1 → win7-64 / win7-32（PySide2 兼容包）；
    macOS → dmg（拖入应用程序）。"""
    if IS_MAC:
        return f"PocketDesk-v{ver}-macos.dmg"
    if os.name != "nt":
        return None
    try:
        win_ver = sys.getwindowsversion().major  # type: ignore[attr-defined]
    except Exception:
        win_ver = 10
    if win_ver >= 10:
        return f"PocketDesk-v{ver}-win64.exe"
    import platform
    return f"PocketDesk-v{ver}-win7-{'64' if platform.machine().endswith('64') else '32'}.exe"


def fetch_latest_release(timeout: int = 10) -> dict | None:
    """查询 GitHub 最新 Release（内部复用服务端实现，含 atom feed 限流兜底）。"""
    try:
        info = srv.fetch_release_info()
    except Exception:
        return None
    if not info or not info.get("tag"):
        return None
    ver = info["version"]
    base = f"https://github.com/{GH_REPO}/releases/download/{info['tag']}"
    pc_name = _pc_asset_name(ver)
    assets = info.get("assets") or []
    if pc_name:
        # Release 刚建好、安装包还在上传时，资产里还没有这个 exe：
        # 此时绝不能提示更新，否则用户一点下载就是 404（v1.0.46 发版时踩过）。
        if assets:
            if pc_name not in assets:
                srv.log("更新检查：", info["tag"], "的 PC 安装包尚未上传完成，本次不提示")
                return None
        else:
            # atom 兜底拿不到资产列表，只能 HEAD 探一下
            checker = getattr(srv, "_asset_ready", None)
            if callable(checker) and not checker(f"{base}/{pc_name}"):
                srv.log("更新检查：", info["tag"], "的 PC 安装包暂时下载不了，本次不提示")
                return None
    return {
        "tag": info["tag"],
        "ver": ver,
        "notes": info["notes"],
        "html_url": info["htmlUrl"] or f"https://github.com/{GH_REPO}/releases",
        "pc_asset": {"name": pc_name,
                     "browser_download_url": f"{base}/{pc_name}"} if pc_name else None,
        "apk_asset": {"name": f"PocketDesk-v{ver}-android.apk",
                      "browser_download_url": f"{base}/PocketDesk-v{ver}-android.apk"},
    }


class UpdateCheckWorker(QThread):
    """后台查询 GitHub 最新版本，避免阻塞 UI。"""

    result = Signal(object)  # dict 成功 / None 失败或无新版

    def run(self) -> None:
        try:
            self.result.emit(fetch_latest_release())
        except Exception:
            self.result.emit(None)


_NET_HINTS = (
    ("unexpected_eof", "与 GitHub 的连接被中途断开（TLS 提前结束）"),
    ("eof occurred", "与 GitHub 的连接被中途断开（TLS 提前结束）"),
    ("timed out", "下载超时（连接长时间没有数据）"),
    ("timeout", "下载超时（连接长时间没有数据）"),
    ("connection reset", "连接被对方重置（网络中断）"),
    ("connection aborted", "连接被中断"),
    ("remote end closed", "服务器提前关闭了连接"),
    ("getaddrinfo", "解析不了 GitHub 域名，请检查网络或 DNS"),
    ("name or service not known", "解析不了 GitHub 域名，请检查网络或 DNS"),
    ("refused", "连不上下载服务器（连接被拒绝），稍后再试或改用浏览器下载"),
    ("10061", "连不上下载服务器（连接被拒绝），稍后再试或改用浏览器下载"),
    ("10054", "连接被对方重置（网络中断）"),
    ("10060", "连接超时（网络太慢或被拦截）"),
    ("11001", "解析不了 GitHub 域名，请检查网络或 DNS"),
    ("certificate verify failed", "证书校验失败（可能有代理/中间设备拦截）"),
    ("sslv3", "TLS 握手失败（可能被网络中间设备拦截）"),
    ("handshake", "TLS 握手失败（可能被网络中间设备拦截）"),
)


def _human_download_error(exc: BaseException) -> str:
    """把 ssl/urllib 的英文堆栈翻译成一句人话，原始文本只作兜底。"""
    txt = str(exc) or exc.__class__.__name__
    low = txt.lower()
    for key, hint in _NET_HINTS:
        if key in low:
            return hint
    return txt[:110]


class UpdateDownloadWorker(QThread):
    """后台下载更新包，按进度上报。

    GitHub 的资产下载在国内经常中途被掐断（典型是
    `[SSL: UNEXPECTED_EOF_WHILE_READING] EOF occurred in violation of protocol`），
    一次失败就报错让用户重来体验很差。这里改成：断点续传 + 自动重试，
    每次从已下到的字节继续，最多 4 次；全失败才把原因翻译成人话抛给界面。
    """

    progress = Signal(int, int)   # 已下载字节 / 总字节（总未知为 -1）
    done = Signal(bool, str)      # 成功 / 错误信息

    MAX_ATTEMPTS = 4
    RETRYABLE_HTTP = (403, 408, 429, 500, 502, 503, 504)

    def __init__(self, url: str, dest: Path) -> None:
        super().__init__()
        self._url = url
        self._dest = dest

    def run(self) -> None:
        have = self._size()
        last: BaseException | None = None
        for attempt in range(1, self.MAX_ATTEMPTS + 1):
            try:
                self._fetch(have)
                total = self._size()
                if total <= 0:
                    raise IOError("下载到的文件是空的")
                self.done.emit(True, str(self._dest))
                return
            except urllib.error.HTTPError as exc:
                if exc.code == 404:
                    self.done.emit(False, "新版本的安装包还没上传完成（404），稍后点「检查更新」重试")
                    return
                if exc.code == 416:
                    # Range 越界：本地残留文件大小对不上，丢掉从头再来
                    self._reset()
                    have = 0
                    last = exc
                    continue
                if exc.code not in self.RETRYABLE_HTTP:
                    self.done.emit(False, f"下载失败：服务器返回 HTTP {exc.code}")
                    return
                last = exc
            except Exception as exc:  # noqa: BLE001 — 网络类异常统一续传重试
                last = exc
            have = self._size()
            if attempt < self.MAX_ATTEMPTS:
                time.sleep(1.2 * attempt)   # 1.2 / 2.4 / 3.6 秒，给链路一点恢复时间
        got_mb = have / 1048576 if have > 0 else 0
        msg = _human_download_error(last) if last is not None else "未知原因"
        tail = f"，已试 {self.MAX_ATTEMPTS} 次"
        if got_mb > 0:
            tail += f"（已下 {got_mb:.1f} MB，重试会接着下）"
        self.done.emit(False, msg + tail)

    # ---------------- 内部 ----------------

    def _size(self) -> int:
        try:
            return self._dest.stat().st_size if self._dest.exists() else 0
        except OSError:
            return 0

    def _reset(self) -> None:
        try:
            self._dest.unlink()
        except OSError:
            pass

    @staticmethod
    def _total_from_range(value: str | None, have: int) -> int:
        """从 `Content-Range: bytes 100-999/1000` 里取总长度，取不到返回 -1。"""
        try:
            return int((value or "").rsplit("/", 1)[1])
        except (IndexError, ValueError):
            return -1

    def _fetch(self, have: int) -> None:
        headers = {"User-Agent": "PocketDesk-Updater"}
        if have > 0:
            headers["Range"] = f"bytes={have}-"
        req = urllib.request.Request(self._url, headers=headers)
        with urllib.request.urlopen(req, timeout=30) as r:
            status = getattr(r, "status", 200) or 200
            ctype = (r.headers.get("Content-Type") or "").lower()
            if have > 0 and status == 206:
                total = self._total_from_range(r.headers.get("Content-Range"), have)
                mode, got = "ab", have
            else:
                # 服务器不认 Range（返回 200 整包）或首次下载：从头写
                if "text/html" in ctype:
                    raise IOError("下载到的是网页而不是安装包，可能被网络拦截")
                total = int(r.headers.get("Content-Length") or -1)
                mode, got = "wb", 0
            with open(self._dest, mode) as f:
                while True:
                    chunk = r.read(256 * 1024)
                    if not chunk:
                        break
                    f.write(chunk)
                    got += len(chunk)
                    self.progress.emit(got, total)
            if total > 0 and got < total:
                # 连接被提前掐断：保留已写字节，靠下一轮的 Range 续传
                raise ConnectionAbortedError(f"连接提前结束（{got}/{total} 字节）")


_UPDATE_DIR: "Path | None" = None


def _update_dir() -> Path:
    """更新包与日志的固定落点：Windows %LOCALAPPDATA%/PocketDesk/update，
    macOS ~/Library/Application Support/PocketDesk/update（不可写时退回 TEMP）。"""
    global _UPDATE_DIR
    if _UPDATE_DIR is not None:
        return _UPDATE_DIR
    candidates = ([
        Path.home() / "Library" / "Application Support" / "PocketDesk" / "update",
        Path.home() / "Downloads",
    ] if IS_MAC else [
        Path(os.environ.get("LOCALAPPDATA") or Path.home()) / "PocketDesk" / "update",
    ]) + [Path(tempfile.gettempdir()) / "pocketdesk_update"]
    for base in candidates:
        try:
            base.mkdir(parents=True, exist_ok=True)
            probe = base / ".write_test"
            probe.write_bytes(b"1")
            probe.unlink()
            _UPDATE_DIR = base
            return base
        except OSError:
            continue
    _UPDATE_DIR = Path(tempfile.gettempdir())
    return _UPDATE_DIR


def _ulog(msg: str) -> None:
    """写自更新日志。尽力而为：任何异常都不能影响升级主流程。"""
    try:
        with open(_update_dir() / "update.log", "a", encoding="utf-8", errors="replace") as fh:
            fh.write(time.strftime("[%Y-%m-%d %H:%M:%S] ") + msg + "\n")
    except Exception:  # noqa: BLE001
        pass


def _apply_update(new_exe: str) -> "tuple[bool, str]":
    """在当前进程内完成替换：改名运行中的 exe → 拷入新版 → 拉起新进程。

    运行中的 exe 允许改名（只是不能删除/覆盖），所以不需要外部批处理脚本：
    之前用 cmd + %TEMP%\\*.bat 的做法一旦脚本没生成/被杀软拦下，界面就会永远停在
    「正在重启升级…」，用户只能强杀。现在每一步都有日志、失败必回滚并返回原因。
    """
    cur = Path(sys.executable).resolve()
    new = Path(new_exe)
    _ulog("=" * 46)
    _ulog(f"apply start pid={os.getpid()} cur={cur} new={new}")

    if not new.is_file():
        return False, "更新包已丢失（可能被杀毒软件隔离），请重新下载"
    size = new.stat().st_size
    if size < 1024 * 1024:
        return False, f"更新包不完整（{size} 字节），请重新下载"
    try:
        with open(new, "rb") as fh:
            magic = fh.read(2)
    except OSError as exc:
        return False, f"读取更新包失败：{exc}"
    if magic != b"MZ":
        return False, "更新包校验失败（不是 Windows 程序），请重新下载"

    old = cur.with_name(cur.name + ".old")
    tmp = cur.with_name(cur.name + ".new")
    for stale in (old, tmp, cur.with_name(cur.name + ".bad")):
        try:
            if stale.exists():
                stale.unlink()
        except OSError:
            pass

    def _rollback(reason: str) -> "tuple[bool, str]":
        """任何一步失败都把原路径恢复成旧版，绝不留下一个残缺的 exe。"""
        _ulog("rollback: " + reason)
        try:
            if old.exists():
                try:
                    if cur.exists():
                        cur.unlink()
                except OSError:
                    pass
                os.replace(str(old), str(cur))
                _ulog("rollback ok, old build restored")
        except OSError as exc:
            _ulog(f"rollback failed: {exc}")
        try:
            if tmp.exists():
                tmp.unlink()
        except OSError:
            pass
        return False, reason

    # 先拷到同目录的 .new：58MB 的落盘放在改名之前，把"原路径真空期"压到一次 rename 的时间。
    try:
        shutil.copy2(str(new), str(tmp))
        if tmp.stat().st_size != size:
            raise OSError("写入后大小不一致")
        _ulog(f"staged new build ({size} bytes) -> {tmp.name}")
    except OSError as exc:
        return _rollback(f"写入新版本失败：{exc}")

    try:
        os.replace(str(cur), str(old))          # 运行中的 exe 允许改名，不允许删除
        _ulog(f"renamed running exe -> {old.name}")
        os.replace(str(tmp), str(cur))           # 秒级完成，原路径立刻有可执行文件
    except OSError as exc:
        _ulog(f"swap failed: {exc}")
        return _rollback(f"无法替换程序文件（被占用或无权限）：{exc}")

    env = {k: v for k, v in os.environ.items() if not k.startswith("_PYI")}
    flags = getattr(subprocess, "DETACHED_PROCESS", 0) | getattr(
        subprocess, "CREATE_NEW_PROCESS_GROUP", 0)
    try:
        proc = subprocess.Popen(
            [str(cur), "--after-update"], cwd=str(cur.parent), env=env, close_fds=True,
            creationflags=flags, stdin=subprocess.DEVNULL,
            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        _ulog(f"new build launched, pid={proc.pid}")
    except OSError as exc:
        return _rollback(f"启动新版本失败：{exc}")

    try:
        new.unlink()
    except OSError:
        pass
    return True, ""


def _cleanup_update_leftovers() -> None:
    """启动时清理上一轮更新遗留：<exe>.old / .bad 与过期安装包。"""
    try:
        cur = Path(sys.executable).resolve()
        for p in (cur.with_name(cur.name + ".old"), cur.with_name(cur.name + ".new"),
                  cur.with_name(cur.name + ".bad")):
            try:
                if p.exists():
                    p.unlink()
                    _ulog(f"cleaned leftover {p.name}")
            except OSError:
                pass
    except Exception:  # noqa: BLE001
        pass
    try:
        cutoff = time.time() - 6 * 3600
        for f in _update_dir().glob("PocketDesk-*.exe"):
            try:
                if f.stat().st_mtime < cutoff:
                    f.unlink()
            except OSError:
                pass
    except Exception:  # noqa: BLE001
        pass


class UpdateDialog(RoundDialog):
    """应用内更新弹窗：Windows 安装版自动替换重启；macOS 下载 dmg 并打开；免安装版引导发布页。"""

    def __init__(self, parent: QWidget, cur_ver: str, rel: dict, portable: bool = False) -> None:
        super().__init__(parent, width=460)
        self.rel = rel
        self.portable = portable
        self._worker: UpdateDownloadWorker | None = None
        self._tmp_file: Path | None = None
        self._failed = False
        self._retryable = False

        v = QVBoxLayout(self)
        v.setContentsMargins(26, 22, 26, 20)
        v.setSpacing(10)

        v.addWidget(self._title("发现新版本"))
        row = QHBoxLayout()
        cur = self._text(f"当前 v{cur_ver}", "#8b9ab8")
        arrow = self._text("→", "#8b9ab8")
        new = self._text(f"v{rel['ver']}", "#4ade80")
        for w in (cur, arrow, new):
            row.addWidget(w)
        row.addStretch(1)
        v.addLayout(row)

        v.addWidget(self._label("更新日志", "cardTitle"))
        log = QPlainTextEdit(rel["notes"])
        log.setReadOnly(True)
        log.setObjectName("updateLog")
        log.setFixedHeight(170)
        v.addWidget(log)

        self.progress = QProgressBar()
        self.progress.setRange(0, 100)
        self.progress.setObjectName("updateBar")
        self.progress.setVisible(False)
        v.addWidget(self.progress)
        self.status = self._text(
            "将下载 macOS 安装镜像并打开，拖入「应用程序」完成升级；首次打开若被系统拦截，请在「系统设置 → 隐私与安全性 → 安全性」点「仍要打开」" if IS_MAC
            else "免安装版不做自动替换，请点「去下载」到发布页手动下载新版 exe 覆盖"
            if portable else "", "#8b9ab8")
        self.status.setWordWrap(True)
        self.status.setTextFormat(Qt.RichText)       # 失败时给「改用浏览器下载」链接
        self.status.setOpenExternalLinks(True)
        v.addWidget(self.status)

        btns = QHBoxLayout()
        self.install_btn = QPushButton(
            "下载安装镜像" if IS_MAC else ("去下载" if portable else "立即更新"))
        self.install_btn.setObjectName("primary")
        self.install_btn.setCursor(Qt.PointingHandCursor)
        self.install_btn.clicked.connect(self._primary_action)
        later = QPushButton("稍后再说")
        later.setObjectName("ghost")
        later.setCursor(Qt.PointingHandCursor)
        later.clicked.connect(self.reject)
        btns.addWidget(later, 1)
        btns.addWidget(self.install_btn, 1)
        v.addLayout(btns)

    def _title(self, t: str) -> QLabel:
        lab = QLabel(t)
        lab.setStyleSheet("color:#e9f0ff;font-size:17px;font-weight:700;")
        return lab

    def _label(self, t: str, obj: str) -> QLabel:
        lab = QLabel(t)
        lab.setObjectName(obj)
        return lab

    def _text(self, t: str, color: str) -> QLabel:
        lab = QLabel(t)
        lab.setStyleSheet(f"color:{color};font-size:12px;")
        return lab

    def _primary_action(self) -> None:
        """下载失败可重试；免安装版/不可重试的失败：打浏览器到发布页手动下载。"""
        if self._retryable and not self.portable:
            self._retryable = False
            self._failed = False
            self._start_download()
            return
        if self.portable or self._failed:
            webbrowser.open(self.rel["html_url"])
            self.reject()
            return
        self._start_download()

    def _start_download(self) -> None:
        asset = self.rel.get("pc_asset")
        if not asset:
            # 没有 exe 附件：退回浏览器打开发布页
            webbrowser.open(self.rel["html_url"])
            self.reject()
            return
        self._tmp_file = ((Path.home() / "Downloads" / str(asset["name"]))
                          if IS_MAC else _update_dir() / str(asset["name"]))
        self.progress.setRange(0, 100)
        self.progress.setValue(0)
        self.progress.setVisible(True)
        self.status.setStyleSheet("color:#8b9ab8;font-size:12px;")
        self.status.setText("正在下载更新包…")
        self.install_btn.setEnabled(False)
        self.install_btn.setText("下载中…")
        self._worker = UpdateDownloadWorker(str(asset["browser_download_url"]), self._tmp_file)
        self._worker.progress.connect(self._on_progress)
        self._worker.done.connect(self._on_done)
        self._worker.start()

    def _on_progress(self, got: int, total: int) -> None:
        if total > 0:
            self.progress.setValue(min(100, int(got * 100 / total)))
            self.status.setText(f"正在下载更新包… {got / 1048576:.1f} / {total / 1048576:.1f} MB")
        else:
            self.progress.setRange(0, 0)
            self.status.setText(f"正在下载更新包… {got / 1048576:.1f} MB")

    def _on_done(self, ok: bool, info: str) -> None:
        if not ok:
            # 网络类失败（已自动续传重试过）：按钮变「重试下载」，再失败就拿浏览器兜底
            retryable = bool(self.rel.get("pc_asset")) and (not self.portable or IS_MAC)
            self._fail(info if info.startswith("新版本") else "下载失败：" + str(info),
                       retryable=retryable)
            return
        if IS_MAC:
            # macOS 不替换运行中的 .app：打开 dmg，由用户拖入「应用程序」完成升级
            try:
                subprocess.Popen(["open", str(self._tmp_file)], shell=False)
                self.status.setText("已下载并打开安装镜像，请将 PocketDesk 拖入「应用程序」；首次打开若提示无法验证，到「系统设置 → 隐私与安全性 → 安全性」点「仍要打开」")
                self.install_btn.setText("完成")
                Toast(self, "新版 dmg 已下载并打开，拖入「应用程序」；首次打开若被拦截，去「隐私与安全性」点「仍要打开」").popup(4000)
                self.accept()
            except Exception as exc:
                self._fail(f"已下载到「下载/{Path(self._tmp_file).name}」，请手动双击安装：{exc}")
            return
        # 之前的版本在这里生成 %TEMP%\*.bat 交给 cmd 执行，脚本一旦没落地就永远停在
        # 「正在重启升级…」。改成进程内替换：有日志、失败必回滚、失败必给出原因和出口。
        self.progress.setValue(100)
        self.status.setText("下载完成，正在替换文件并重启…")
        self.install_btn.setText("正在重启…")
        self.repaint()
        QApplication.processEvents()
        ok, err = _apply_update(str(self._tmp_file))
        if not ok:
            self._fail("升级失败：" + err)
            return
        _ulog("app exiting to let new build take over")
        os._exit(0)

    def _fail(self, msg: str, retryable: bool = False) -> None:
        """失败绝不留在假进度上：把原因摆到界面，并给重试 / 手动下载的出口。"""
        self._failed = True
        self._retryable = retryable
        html_url = html.escape(str(self.rel.get("html_url") or ""), quote=True)
        tip = (f'<br><a href="{html_url}" style="color:#4ade80;">改用浏览器手动下载</a>'
               '<span style="color:#8b9ab8;">（可断点续传，网络差时更稳）</span>')
        self.status.setStyleSheet("color:#f87171;font-size:12px;")
        self.status.setText(msg + tip)
        self.progress.setVisible(False)
        self.install_btn.setEnabled(True)
        if self.portable:
            self.install_btn.setText("去下载")
        else:
            self.install_btn.setText("重试下载" if retryable else "手动下载新版")


def _app_name_ok(name: str) -> bool:
    low = name.lower()
    return bool(name.strip()) and not any(
        k in low for k in ("卸载", "uninstall", "help", "readme", "文档", "帮助")) and \
        Path(name).suffix.lower() not in (".exe", ".lnk")  # 排除把文件名当显示名


def _clean_icon_path(raw: str) -> str:
    """DisplayIcon 常为 'C:\\a\\b.exe,0' 或带引号，取真实 exe 路径。"""
    s = (raw or "").strip().strip('"')
    if "," in s:
        head, tail = s.rsplit(",", 1)
        if tail.strip().isdigit():
            s = head.strip().strip('"')
    return s


def _scan_registry() -> list[tuple[str, str]]:
    """纯 Python 扫描注册表卸载项 + App Paths，不依赖 PowerShell 子进程。"""
    found: dict[str, tuple[str, str]] = {}
    try:
        import winreg
    except Exception:
        return []
    uninst = [
        (winreg.HKEY_LOCAL_MACHINE, r"SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall"),
        (winreg.HKEY_LOCAL_MACHINE, r"SOFTWARE\WOW6432Node\Microsoft\Windows\CurrentVersion\Uninstall"),
        (winreg.HKEY_CURRENT_USER, r"SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall"),
    ]
    for hive, sub in uninst:
        try:
            key = winreg.OpenKey(hive, sub)
        except OSError:
            continue
        i = 0
        while True:
            try:
                sk = winreg.OpenKey(key, winreg.EnumKey(key, i))
                i += 1
            except OSError:
                break
            try:
                name = winreg.QueryValueEx(sk, "DisplayName")[0]
                icon = winreg.QueryValueEx(sk, "DisplayIcon")[0]
            except OSError:
                winreg.CloseKey(sk)
                continue
            winreg.CloseKey(sk)
            if not name or not _app_name_ok(name):
                continue
            path = _clean_icon_path(str(icon))
            if Path(path).suffix.lower() not in (".exe", ".com", ".msc", ".bat", ".cmd") or not Path(path).exists():
                continue
            found.setdefault(name.strip().lower(), (name.strip(), path))
    # App Paths：补充 "开始菜单找不到但注册表有" 的程序
    try:
        ap = winreg.OpenKey(winreg.HKEY_LOCAL_MACHINE, r"SOFTWARE\Microsoft\Windows\CurrentVersion\App Paths")
        i = 0
        while True:
            try:
                exe_name = winreg.EnumKey(ap, i)
                i += 1
            except OSError:
                break
            try:
                sk = winreg.OpenKey(ap, exe_name)
                path = _clean_icon_path(winreg.QueryValueEx(sk, "")[0])
                winreg.CloseKey(sk)
            except OSError:
                continue
            if Path(path).suffix.lower() == ".exe" and Path(path).exists():
                name = Path(exe_name).stem
                if _app_name_ok(name):
                    found.setdefault(name.lower(), (name, path))
    except OSError:
        pass
    return sorted(found.values(), key=lambda x: x[0].lower())


def scan_installed_apps() -> list[tuple[str, str]]:
    """扫描已安装程序，返回按名称排序的 [(名称, 目标路径)] 去重列表。
    macOS 扫描 /Applications 与 ~/Applications 的 .app；
    Windows 优先 PowerShell COM 解析全部 .lnk，失败时回退纯 Python 注册表扫描。
    """
    if IS_MAC:
        found: dict[str, tuple[str, str]] = {}
        for root in (Path("/Applications"), Path.home() / "Applications"):
            try:
                for item in root.iterdir():
                    if item.suffix.lower() == ".app" and item.is_dir():
                        found.setdefault(item.stem.lower(), (item.stem, str(item)))
            except OSError:
                continue
        return sorted(found.values(), key=lambda x: x[0].lower())
    found: dict[str, tuple[str, str]] = {}
    ps = (
        "[Console]::OutputEncoding=[System.Text.Encoding]::UTF8;"
        "$sh=New-Object -ComObject WScript.Shell;"
        "$roots=@(\"$env:APPDATA\\Microsoft\\Windows\\Start Menu\\Programs\","
        "\"$env:ProgramData\\Microsoft\\Windows\\Start Menu\\Programs\");"
        "foreach($r in $roots){ if(Test-Path $r){"
        "Get-ChildItem -LiteralPath $r -Recurse -Filter *.lnk -ErrorAction SilentlyContinue | "
        "ForEach-Object { try { $t=$sh.CreateShortcut($_.FullName).TargetPath;"
        "if($t){ Write-Output ($_.BaseName + \"`t\" + $t) } } catch {} } } }"
    )
    try:
        r = subprocess.run(
            ["powershell", "-NoProfile", "-Command", ps],
            capture_output=True, timeout=12,
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
        )
        raw = r.stdout.decode("utf-8", "replace")
        for line in raw.splitlines():
            if "\t" not in line:
                continue
            name, path = line.split("\t", 1)
            name, path = name.strip(), path.strip()
            if not name or not path or not _app_name_ok(name):
                continue
            if Path(path).suffix.lower() not in (".exe", ".com", ".bat", ".cmd", ".msc") or not Path(path).exists():
                continue
            found.setdefault(name.lower(), (name, path))
    except Exception:
        pass  # 子进程失败时走注册表 fallback

    if not found:
        # PowerShell 不可用（exe 环境子进程被拦截等）→ 纯 Python 注册表扫描
        found = {n.lower(): (n, p) for n, p in _scan_registry()}
    return sorted(found.values(), key=lambda x: x[0].lower())


class AppPickerDialog(RoundDialog):
    """已安装程序选择弹窗：搜索 + 多选勾选，一键加入自定义程序。"""

    def __init__(self, parent: QWidget | None = None, existing: list[dict] | None = None,
                 width: int = 480) -> None:
        super().__init__(parent, width)
        self.setWindowTitle("添加程序")
        self.picked: list[tuple[str, str]] = []
        self._items: list[tuple[str, str, QListWidgetItem]] = []
        self._browse_mode = False  # 手动选择 = 纯添加，不做移除
        self._scanned_paths: set[str] = set()  # 弹窗列出的所有程序路径
        existing = existing or []
        self._existing_paths = {str(a.get("path", "")).lower() for a in existing}

        lay = QVBoxLayout(self)
        lay.setContentsMargins(22, 20, 22, 20)
        lay.setSpacing(10)
        title = QLabel("添加自定义程序")
        title.setStyleSheet("color:#dbe6ff;font-size:15px;font-weight:700;")
        lay.addWidget(title)
        tip = QLabel("勾选要添加的程序即可；移除请点下方卡片右上角的 ✕")
        tip.setStyleSheet("color:#8a9bc0;font-size:11px;")
        lay.addWidget(tip)

        self.search = QLineEdit()
        self.search.setPlaceholderText("搜索程序名称…")
        self.search.textChanged.connect(self._filter)
        lay.addWidget(self.search)

        self.list = QListWidget()
        self.list.setSelectionMode(QAbstractItemView.NoSelection)
        self.list.setIconSize(QSize(20, 20))
        # 横向滚动条永不出现（状态占位与列表内容宽度对齐视口即可）
        self.list.setHorizontalScrollBarPolicy(Qt.ScrollBarAlwaysOff)
        self.list.setStyleSheet(
            "QListWidget{background:#0a1120;border:1px solid #24314f;border-radius:10px;padding:4px;}"
            "QListWidget::item{color:#dbe6ff;padding:5px 8px;border-radius:6px;}"
            "QListWidget::item:hover{background:rgba(255,255,255,14);}"
            "QListWidget::item:selected{background:transparent;}"
            "QListWidget::indicator{width:16px;height:16px;border-radius:4px;"
            "border:1px solid #3a4d73;background:#0a1120;}"
            "QListWidget::indicator:checked{background:#4ade80;border:1px solid #4ade80;}"
        )
        self.list.itemChanged.connect(self._on_check)
        lay.addWidget(self.list, 1)
        # 状态占位容器：扫描中转圈 / 扫不到显示空状态图标
        self._status = QWidget()
        sv = QVBoxLayout(self._status)
        sv.setAlignment(Qt.AlignHCenter | Qt.AlignVCenter)
        sv.setContentsMargins(0, 30, 0, 30)
        sv.setSpacing(10)
        self._status_icon = ScanIcon("loading")
        sv.addWidget(self._status_icon, 0, Qt.AlignHCenter)
        self._status_title = QLabel("程序扫描中…")
        self._status_title.setStyleSheet("color:#cbd8f0;font-size:13px;font-weight:600;")
        self._status_title.setAlignment(Qt.AlignHCenter)
        sv.addWidget(self._status_title)
        self._status_sub = QLabel("首次扫描可能需要几秒")
        self._status_sub.setStyleSheet("color:#7184a8;font-size:11px;")
        self._status_sub.setAlignment(Qt.AlignHCenter)
        sv.addWidget(self._status_sub)
        self._status_item = QListWidgetItem()
        self._status_item.setFlags(self._status_item.flags() & ~Qt.ItemIsEnabled)
        self._status_item.setSizeHint(QSize(360, 220))
        self.list.addItem(self._status_item)
        self.list.setItemWidget(self._status_item, self._status)

        # 后台线程扫描：UI 立即显示 loading，不卡顿
        self._worker = ScanWorker(self)
        self._worker.result.connect(self._on_scanned)
        self._worker.start()

        btns = QHBoxLayout()
        browse = FlatButton("手动选择…")
        browse.setObjectName("ghost")
        browse.clicked.connect(self._browse)
        btns.addWidget(browse)
        btns.addStretch(1)
        cancel = FlatButton("取消")
        cancel.setObjectName("ghost")
        cancel.clicked.connect(self.reject)
        btns.addWidget(cancel)
        ok = FlatButton("添加选中")
        ok.setObjectName("primary")
        ok.clicked.connect(self._confirm)
        btns.addWidget(ok)
        lay.addLayout(btns)
        self.setFixedHeight(480)

    def showEvent(self, event) -> None:  # noqa: N802 — Qt 命名
        super().showEvent(event)
        # 布局完成后让状态占位贴合视口：无滚动条、内容垂直水平居中
        QTimer.singleShot(0, self._fit_status)

    def _fit_status(self) -> None:
        vp = self.list.viewport()
        self._status.setFixedSize(max(200, vp.width() - 2), max(160, vp.height() - 2))
        self._status_item.setSizeHint(self._status.size())
        self.list.scrollToTop()

    def _on_scanned(self, apps: list) -> None:
        # 移除状态占位
        row = self.list.row(self._status_item)
        if row >= 0:
            self.list.takeItem(row)
        self._items = []
        self._scanned_paths = {p.lower() for _, p in apps}
        if not apps:
            # 真扫不到：把状态占位切成「暂无程序」空状态图标
            self._status_icon._timer.stop()
            self._status_icon.mode = "empty"
            self._status_icon.update()
            self._status_title.setText("暂无程序")
            self._status_sub.setText("可点左下角「手动选择…」自行添加")
            self._fit_status()
            self.list.addItem(self._status_item)
            self.list.setItemWidget(self._status_item, self._status)
            return
        icons = QFileIconProvider()
        for name, path in apps:
            it = QListWidgetItem(name)
            it.setFlags(it.flags() | Qt.ItemIsUserCheckable)
            already = path.lower() in self._existing_paths
            # 已添加的程序：勾选置灰禁用，提示从卡片 ✕ 移除，杜绝误删
            if already:
                it.setText(name + "  （已添加）")
                it.setFlags(it.flags() & ~Qt.ItemIsEnabled)
                it.setCheckState(Qt.Checked)
            else:
                it.setCheckState(Qt.Unchecked)
            it.setToolTip(("已添加，移除请点设置页卡片右上角 ✕\n" if already else "") + path)
            it.setData(Qt.UserRole, path)
            # 从目标 exe 提取真实图标（各程序自带图标资源）
            it.setIcon(icons.icon(QFileInfo(path)))
            self.list.addItem(it)
            self._items.append((name.lower(), path.lower(), it, already))

    def _filter(self, text: str) -> None:
        t = (text or "").strip().lower()
        for name_low, path_low, it, already in self._items:
            it.setHidden(bool(t) and t not in name_low)

    def _on_check(self, item: QListWidgetItem) -> None:
        # 仅在弹窗内统计勾选，实际收集在 _confirm
        pass

    def _browse(self) -> None:
        path, _ = QFileDialog.getOpenFileName(
            self, "选择要添加的程序", str(Path.home()),
            "程序与快捷方式 (*.exe *.bat *.cmd *.lnk);;所有文件 (*.*)")
        if not path:
            return
        name = Path(path).stem
        if path.lower() in self._existing_paths:
            Toast(self, "该程序已添加", "#fb7185").popup()
            return
        self._browse_mode = True
        self.picked = [(name, path)]
        self.accept()

    def _confirm(self) -> None:
        # 只收集新勾选的（已添加的项被禁用且置灰，不会进来），绝不返回删除信号
        self.picked = [
            (it.text().replace("  （已添加）", ""), str(it.data(Qt.UserRole)))
            for _, _, it, already in self._items
            if not already and it.checkState() == Qt.Checked
        ]
        self.accept()


class Toast(QWidget):
    """右下角淡入淡出提示条（无按钮，几秒后自动消失）。"""

    def __init__(self, parent: QWidget, text: str, color: str = "#4ade80") -> None:
        super().__init__(parent)
        self.setWindowFlags(Qt.Tool | Qt.FramelessWindowHint)
        self.setAttribute(Qt.WA_TranslucentBackground)
        self.setAttribute(Qt.WA_ShowWithoutActivating)
        self._color = color
        self._text = text
        lab = QLabel(text)
        lab.setStyleSheet(
            f"color:{color};background:transparent;font-size:13px;font-weight:700;")
        h = QHBoxLayout(self)
        h.setContentsMargins(20, 13, 20, 13)
        h.addWidget(lab)
        self.adjustSize()
        self._anim = QPropertyAnimation(self, b"windowOpacity", self)
        self._anim.setDuration(220)
        self._anim.setStartValue(0.0)
        self._anim.setEndValue(1.0)
        self._anim.setEasingCurve(QEasingCurve.Type.OutCubic)

    def paintEvent(self, event) -> None:
        p = QPainter(self)
        p.setRenderHint(QPainter.Antialiasing)
        p.setPen(QPen(QColor("#2f4f43"), 1))
        p.setBrush(QColor("#12241c"))
        p.drawRoundedRect(self.rect().adjusted(0, 0, -1, -1), 14, 14)

    def popup(self, seconds: int = 3000) -> None:
        geo = self.parentWidget().geometry()
        self.move(geo.right() - self.width() - 26,
                  geo.bottom() - self.height() - 26)
        self.show()
        self._anim.start()
        QTimer.singleShot(seconds, self._fade_out)

    def _fade_out(self) -> None:
        # 持有引用，避免动画对象被回收；DeleteWhenStopped 是 QAbstractAnimation 的枚举，不是 self 的属性
        self._fade_anim = out = QPropertyAnimation(self, b"windowOpacity", self)
        out.setDuration(260)
        out.setStartValue(self.windowOpacity())
        out.setEndValue(0.0)
        out.finished.connect(self.close)
        out.start()


class ToggleSwitch(QAbstractButton):
    """自绘开关：渐变轨道 + 立体滑块，切换带缓动动画与 hover / 焦点反馈。"""

    W, H = 54, 30

    def __init__(self, parent: QWidget | None = None) -> None:
        super().__init__(parent)
        self.setCheckable(True)
        self.setFixedSize(self.W, self.H)
        self.setFocusPolicy(Qt.StrongFocus)
        self.setCursor(Qt.PointingHandCursor)
        self._pos = 0.0
        self._hover = False
        self._focus_reason = Qt.OtherFocusReason
        self._anim = QPropertyAnimation(self, b"trackPos", self)
        self._anim.setDuration(210)
        self._anim.setEasingCurve(QEasingCurve.OutCubic)
        self.toggled.connect(self._animate_to_checked)

    # QPropertyAnimation 驱动的属性（0=关，1=开）
    def _get_pos(self) -> float:
        return self._pos

    def _set_pos(self, value: float) -> None:
        self._pos = float(value)
        self.update()

    trackPos = Property(float, _get_pos, _set_pos)

    def _animate_to_checked(self, on: bool) -> None:
        self._anim.stop()
        self._anim.setStartValue(self._pos)
        self._anim.setEndValue(1.0 if on else 0.0)
        self._anim.start()

    def focusInEvent(self, event) -> None:
        self._focus_reason = event.reason()
        super().focusInEvent(event)

    def enterEvent(self, event) -> None:
        self._hover = True
        self.update()
        super().enterEvent(event)

    def leaveEvent(self, event) -> None:
        self._hover = False
        self.update()
        super().leaveEvent(event)

    def paintEvent(self, event) -> None:
        p = QPainter(self)
        p.setRenderHint(QPainter.Antialiasing, True)
        w, h = float(self.width()), float(self.height())
        t = max(0.0, min(1.0, self._pos))
        track = QRectF(1.0, 1.0, w - 2.0, h - 2.0)
        radius = track.height() / 2.0

        # 轨道底色（关闭态）
        p.setPen(Qt.NoPen)
        p.setBrush(QColor("#2b3855"))
        p.drawRoundedRect(track, radius, radius)

        # 开启态渐变，随动画进度淡入
        if t > 0.001:
            grad = QLinearGradient(track.left(), 0.0, track.right(), 0.0)
            grad.setColorAt(0.0, QColor("#54d6ff"))
            grad.setColorAt(1.0, QColor("#7c6cff"))
            p.setOpacity(t)
            p.setBrush(QBrush(grad))
            p.drawRoundedRect(track, radius, radius)
            p.setOpacity(1.0)

        # hover 高光
        if self._hover:
            p.setBrush(QColor(255, 255, 255, 16))
            p.drawRoundedRect(track, radius, radius)

        # 内描边，增加层次
        p.setBrush(Qt.NoBrush)
        p.setPen(QPen(QColor(255, 255, 255, 26 if t > 0.5 else 16), 1.0))
        p.drawRoundedRect(track.adjusted(0.5, 0.5, -0.5, -0.5), radius - 0.5, radius - 0.5)

        # 焦点环（仅键盘 Tab 聚焦时显示，鼠标点击不出现外圈线条）
        if self.hasFocus() and self._focus_reason != Qt.MouseFocusReason:
            p.setPen(QPen(QColor(84, 214, 255, 140), 1.5))
            p.setBrush(Qt.NoBrush)
            p.drawRoundedRect(track.adjusted(-2.0, -2.0, 2.0, 2.0), radius + 2, radius + 2)

        # 轨道另一侧的极简状态点
        pad = 3.5
        p.setPen(Qt.NoPen)
        if t > 0.5:
            p.setBrush(QColor(255, 255, 255, int(120 * min(1.0, (t - 0.5) * 2))))
            p.drawEllipse(QRectF(pad + 4.0, h / 2 - 2.5, 5.0, 5.0))
        elif t < 0.5:
            p.setBrush(QColor(255, 255, 255, int(46 * (1 - t * 2))))
            p.drawEllipse(QRectF(w - pad - 9.0, h / 2 - 2.0, 4.0, 4.0))

        # 滑块：按下时轻微收缩，带投影与竖直渐变
        base_d = h - pad * 2
        d = base_d * (0.92 if self.isDown() else 1.0)
        inset = (base_d - d) / 2
        x = pad + (w - pad * 2 - base_d) * t + inset
        knob = QRectF(x, pad + inset, d, d)
        p.setBrush(QColor(3, 8, 20, 110))
        p.drawEllipse(knob.adjusted(0.0, 2.0, 0.0, 2.0))
        kg = QLinearGradient(knob.left(), knob.top(), knob.left(), knob.bottom())
        kg.setColorAt(0.0, QColor("#ffffff"))
        kg.setColorAt(1.0, QColor("#dbe7ff"))
        p.setBrush(QBrush(kg))
        p.setPen(QPen(QColor(255, 255, 255, 170 if self._hover else 90), 1.0))
        p.drawEllipse(knob)
        p.end()


class MainWindow(QMainWindow):
    # 服务线程 -> 界面线程：手机上传/配对的确认请求（object 载荷，跨线程自动排队）
    uploadAsk = Signal(object)
    pairAsk = Signal(object)
    # 诊断线程 -> 界面线程：公网通路检测结果
    diagDone = Signal(list)

    def _on_ipc_connection(self) -> None:
        conn = self._ipc_server.nextPendingConnection()
        if not conn:
            return

        def _handle() -> None:
            conn.readAll()
            self.showNormal()
            self.raise_()
            self.activateWindow()
            conn.disconnectFromServer()

        conn.readyRead.connect(_handle)

    def __init__(self, api: Api):
        super().__init__()
        self.api = api
        self._diag_busy = False
        self._diag_last = 0.0
        self._diag_last_running: bool | None = None  # 上次检测时的服务运行态
        self.api.upload_prompt_cb = self.on_upload_prompt
        self.api.pair_prompt_cb = self.on_pair_prompt
        self.uploadAsk.connect(self.show_upload_ask)
        self.pairAsk.connect(self.show_pair_ask)
        self.diagDone.connect(self.show_diag)
        self.setWindowTitle("PocketDesk · 掌中桌面")
        self.setMinimumSize(1080, 720)
        self.resize(1120, 760)
        self.setWindowIcon(QIcon(str(app_icon_path())))
        if IS_MAC:
            # 单实例唤起：另一个实例通过 QLocalSocket 发 wake，这里恢复并置前窗口
            self._ipc_server = QLocalServer(self)
            QLocalServer.removeServer("PocketDesk_SingleInstance")
            self._ipc_server.newConnection.connect(self._on_ipc_connection)
            self._ipc_server.listen("PocketDesk_SingleInstance")
        self.setStyleSheet(STYLE)
        self.last_logs = 0
        self._last_clients = 0
        self.nav_buttons: dict[str, QPushButton] = {}
        # 「检查更新」按钮（手动检查时按钮文字承载进度与结果）
        self._upd_btns: list[QPushButton] = []
        self._upd_checking = False

        central = QWidget()
        central.setObjectName("central")
        self.setCentralWidget(central)
        root = QHBoxLayout(central)
        root.setContentsMargins(0, 0, 0, 0)
        root.setSpacing(0)

        root.addWidget(self._sidebar())
        main = QWidget()
        main.setObjectName("central")
        ml = QVBoxLayout(main)
        ml.setContentsMargins(0, 0, 0, 0)
        ml.setSpacing(0)
        ml.addWidget(self._topbar())
        self.stack = QStackedWidget()
        self.stack.addWidget(self._overview())
        self.stack.addWidget(self._connect())
        self.stack.addWidget(self._settings())
        ml.addWidget(self.stack)
        root.addWidget(main, 1)

        self.timer = QTimer(self)
        self.timer.timeout.connect(self.refresh)
        self.timer.start(700)
        self.apply_mode_texts()
        self.refresh()
        # 启动后静默检查一次更新（仅安装版；免安装版不主动打扰）
        if IS_INSTALLED:
            QTimer.singleShot(4000, lambda: self.check_update(manual=False))

    # ---------- 应用内更新 ----------
    def _upd_feedback(self, state: str = "idle", ver: str = "") -> None:
        """手动检查更新的回显：直接改按钮文字，保证点了一定有反应且不影响布局。"""
        texts = {
            "busy": ("检查中…", False),
            "latest": ("已是最新", True),
            "fail": ("检查失败", True),
            "new": ("有新版本", True),
            "idle": ("检查更新", True),
        }
        text, enabled = texts.get(state, texts["idle"])
        for btn in getattr(self, "_upd_btns", ()):
            btn.setText(text)
            btn.setEnabled(enabled)
            if ver:
                btn.setToolTip(f"当前已是最新版本 v{ver}")
        if state in ("latest", "fail"):
            # 4 秒后复位；期间若又发起检查则不复位，避免按钮在检查中被重新点亮
            QTimer.singleShot(4000, lambda: None if self._upd_checking
                              else self._upd_feedback("idle"))

    def check_update(self, manual: bool) -> None:
        """查询 GitHub 最新 Release；manual=True 时无论结果都给出提示。"""
        if manual and getattr(self, "_upd_checking", False):
            Toast(self, "正在检查更新，请稍候…", "#4dd4ff").popup(1600)
            return
        self._upd_checking = True
        if manual:
            self._upd_feedback("busy")

        def on_done(rel) -> None:
            self._upd_checking = False
            if rel is None:
                if manual:
                    self._upd_feedback("fail")
                    Toast(self, "检查更新失败：网络不可用或暂无发布版本", "#fbbf24").popup()
                return
            cur = ver_tuple(srv.APP_VERSION)
            new = ver_tuple(rel["ver"])
            if new <= cur:
                if manual:
                    self._upd_feedback("latest", srv.APP_VERSION)
                    Toast(self, f"已是最新版本 v{srv.APP_VERSION}", "#4ade80").popup(2600)
                return
            if manual:
                self._upd_feedback("new")
            UpdateDialog(self, srv.APP_VERSION, rel, portable=not IS_INSTALLED).exec()
            if manual:
                self._upd_feedback()

        self._upd_worker = UpdateCheckWorker()
        self._upd_worker.result.connect(on_done)
        self._upd_worker.start()

    # ---------- 连接模式 ----------
    def set_mode(self, mode: str) -> None:
        if mode == self.api.config.get("conn_mode"):
            return
        self.api.set_conn_mode(mode)
        self.apply_mode_texts()
        self.refresh()

    def apply_mode_texts(self) -> None:
        """按当前连接模式（局域网 / 公网）更新全部提示文案。"""
        wan = self.api.config.get("conn_mode") == "wan"
        self.mode_lan_btn.setChecked(not wan)
        self.mode_wan_btn.setChecked(wan)
        if wan:
            self.side_note.setText("公网 IPv6 直连 · 手机流量可访问 · 不经过外部服务器")
            self.addr_hint.setText(
                "公网模式下手机需使用移动流量（支持 IPv6）。IPv6 地址会随网络变动，"
                "连不上时回来复制最新地址，手机重新粘贴即可。")
            steps = [
                "电脑点击「启动服务」，保持联网（需宽带支持 IPv6）",
                "手机关闭 Wi-Fi 使用流量，在连接页切到「公网连接」",
                "复制下方公网地址粘贴到手机，输入配对码",
                "地址变动后连不上时，回这里复制新地址重试",
            ]
            self.connect_note.setText(
                "设备上线、断开都会在这里实时更新；公网模式下经 IPv6 点对点直连。")
            self.about_info.setText(ABOUT_TEXT)
        else:
            self.side_note.setText("局域网直连 · 不经过外部服务器")
            self.addr_hint.setText("手机与电脑连同一个 Wi-Fi 时使用以下地址。")
            steps = [
                "电脑点击「启动服务」，确认防火墙已放行",
                "手机安装 APK，点「自动发现电脑」",
                "选中电脑连接，输入上面的配对码",
                "之后可使用触摸板、键盘与远程屏幕",
            ]
            self.connect_note.setText(
                "设备上线、断开都会在这里实时更新；任何控制指令都只走局域网。")
            self.about_info.setText(ABOUT_TEXT)
        for lab, text in zip(self.step_labels, steps):
            lab.setText(text)

    # ---------- 组件工厂 ----------
    def card(self, object_name: str = "card") -> QFrame:
        f = QFrame()
        f.setObjectName(object_name)
        shadow = QGraphicsDropShadowEffect(f)
        shadow.setBlurRadius(26)
        shadow.setOffset(0, 8)
        shadow.setColor("#66030910")
        f.setGraphicsEffect(shadow)
        return f

    def label(self, text: str, name: str | None = None) -> QLabel:
        l = QLabel(text)
        if name:
            l.setObjectName(name)
        return l

    def _upd_btn(self, btn: QPushButton) -> None:
        """登记「检查更新」按钮，由 _upd_feedback 统一回显状态。"""
        self._upd_btns.append(btn)

    @staticmethod
    def repolish(widget: QWidget) -> None:
        """objectName 变化后必须重新抛光，不能清空 styleSheet（会丢失继承样式）。"""
        style = widget.style()
        style.unpolish(widget)
        style.polish(widget)
        widget.update()

    # ---------- 侧边栏 ----------
    def _sidebar(self) -> QWidget:
        w = QWidget()
        w.setObjectName("sidebar")
        w.setFixedWidth(226)
        v = QVBoxLayout(w)
        v.setContentsMargins(18, 24, 18, 20)
        v.setSpacing(18)

        brand = QWidget()
        bh = QHBoxLayout(brand)
        bh.setContentsMargins(0, 0, 0, 0)
        bh.setSpacing(11)
        logo = QLabel()
        logo.setPixmap(QIcon(str(app_icon_path())).pixmap(40, 40))
        bh.addWidget(logo)
        bt = QWidget()
        bv = QVBoxLayout(bt)
        bv.setContentsMargins(0, 0, 0, 0)
        bv.setSpacing(0)
        bv.addWidget(self.label("PocketDesk", "brandName"))
        sub_row = QHBoxLayout()
        sub_row.setContentsMargins(0, 0, 0, 0)
        sub_row.setSpacing(6)
        # BETA 版本号里已经带 -beta 后缀，侧栏又有 BETA 角标，会挤成一个「-」，
        # 所以角标存在时把后缀去掉
        sub_row.addWidget(self.label(f"掌中桌面 · v{app_version_short()}", "brandSub"))
        if srv.IS_BETA:
            sub_row.addWidget(self.label("BETA", "betaTag"))
        sub_row.addStretch(1)
        bv.addLayout(sub_row)
        bh.addWidget(bt, 1)
        v.addWidget(brand)

        nav = QWidget()
        nav.setObjectName("nav")
        nv = QVBoxLayout(nav)
        nv.setContentsMargins(0, 0, 0, 0)
        nv.setSpacing(5)
        group = QButtonGroup(self)
        group.setExclusive(True)
        for key, text in [("overview", "  总览"), ("connect", "  连接与安全"), ("settings", "  设置")]:
            b = FlatButton(text)
            b.setCheckable(True)
            b.setCursor(Qt.PointingHandCursor)
            b.clicked.connect(lambda checked=False, k=key: self.navigate(k))
            group.addButton(b)
            self.nav_buttons[key] = b
            nv.addWidget(b)
        self.nav_buttons["overview"].setChecked(True)
        v.addWidget(nav)
        v.addStretch(1)

        sc = self.card("statusCard")
        sv = QVBoxLayout(sc)
        sv.setContentsMargins(14, 14, 14, 14)
        sv.setSpacing(9)
        self.side_service = self.label("服务未启动")
        self.side_clients = self.label("0")
        self.side_input = self.label("允许")
        for title, lab in [("服务状态", self.side_service), ("已连接手机", self.side_clients), ("输入控制", self.side_input)]:
            row = QWidget()
            rh = QHBoxLayout(row)
            rh.setContentsMargins(0, 0, 0, 0)
            rh.addWidget(self.label(title, "muted"))
            rh.addStretch(1)
            rh.addWidget(lab)
            sv.addWidget(row)
        v.addWidget(sc)
        self.side_note = self.label("局域网直连 · 不经过外部服务器", "sideNote")
        self.side_note.setWordWrap(True)  # 文字过长时换行，避免撑出横向滚动
        self.side_note.setMinimumWidth(0)
        v.addWidget(self.side_note)
        return w

    def _topbar(self) -> QWidget:
        w = QWidget()
        w.setFixedHeight(86)
        h = QHBoxLayout(w)
        h.setContentsMargins(30, 0, 30, 0)
        t = QWidget()
        tv = QVBoxLayout(t)
        tv.setContentsMargins(0, 0, 0, 0)
        tv.setSpacing(4)
        self.page_title = self.label("总览", "pageTitle")
        self.page_sub = self.label("手机连接电脑，从这里开始", "pageSub")
        tv.addWidget(self.page_title)
        tv.addWidget(self.page_sub)
        h.addWidget(t)
        h.addStretch(1)
        self.pill = self.label("● 服务未启动", "pill")
        self.pill.setAlignment(Qt.AlignCenter)
        self.pill.setFixedHeight(31)
        h.addWidget(self.pill, 0, Qt.AlignVCenter)
        rb = FlatButton("刷新")
        rb.setObjectName("ghost")
        rb.setCursor(Qt.PointingHandCursor)
        rb.clicked.connect(self.refresh)
        h.addWidget(rb)
        return w

    # ---------- 页面 ----------
    def _overview(self) -> QWidget:
        page = QWidget()
        v = QVBoxLayout(page)
        v.setContentsMargins(30, 24, 30, 30)
        v.setSpacing(18)
        scroll = QScrollArea()
        content = QWidget()
        cv = QVBoxLayout(content)
        cv.setContentsMargins(0, 0, 8, 0)
        cv.setSpacing(18)

        hero = self.card("hero")
        hh = QHBoxLayout(hero)
        hh.setContentsMargins(28, 24, 28, 24)
        left = QWidget()
        lv = QVBoxLayout(left)
        lv.setContentsMargins(0, 0, 0, 0)
        lv.setSpacing(9)
        lv.addWidget(self.label("配对码 · Pairing Code", "eyebrow"))
        code_row = QWidget()
        ch = QHBoxLayout(code_row)
        ch.setContentsMargins(0, 0, 0, 0)
        ch.setSpacing(12)
        self.code_label = self.label("------", "code")
        ch.addWidget(self.code_label)
        self.refresh_code_btn = FlatButton("")
        self.refresh_code_btn.setObjectName("mini")
        self.refresh_code_btn.setIcon(_refresh_icon())
        self.refresh_code_btn.setIconSize(QSize(19, 19))
        self.refresh_code_btn.setFixedSize(38, 38)
        self.refresh_code_btn.setCursor(Qt.PointingHandCursor)
        self.refresh_code_btn.setToolTip(
            "刷新配对码：旧码立即作废，所有已连接设备将被断开、需重新配对")
        self.refresh_code_btn.clicked.connect(self.reset_pair)
        ch.addWidget(self.refresh_code_btn)
        ch.addStretch(1)
        lv.addWidget(code_row)
        lv.addWidget(self.label("手机 App 首次连接时输入这 6 位数字", "desc"))
        actions = QWidget()
        ah = QHBoxLayout(actions)
        ah.setContentsMargins(0, 8, 0, 0)
        ah.setSpacing(9)
        ah.setAlignment(Qt.AlignLeft)
        self.start_btn = FlatButton("启动服务")
        self.start_btn.setObjectName("primary")
        self.start_btn.setCursor(Qt.PointingHandCursor)
        self.start_btn.clicked.connect(self.toggle_server)
        self.copy_btn = FlatButton("复制配对码")
        self.copy_btn.setObjectName("ghost")
        self.copy_btn.setCursor(Qt.PointingHandCursor)
        self.copy_btn.clicked.connect(
            lambda: self.copy_text(self.copy_btn, self.code_label.text()))
        ah.addWidget(self.start_btn)
        ah.addWidget(self.copy_btn)
        ah.addStretch(1)
        lv.addWidget(actions)
        hh.addWidget(left, 1)

        orb = QFrame()
        orb.setObjectName("orb")
        orb.setFixedSize(140, 140)
        ol = QVBoxLayout(orb)
        ol.setAlignment(Qt.AlignCenter)
        inner = QFrame()
        inner.setObjectName("orbInner")
        inner.setFixedSize(76, 76)
        inner.setStyleSheet(
            "border-radius:38px;border:1px solid rgba(124,108,255,180);"
            "background:qlineargradient(x1:0,y1:0,x2:1,y2:1,stop:0 #54d6ff,stop:1 #7c6cff);")
        ol.addWidget(inner)
        self.orb = orb
        self.orb_inner = inner
        hh.addWidget(orb, 0, Qt.AlignRight)
        cv.addWidget(hero)

        row = QWidget()
        rh = QHBoxLayout(row)
        rh.setContentsMargins(0, 0, 0, 0)
        rh.setSpacing(18)

        addr_card = self.card()
        av = QVBoxLayout(addr_card)
        av.setContentsMargins(20, 18, 20, 18)
        av.setSpacing(12)
        addr_head = QWidget()
        ah2 = QHBoxLayout(addr_head)
        ah2.setContentsMargins(0, 0, 0, 0)
        ah2.setSpacing(8)
        ah2.addWidget(self.label("手机访问地址", "cardTitle"))
        ah2.addStretch(1)
        mode_group = QButtonGroup(self)
        mode_group.setExclusive(True)
        self.mode_lan_btn = FlatButton("局域网")
        self.mode_wan_btn = FlatButton("公网 IPv6")
        for b, key in [(self.mode_lan_btn, "lan"), (self.mode_wan_btn, "wan")]:
            b.setCheckable(True)
            b.setObjectName("segBtn")
            b.setCursor(Qt.PointingHandCursor)
            b.setFixedHeight(28)
            b.clicked.connect(lambda checked=False, k=key: self.set_mode(k))
            mode_group.addButton(b)
            ah2.addWidget(b)
        av.addWidget(addr_head)
        # 启动失败的可执行引导：说明占用者 + 一键换端口，不用用户自己猜怎么办
        self.port_err = QFrame()
        self.port_err.setObjectName("warnBox")
        pl = QVBoxLayout(self.port_err)
        pl.setContentsMargins(14, 12, 14, 12)
        pl.setSpacing(7)
        self.port_err_title = self.label("", "warnTitle")
        pl.addWidget(self.port_err_title)
        self.port_err_desc = self.label("", "warnText")
        self.port_err_desc.setWordWrap(True)
        pl.addWidget(self.port_err_desc)
        per = QWidget()
        plh = QHBoxLayout(per)
        plh.setContentsMargins(0, 0, 0, 0)
        plh.setSpacing(8)
        self.port_alt_btn = FlatButton("换端口启动")
        self.port_alt_btn.setObjectName("warnPrimary")
        self.port_alt_btn.setCursor(Qt.PointingHandCursor)
        self.port_alt_btn.clicked.connect(self.use_alt_port)
        plh.addWidget(self.port_alt_btn)
        self.port_cfg_btn = FlatButton("去设置改端口")
        self.port_cfg_btn.setObjectName("warnGhost")
        self.port_cfg_btn.setCursor(Qt.PointingHandCursor)
        self.port_cfg_btn.clicked.connect(self.goto_port_setting)
        plh.addWidget(self.port_cfg_btn)
        plh.addStretch(1)
        pl.addWidget(per)
        self.port_err.hide()
        self._alt_port = 0
        av.addWidget(self.port_err)
        self.addr_hint = self.label("", "muted")
        self.addr_hint.setWordWrap(True)
        av.addWidget(self.addr_hint)
        self.addr_box = QWidget()
        self.addr_layout = QVBoxLayout(self.addr_box)
        self.addr_layout.setContentsMargins(0, 0, 0, 0)
        self.addr_layout.setSpacing(8)
        self.addr_layout.setAlignment(Qt.AlignTop)
        av.addWidget(self.addr_box)
        self.qr_label = QLabel()
        self.qr_label.setAlignment(Qt.AlignCenter)
        self.qr_label.setStyleSheet(
            "background:#0d1425;border:1px solid #24314f;border-radius:12px;padding:8px;")
        self.qr_label.setFixedSize(196, 196)
        self.qr_label.hide()
        av.addWidget(self.qr_label, 0, Qt.AlignHCenter)
        self.qr_hint = self.label("点击上方地址可切换二维码", "muted")
        self.qr_hint.setAlignment(Qt.AlignCenter)
        self.qr_hint.hide()
        av.addWidget(self.qr_hint)
        av.addStretch(1)
        rh.addWidget(addr_card)

        steps_card = self.card()
        sv = QVBoxLayout(steps_card)
        sv.setContentsMargins(20, 18, 20, 18)
        sv.setSpacing(10)
        sv.addWidget(self.label("快速开始", "cardTitle"))
        self.step_labels: list[QLabel] = []
        for i in range(4):
            line = QWidget()
            lh = QHBoxLayout(line)
            lh.setContentsMargins(0, 0, 0, 0)
            lh.setSpacing(10)
            lh.setAlignment(Qt.AlignTop)
            num = self.label(str(i + 1), "stepNum")
            num.setFixedWidth(22)
            lh.addWidget(num)
            tx = self.label("", "step")
            tx.setWordWrap(True)
            self.step_labels.append(tx)
            lh.addWidget(tx, 1)
            sv.addWidget(line)
        sv.addStretch(1)
        rh.addWidget(steps_card)

        # 公网模式：通路检测卡片（切换到公网时显示并自动检测）
        diag_card = self.card()
        dv = QVBoxLayout(diag_card)
        dv.setContentsMargins(20, 18, 20, 18)
        dv.setSpacing(10)
        dh = QHBoxLayout()
        dh.addWidget(self.label("公网通路检测", "cardTitle"))
        self.diag_stamp = self.label("", "muted")
        self.diag_stamp.setStyleSheet("color:#6f7f9f;font-size:11px;")
        dh.addWidget(self.diag_stamp)
        dh.addStretch(1)
        self.diag_retry = FlatButton("重新检测")
        self.diag_retry.setObjectName("mini")
        self.diag_retry.setCursor(Qt.PointingHandCursor)
        self.diag_retry.clicked.connect(self.start_diag)
        dh.addWidget(self.diag_retry)
        dv.addLayout(dh)
        self.diag_box = QVBoxLayout()
        self.diag_box.setSpacing(8)
        dv.addLayout(self.diag_box)
        self.diag_placeholder = self.label("正在检测各项通路…", "muted")
        dv.addWidget(self.diag_placeholder)
        self.diag_card = diag_card
        diag_card.hide()
        cv.addWidget(row)
        cv.addWidget(diag_card)  # 整行下方占满宽度，不再挤占地址/快速开始两列

        log_card = self.card()
        lg = QVBoxLayout(log_card)
        lg.setContentsMargins(20, 18, 20, 18)
        lg.setSpacing(10)
        head = QWidget()
        hd = QHBoxLayout(head)
        hd.setContentsMargins(0, 0, 0, 0)
        hd.addWidget(self.label("运行日志", "cardTitle"))
        hd.addStretch(1)
        clear = FlatButton("清空")
        clear.setObjectName("mini")
        clear.setCursor(Qt.PointingHandCursor)
        clear.clicked.connect(self.clear_logs)
        hd.addWidget(clear)
        lg.addWidget(head)
        self.log_view = QPlainTextEdit()
        self.log_view.setReadOnly(True)
        self.log_view.setFixedHeight(190)
        lg.addWidget(self.log_view)
        cv.addWidget(log_card)

        content.setObjectName("pageContent")
        content.setAttribute(Qt.WA_StyledBackground, True)
        scroll.setWidget(content)
        scroll.setWidgetResizable(True)
        scroll.viewport().setAutoFillBackground(False)
        QTimer.singleShot(0, lambda: scroll.verticalScrollBar().setValue(0))
        v.addWidget(scroll)
        return page

    def _connect(self) -> QWidget:
        page = QWidget()
        v = QVBoxLayout(page)
        v.setContentsMargins(30, 24, 30, 30)
        v.setSpacing(0)
        scroll = QScrollArea()
        content = QWidget()
        content.setObjectName("pageContent")
        content.setAttribute(Qt.WA_StyledBackground, True)
        cv = QVBoxLayout(content)
        cv.setContentsMargins(0, 0, 8, 0)
        cv.setSpacing(18)

        hero = self.card()
        h = QHBoxLayout(hero)
        h.setContentsMargins(24, 20, 24, 20)
        icon = QLabel("▣")
        icon.setStyleSheet("font-size:34px;color:#54d6ff;background:rgba(84,214,255,25);"
                           "border:1px solid rgba(84,214,255,60);border-radius:18px;padding:12px;")
        h.addWidget(icon)
        txt = QWidget()
        tv = QVBoxLayout(txt)
        tv.setContentsMargins(0, 0, 0, 0)
        tv.addWidget(self.label("实时连接", "cardTitle"))
        self.connect_note = self.label(
            "设备上线、断开都会在这里实时更新；任何控制指令都只走局域网。", "muted")
        self.connect_note.setWordWrap(True)
        tv.addWidget(self.connect_note)
        h.addWidget(txt, 1)
        self.big_count = self.label("0", "bigCount")
        h.addWidget(self.big_count)
        cv.addWidget(hero)

        dev_card = self.card()
        dv = QVBoxLayout(dev_card)
        dv.setContentsMargins(22, 18, 22, 18)
        dv.setSpacing(10)
        head = QWidget()
        hh = QHBoxLayout(head)
        hh.setContentsMargins(0, 0, 0, 0)
        hh.addWidget(self.label("在线设备", "cardTitle"))
        hh.addStretch(1)
        self.attempts_label = self.label("配对失败 0 次", "devMeta")
        hh.addWidget(self.attempts_label)
        clear_att = FlatButton("清空记录")
        clear_att.setObjectName("mini")
        clear_att.setCursor(Qt.PointingHandCursor)
        clear_att.clicked.connect(self.clear_attempts)
        hh.addWidget(clear_att)
        dv.addWidget(head)
        self.dev_layout = QVBoxLayout()
        self.dev_layout.setContentsMargins(0, 0, 0, 0)
        self.dev_layout.setSpacing(8)
        self.dev_layout.setAlignment(Qt.AlignTop)
        dv.addLayout(self.dev_layout)
        cv.addWidget(dev_card)

        card = self.card()
        cl = QVBoxLayout(card)
        cl.setContentsMargins(22, 18, 22, 18)
        cl.setSpacing(0)
        cl.addWidget(self.label("控制权限", "cardTitle"))

        row1 = QWidget()
        r1 = QHBoxLayout(row1)
        r1.setContentsMargins(0, 14, 0, 14)
        info = QWidget()
        iv = QVBoxLayout(info)
        iv.setContentsMargins(0, 0, 0, 0)
        iv.setSpacing(4)
        iv.addWidget(self.label("允许手机控制"))
        iv.addWidget(self.label("关闭后手机所有按键与鼠标指令都会被拒绝", "muted"))
        r1.addWidget(info, 1)
        self.permission_state = self.label("已允许", "switchStateOn")
        r1.addWidget(self.permission_state)
        self.permission_switch = ToggleSwitch()
        self.permission_switch.setToolTip("允许或暂停手机对本机的鼠标键盘控制")
        self.permission_switch.clicked.connect(self.toggle_input)
        r1.addWidget(self.permission_switch)
        cl.addWidget(row1)

        row2 = QWidget()
        r2 = QHBoxLayout(row2)
        r2.setContentsMargins(0, 14, 0, 14)
        info2 = QWidget()
        i2 = QVBoxLayout(info2)
        i2.setContentsMargins(0, 0, 0, 0)
        i2.setSpacing(4)
        i2.addWidget(self.label("紧急停止"))
        i2.addWidget(self.label("立即拒绝全部输入；恢复只能在电脑端操作", "muted"))
        r2.addWidget(info2, 1)
        panic = FlatButton("立即停止")
        panic.setObjectName("danger")
        panic.setCursor(Qt.PointingHandCursor)
        panic.clicked.connect(lambda: (self.api.set_enabled(False), self.refresh()))
        r2.addWidget(panic)
        cl.addWidget(row2)

        row3 = QWidget()
        r3 = QHBoxLayout(row3)
        r3.setContentsMargins(0, 14, 0, 6)
        info3 = QWidget()
        i3 = QVBoxLayout(info3)
        i3.setContentsMargins(0, 0, 0, 0)
        i3.setSpacing(4)
        i3.addWidget(self.label("让所有手机重新配对"))
        i3.addWidget(self.label("生成新配对码，当前所有连接立即失效", "muted"))
        r3.addWidget(info3, 1)
        reb = FlatButton("重置配对")
        reb.setObjectName("ghost")
        reb.setCursor(Qt.PointingHandCursor)
        reb.clicked.connect(self.reset_pair)
        r3.addWidget(reb)
        cl.addWidget(row3)
        cv.addWidget(card)
        cv.addStretch(1)
        scroll.setWidget(content)
        scroll.setWidgetResizable(True)
        scroll.viewport().setAutoFillBackground(False)
        v.addWidget(scroll)
        self.dev_sig = ""
        return page

    def _setting_row(self, parent: QVBoxLayout, title: str, desc: str) -> tuple[QWidget, QHBoxLayout]:
        row = QWidget()
        h = QHBoxLayout(row)
        h.setContentsMargins(0, 14, 0, 14)
        info = QWidget()
        iv = QVBoxLayout(info)
        iv.setContentsMargins(0, 0, 0, 0)
        iv.setSpacing(4)
        iv.addWidget(self.label(title))
        iv.addWidget(self.label(desc, "muted"))
        h.addWidget(info, 1)
        parent.addWidget(row)
        return row, h

    def _settings(self) -> QWidget:
        page = QWidget()
        v = QVBoxLayout(page)
        v.setContentsMargins(30, 24, 30, 30)
        v.setSpacing(0)
        scroll = QScrollArea()
        content = QWidget()
        content.setObjectName("pageContent")
        content.setAttribute(Qt.WA_StyledBackground, True)
        cv = QVBoxLayout(content)
        cv.setContentsMargins(0, 0, 8, 0)
        cv.setSpacing(18)

        card = self.card()
        cl = QVBoxLayout(card)
        cl.setContentsMargins(22, 14, 22, 14)
        cl.setSpacing(0)
        cl.addWidget(self.label("服务设置", "cardTitle"))

        _, h = self._setting_row(cl, "监听端口", "默认 18788，改完点「启动服务」生效；被占用时换一个即可")
        self.port_edit = QLineEdit(str(DEFAULT_PORT))
        self.port_edit.setFixedWidth(110)
        self.port_edit.setValidator(QIntValidator(1024, 65535, self))
        self.port_edit.setToolTip("端口范围 1024-65535；改完点「启动服务」生效")
        self.port_edit.editingFinished.connect(self.apply_port)
        h.addWidget(self.port_edit)
        self.port_hint = self.label("", "muted")
        self.port_hint.hide()
        cl.addWidget(self.port_hint)

        _, h = self._setting_row(cl, "局域网自动发现", "关闭后手机 App 的「自动发现电脑」将找不到本机，只能手动输入地址")
        self.discovery_check = ToggleSwitch()
        self.discovery_check.setToolTip("开启 / 关闭 UDP 局域网自动发现")
        self.discovery_check.clicked.connect(lambda on: self.api.set_discovery(on))
        h.addWidget(self.discovery_check)

        _, h = self._setting_row(cl, "启动软件时自动开启服务", "下次打开 PocketDesk 无需再点「启动服务」")
        self.autostart_check = ToggleSwitch()
        self.autostart_check.setToolTip("开启 / 关闭启动软件时自动开启服务")
        self.autostart_check.clicked.connect(lambda on: self.api.set_autostart(on))
        h.addWidget(self.autostart_check)

        _, h = self._setting_row(
            cl, "开机自动启动",
            ("登录 macOS 后自动运行 PocketDesk 并开启服务（窗口最小化，不弹窗打扰）"
             if IS_MAC else
             "登录 Windows 后自动运行 PocketDesk 并开启服务（窗口最小化到任务栏，不弹窗打扰）"))
        self.boot_autostart_check = ToggleSwitch()
        self.boot_autostart_check.setEnabled(IS_WIN or IS_MAC)
        self.boot_autostart_check.setToolTip(
            "开启 / 关闭 macOS 登录时自动启动（写入 ~/Library/LaunchAgents）" if IS_MAC
            else "开启 / 关闭 Windows 开机自动启动（写入当前用户的启动项，无需管理员权限）"
            if IS_WIN else "当前系统不支持开机自启")
        self.boot_autostart_check.clicked.connect(self.on_boot_autostart)
        h.addWidget(self.boot_autostart_check)

        if IS_MAC:
            _, h = self._setting_row(
                cl, "辅助功能 / 屏幕录制权限",
                "首次控制或抓屏需授权；授权后点「重新检测」刷新状态")
            self.mac_perm_label = self.label("", "muted")
            h.addWidget(self.mac_perm_label)
            pb = FlatButton("打开系统设置")
            pb.setObjectName("ghost")
            pb.setCursor(Qt.PointingHandCursor)
            pb.clicked.connect(self.open_mac_privacy)
            h.addWidget(pb)
            rc = FlatButton("重新检测")
            rc.setObjectName("ghost")
            rc.setCursor(Qt.PointingHandCursor)
            rc.clicked.connect(self.refresh_mac_permissions)
            h.addWidget(rc)
            QTimer.singleShot(500, self.refresh_mac_permissions)

        _, h = self._setting_row(cl, "重置配对码", "已配对的手机需要重新输入新配对码")
        rb = FlatButton("重置")
        rb.setObjectName("ghost")
        rb.setCursor(Qt.PointingHandCursor)
        rb.clicked.connect(self.reset_pair)
        h.addWidget(rb)

        _, h = self._setting_row(
            cl, "防火墙",
            "打开 macOS 系统防火墙设置，确认允许 PocketDesk 传入连接"
            if IS_MAC else
            "按程序放行入站规则（TCP/UDP、任意端口），换端口后无需重新放行；执行时需管理员权限")
        fw = FlatButton("打开设置" if IS_MAC else "放行端口")
        fw.setObjectName("ghost")
        fw.setCursor(Qt.PointingHandCursor)
        fw.clicked.connect(self.firewall)
        h.addWidget(fw)

        _, h = self._setting_row(
            cl, "软件更新",
            f"当前 v{app_version_short()}。"
            + ("本地构建的测试版（BETA），非正式发布包。" if srv.IS_BETA else "")
            + ("下载 macOS 安装镜像（dmg）并打开，拖入「应用程序」完成升级；首次打开若被系统拦截，在「系统设置 → 隐私与安全性 → 安全性」点「仍要打开」" if IS_MAC
               else "启动时自动检查新版本，确认后自动下载并替换重启（安装版）" if IS_INSTALLED
               else "免安装版：检查到新版本后会跳转发布页手动下载覆盖"))
        up = FlatButton("检查更新")
        up.setObjectName("ghost")
        up.setCursor(Qt.PointingHandCursor)
        up.clicked.connect(lambda: self.check_update(manual=True))
        self._upd_btn(up)
        h.addWidget(up)
        cv.addWidget(card)

        screen_card = self.card()
        sl = QVBoxLayout(screen_card)
        sl.setContentsMargins(22, 14, 22, 14)
        sl.setSpacing(0)
        sl.addWidget(self.label("远程屏幕画质", "cardTitle"))

        _, h = self._setting_row(sl, "截图清晰度", "数值越高画面越清晰，传输也越慢；20-95")
        self.quality_val = self.label("72", "devMeta")
        h.addWidget(self.quality_val)
        self.quality_slider = QSlider(Qt.Horizontal)
        self.quality_slider.setRange(20, 95)
        self.quality_slider.setFixedWidth(200)
        self.quality_slider.valueChanged.connect(self.on_quality)
        h.addWidget(self.quality_slider)

        _, h = self._setting_row(sl, "最大分辨率", "限制手机端可请求的截图比例，低配电脑可调低")
        self.scale_val = self.label("75%", "devMeta")
        h.addWidget(self.scale_val)
        self.scale_slider = QSlider(Qt.Horizontal)
        self.scale_slider.setRange(25, 100)
        self.scale_slider.setSingleStep(5)
        self.scale_slider.setFixedWidth(200)
        self.scale_slider.valueChanged.connect(self.on_scale)
        h.addWidget(self.scale_slider)
        cv.addWidget(screen_card)

        file_card = self.card()
        fl = QVBoxLayout(file_card)
        fl.setContentsMargins(22, 14, 22, 14)
        fl.setSpacing(0)
        fl.addWidget(self.label("文件传输", "cardTitle"))
        _, h = self._setting_row(fl, "默认存储位置",
                                 "手机在「文件」页上传的文件保存到这里，点击路径可直接打开目录")
        self.save_dir_label = self.label(self.api.config.get("save_dir", ""), "pathLink")
        self.save_dir_label.setCursor(Qt.PointingHandCursor)
        self.save_dir_label.setToolTip("点击打开该目录")
        self.save_dir_label.mousePressEvent = lambda event: self.open_save_dir()
        h.addStretch(1)
        h.addWidget(self.save_dir_label, 0)
        h.addSpacing(10)
        sb = FlatButton("修改")
        sb.setObjectName("ghost")
        sb.setCursor(Qt.PointingHandCursor)
        sb.clicked.connect(self.change_save_dir)
        h.addWidget(sb)

        _, h = self._setting_row(
            fl, "文件接收方式",
            "「接收时确认」每次手机传文件都会在电脑上弹出确认框；「自动接收」不经确认直接保存")
        self.recv_combo = QComboBox()
        self.recv_combo.addItems(["接收时确认", "自动接收"])
        self.recv_combo.setFixedWidth(140)
        self.recv_combo.currentIndexChanged.connect(
            lambda idx: self.api.set_upload_confirm(idx == 0))
        h.addWidget(self.recv_combo)
        cv.addWidget(file_card)

        # 自定义打开程序：手机「快捷」页会动态显示这些按钮
        app_card = self.card()
        al = QVBoxLayout(app_card)
        al.setContentsMargins(22, 18, 22, 18)
        al.setSpacing(0)
        al.addWidget(self.label("自定义打开程序", "cardTitle"))
        al.addSpacing(7)
        al.addWidget(self.label(
            "添加后手机「快捷」页会多出对应按钮，点击即在电脑上启动（路径仅保存在本机）",
            "muted"))
        al.addSpacing(18)
        self.custom_apps_layout = FlowLayout(spacing=8)
        al.addLayout(self.custom_apps_layout)
        al.addSpacing(16)
        add_row = QHBoxLayout()
        add_row.addStretch(1)
        add_btn = FlatButton("＋ 添加程序")
        add_btn.setObjectName("ghost")
        add_btn.setCursor(Qt.PointingHandCursor)
        add_btn.clicked.connect(self.add_custom_app)
        add_row.addWidget(add_btn)
        al.addLayout(add_row)
        cv.addWidget(app_card)

        about = self.card()
        av = QVBoxLayout(about)
        av.setContentsMargins(22, 18, 22, 18)
        av.addWidget(self.label("关于", "cardTitle"))
        arow = QHBoxLayout()
        arow.setSpacing(14)
        self.about_info = self.label(ABOUT_TEXT)
        self.about_info.setWordWrap(True)
        self.about_info.setStyleSheet("color:#8b9ab8;font-size:12px;line-height:160%;")
        arow.addWidget(self.about_info, 1)
        up2 = FlatButton("检查更新")
        up2.setObjectName("ghost")
        up2.setCursor(Qt.PointingHandCursor)
        up2.clicked.connect(lambda: self.check_update(manual=True))
        self._upd_btn(up2)
        arow.addWidget(up2, 0, Qt.AlignVCenter)
        av.addLayout(arow)
        cv.addWidget(about)
        cv.addStretch(1)
        scroll.setWidget(content)
        scroll.setWidgetResizable(True)
        scroll.viewport().setAutoFillBackground(False)
        v.addWidget(scroll)
        self.refresh_custom_apps()
        return page

    # ---------- 交互 ----------
    def navigate(self, key: str) -> None:
        for k, b in self.nav_buttons.items():
            b.setChecked(k == key)
        self.stack.setCurrentIndex({"overview": 0, "connect": 1, "settings": 2}[key])
        titles = {
            "overview": ("总览", "手机连接电脑，从这里开始"),
            "connect": ("连接与安全", "管理已连接设备与控制权限"),
            "settings": ("设置", "端口、配对与防火墙"),
        }
        self.page_title.setText(titles[key][0])
        self.page_sub.setText(titles[key][1])

    def toggle_server(self) -> None:
        st = self.api.state()
        if st["running"]:
            self.api.stop()
            self.port_err.hide()
        else:
            try:
                port = int(self.port_edit.text())
            except ValueError:
                port = DEFAULT_PORT
            result = self.api.start(port, auto=bool(self.api.config.get("port_auto")))
            if result.get("ok") and result.get("moved_from"):
                Toast(self, f"端口 {result['moved_from']} 被占用，已自动改用 {result['port']}").popup()
            if not result.get("ok"):
                msg = str(result.get("message") or "启动失败")
                self.log_view.appendPlainText(f"[界面] 启动失败: {msg}")
                if result.get("alt"):
                    self.show_port_error(int(result.get("port", port)), int(result["alt"]))
                else:
                    self.port_err.hide()
            else:
                self.port_err.hide()
        self.refresh()

    def show_port_error(self, port: int, alt: int) -> None:
        """端口被占用时给出可执行方案：讲清谁占着，并给一键换端口按钮。"""
        owner = self.api.port_owner(port)
        if owner == "self":
            self.port_err_title.setText(f"端口 {port} 已被另一个 PocketDesk 占用")
            self.port_err_desc.setText(
                "看起来已经有一个 PocketDesk 在运行并占着这个端口："
                "直接切到那个窗口（或任务栏图标）继续用即可，不用重复启动。\n"
                f"如果那是旧窗口、你想用当前这个，点「改用 {alt} 端口启动」即可，"
                "手机端重新自动发现或扫码就能连上。")
        elif owner == "unknown":
            # 升级重启时最常见：旧进程的监听口还在，但已经开始退出、不再应答
            self.port_err_title.setText(f"端口 {port} 刚被占用，暂时还没释放")
            self.port_err_desc.setText(
                "多半是上一个版本刚退出、端口还在回收（也可能有另一个 PocketDesk 正在关闭）。"
                "等两三秒点上面的「启动服务」再试一次通常就好了。\n"
                f"如果一直不行，点「改用 {alt} 端口启动」换个口即可，"
                "手机端重新「自动发现电脑」或重新扫码就能连上。")
        else:
            self.port_err_title.setText(f"端口 {port} 已被其它程序占用")
            self.port_err_desc.setText(
                "端口是电脑内部给 PocketDesk 用的通信口，换一个不影响使用。"
                f"点「改用 {alt} 端口启动」会自动换到空闲端口；"
                "也可以点「去设置改端口」自己指定。\n"
                "换完后手机端重新「自动发现电脑」或重新扫码即可，旧的地址会失效。")
        self._alt_port = int(alt)
        self.port_alt_btn.setText(f"改用 {alt} 端口启动")
        self.port_err.show()

    def use_alt_port(self) -> None:
        """一键改用空闲端口启动服务。"""
        port = int(getattr(self, "_alt_port", 0) or 0)
        if not port:
            return
        result = self.api.start(port)
        if result.get("ok"):
            self.port_err.hide()
            srv.log(f"已改用 {port} 端口启动服务")
            Toast(self, f"✓ 已换到 {port} 端口启动").popup()
        else:
            alt = int(result.get("alt") or self.api.free_port(port + 1))
            self.log_view.appendPlainText(f"[界面] 启动失败: {result.get('message')}")
            self.show_port_error(port, alt)
        self.refresh()

    def goto_port_setting(self) -> None:
        """跳到设置页并聚焦端口输入框。"""
        self.navigate("settings")
        self.port_edit.setFocus()
        self.port_edit.selectAll()

    def apply_port(self) -> None:
        """手动改端口：即时校验并写入配置，给出可用性提示。"""
        text = self.port_edit.text().strip()
        try:
            port = int(text)
        except ValueError:
            port = int(self.api.config.get("port", DEFAULT_PORT))
            self.port_edit.setText(str(port))
            return
        result = self.api.set_port(port)
        self.port_hint.setText(str(result.get("message", "")))
        self.port_hint.setStyleSheet(
            "color:#fb7185;font-size:11px;" if not result.get("ok") or "占用" in str(result.get("message"))
            else "color:#4ade80;font-size:11px;")
        self.port_hint.show()
        if result.get("ok"):
            self.port_err.hide()

    def _select_addr(self, url: str) -> None:
        """点击地址行：二维码跟随切换，选中项高亮。"""
        if getattr(self, "qr_url", None) == url:
            return
        self.qr_url = url
        for i in range(self.addr_layout.count()):
            w = self.addr_layout.itemAt(i).widget()
            if not w:
                continue
            for lab in w.findChildren(QLabel):
                if lab.objectName() == "address":
                    lab.setProperty("sel", "true" if lab.text() == url else "false")
                    lab.style().unpolish(lab)
                    lab.style().polish(lab)
        self.qr_label.setPixmap(self._qr_pixmap(url))
        self.qr_label.show()
        srv.log(f"二维码已切换为: {url}")

    def _qr_offline_pixmap(self) -> QPixmap:
        """服务未启动时二维码区域的占位图：电源图标 + 提示文字。"""
        pm = QPixmap(180, 180)
        pm.fill(Qt.transparent)
        p = QPainter(pm)
        p.setRenderHint(QPainter.Antialiasing)
        muted = QColor("#3d4c6e")
        # 电源符号：顶部留缺口的圆环 + 竖线
        pen = QPen(muted, 5, Qt.SolidLine, Qt.RoundCap)
        p.setPen(pen)
        p.drawArc(QRectF(65, 34, 50, 50), 130 * 16, 280 * 16)
        p.drawLine(90, 30, 90, 62)
        # 文字
        p.setPen(QColor("#8b9ab8"))
        f = QFont()
        f.setPixelSize(14)
        f.setBold(True)
        p.setFont(f)
        p.drawText(QRectF(0, 100, 180, 24), Qt.AlignCenter, "服务未启动")
        p.setPen(QColor("#63718f"))
        f2 = QFont()
        f2.setPixelSize(11)
        p.setFont(f2)
        p.drawText(QRectF(0, 128, 180, 20), Qt.AlignCenter, "启动服务后显示连接二维码")
        p.end()
        return pm

    def _qr_payload(self, url: str) -> str:
        """二维码内容：选中地址在前、同模式其余地址作为备用（JSON），手机端会逐个探测。"""
        try:
            wan = self.api.config.get("conn_mode") == "wan"
            want_tag = "公网IPv6" if wan else "局域网"
            urls = [a["url"] for a in self.api.state()["addresses"]
                    if a.get("tag") == want_tag]
        except Exception:
            urls = []
        if url in urls:
            urls.remove(url)
        urls.insert(0, url)
        if len(urls) <= 1:
            return url
        return json.dumps({"v": 1, "urls": urls})

    def _qr_pixmap(self, url: str) -> QPixmap:
        import io
        try:
            import qrcode
        except ImportError:
            # 兜底：打包环境漏装 qrcode 时不要崩，显示占位提示
            pm = QPixmap(180, 180)
            pm.fill(QColor("#101828"))
            p = QPainter(pm)
            p.setRenderHint(QPainter.RenderHint.Antialiasing)
            p.setPen(QPen(QColor("#8b9ab8")))
            f = QFont()
            f.setPixelSize(12)
            p.setFont(f)
            p.drawText(QRectF(0, 0, 180, 180), Qt.AlignCenter,
                       "二维码组件缺失\n请直接复制地址连接")
            p.end()
            return pm
        qr = qrcode.QRCode(box_size=5, border=2)
        qr.add_data(self._qr_payload(url))
        qr.make()
        img = qr.make_image(fill_color="#101828", back_color="#ffffff")
        buf = io.BytesIO()
        img.save(buf, "PNG")
        pm = QPixmap()
        pm.loadFromData(buf.getvalue(), "PNG")
        return pm.scaled(180, 180, Qt.KeepAspectRatio, Qt.SmoothTransformation)

    def copy_text(self, btn: FlatButton, text: str, original: str = "复制配对码") -> None:
        """复制到剪贴板；按钮显示「✓ 已复制」3 秒后复原。

        按钮期间不禁用：快速连点每次都会立即复制并重置 3 秒计时。
        """
        text = str(text).strip()
        QApplication.clipboard().setText(text)
        srv.log(f"已复制到剪贴板: {text[:40]}")
        btn.setText("✓ 已复制")
        # 切换到成功态样式（绿色），objectName 需 unpolish/polish 才会重应用 QSS
        orig_name = btn.objectName()

        def restore():
            btn.setObjectName(orig_name)
            btn.style().unpolish(btn)
            btn.style().polish(btn)
            setattr(btn, "_copy_timer", None)

        btn.setObjectName("ghostOk")
        btn.style().unpolish(btn)
        btn.style().polish(btn)
        old = getattr(btn, "_copy_timer", None)
        if old is not None:
            old.stop()
        t = QTimer(btn)
        t.setSingleShot(True)
        t.timeout.connect(lambda: btn.setText(original))
        t.timeout.connect(restore)
        t.start(3000)

    # ---------- 文件接收确认 ----------
    @staticmethod
    def fmt_size(n: float) -> str:
        if n >= 1024 ** 3:
            return f"{n / 1024 ** 3:.1f} GB"
        if n >= 1024 ** 2:
            return f"{n / 1024 ** 2:.1f} MB"
        if n >= 1024:
            return f"{n / 1024:.0f} KB"
        return f"{n:.0f} B"

    def on_upload_prompt(self, device: str, ip: str, count: int, total: int) -> bool:
        """服务线程入口：发信号到界面线程弹窗，阻塞等待用户选择（180 秒超时自动拒绝）。"""
        payload = {"device": device, "ip": ip, "count": count, "total": total,
                   "ev": threading.Event(), "result": [False]}
        self.uploadAsk.emit(payload)
        if not payload["ev"].wait(180):
            srv.log("!! 文件接收确认超时（180 秒），已自动拒绝")
            return False
        return payload["result"][0]

    # ---------- 公网通路检测（后台线程 → diagDone 信号回界面） ----------

    def start_diag(self) -> None:
        if self._diag_busy:
            return
        self._diag_busy = True
        self._diag_last = time.time()
        self.diag_retry.setEnabled(False)
        self.diag_stamp.setText("检测中…")
        self.diag_placeholder.setText("正在检测各项通路…")
        self.diag_placeholder.show()
        threading.Thread(target=self._diag_worker, daemon=True).start()

    def _diag_worker(self) -> None:
        try:
            results = self.api.run_diag()
        except Exception as exc:
            results = [{"name": "检测失败", "ok": False, "note": str(exc)}]
        self.diagDone.emit(results)

    def show_diag(self, results: list) -> None:
        self._diag_busy = False
        self._diag_last = time.time()
        self.diag_retry.setEnabled(True)
        self.diag_stamp.setText(f"结果生成于 {time.strftime('%H:%M:%S')}")
        self.diag_placeholder.hide()
        while self.diag_box.count():
            item = self.diag_box.takeAt(0)
            if item.widget():
                item.widget().deleteLater()
        for r in results:
            if r["ok"] is True:
                color, mark = "#4ade80", "●"
            elif r["ok"] is False:
                color, mark = "#fb7185", "●"
            else:
                color, mark = "#e8b45a", "◇"
            row = QWidget()
            h = QHBoxLayout(row)
            h.setContentsMargins(0, 0, 0, 0)
            h.setSpacing(8)
            lab = self.label("", "muted")
            lab.setTextFormat(Qt.RichText)
            lab.setWordWrap(True)
            lab.setText(
                f'<span style="color:{color};font-weight:700">{mark}</span> '
                f'<b style="color:#dbe6ff">{html.escape(str(r["name"]))}</b>'
                f'<span style="color:{color}">　{html.escape(str(r["note"]))}</span>')
            h.addWidget(lab, 1)
            fix = r.get("fix")
            if fix:
                btn = FlatButton("?")
                btn.setObjectName("mini")
                btn.setFixedSize(22, 22)
                btn.setToolTip("点击查看解决方案")
                btn.setCursor(Qt.PointingHandCursor)
                btn.setStyleSheet(
                    "QPushButton{border:1px solid rgba(255,255,255,0.18);border-radius:11px;"
                    "background:rgba(255,255,255,0.06);color:#9fb3d9;font-weight:700;}"
                    "QPushButton:hover{background:rgba(255,255,255,0.14);color:#ffffff;}")
                btn.clicked.connect(
                    lambda _=False, name=str(r["name"]), text=str(fix):
                    self.show_fix_dialog(name, text))
                h.addWidget(btn, 0, Qt.AlignTop)
            self.diag_box.addWidget(row)

    def show_fix_dialog(self, name: str, fix: str) -> None:
        """诊断项解决方案弹窗：与应用风格一致的深色卡片。"""
        dlg = RoundDialog(self, 470)
        dlg.setStyleSheet("QLabel{background:transparent;color:#dbe6ff;font-size:13px;}")
        v = QVBoxLayout(dlg)
        v.setContentsMargins(26, 24, 26, 22)
        v.setSpacing(14)

        head = QHBoxLayout()
        head.setSpacing(8)
        t = QLabel(f"「{name}」解决方案")
        t.setWordWrap(True)
        t.setStyleSheet("font-size:15px;font-weight:700;color:#ffffff;")
        head.addWidget(t, 1)
        x = FlatButton("✕")
        x.setObjectName("mini")
        x.setCursor(Qt.PointingHandCursor)
        x.clicked.connect(dlg.reject)
        head.addWidget(x)
        v.addLayout(head)

        body = QLabel(fix)
        body.setWordWrap(True)
        body.setTextInteractionFlags(Qt.TextBrowserInteraction)
        v.addWidget(body)

        ok = FlatButton("知道了")
        ok.setCursor(Qt.PointingHandCursor)
        ok.clicked.connect(dlg.accept)
        v.addWidget(ok)
        dlg.exec()

    def show_upload_ask(self, payload: dict) -> None:
        """界面线程：弹出接收确认对话框，结果写回 payload。"""
        accepted = self._upload_dialog(payload)
        payload["result"][0] = accepted
        payload["ev"].set()

    def _upload_dialog(self, p: dict) -> bool:
        """无边框深色确认卡片：与应用整体风格一致。"""
        dlg = RoundDialog(self, 400)
        dlg.setStyleSheet("QLabel{background:transparent;color:#dbe6ff;font-size:13px;}")
        v = QVBoxLayout(dlg)
        v.setContentsMargins(26, 24, 26, 22)
        v.setSpacing(12)

        # 标题行：左侧标题 + 右侧关闭
        head = QHBoxLayout()
        head.setSpacing(8)
        t = QLabel("文件接收请求")
        t.setStyleSheet("font-size:15px;font-weight:700;color:#ffffff;")
        head.addWidget(t)
        head.addStretch(1)
        x = FlatButton("✕")
        x.setObjectName("mini")
        x.setCursor(Qt.PointingHandCursor)
        x.setFixedSize(28, 28)
        x.clicked.connect(dlg.reject)
        head.addWidget(x)
        v.addLayout(head)

        # 主体信息：设备 + IP + 数量/大小
        ip = str(p["ip"]).replace("::ffff:", "")
        body = QLabel(
            f"是否接受 <b style=\"color:#ffffff\">{html.escape(str(p['device']))}</b>"
            f"<span style=\"color:#8b9ab8\">（{html.escape(ip)}）</span>向你发送的 "
            f"<b style=\"color:#ffffff\">{p['count']}</b> 个文件，共 "
            f"<b style=\"color:#54d6ff\">{self.fmt_size(float(p['total']))}</b>？")
        body.setWordWrap(True)
        body.setTextFormat(Qt.RichText)
        v.addWidget(body)
        note = QLabel("同意后文件将保存到设置里的「默认存储位置」")
        note.setStyleSheet("color:#63718f;font-size:11px;")
        v.addWidget(note)

        h = QHBoxLayout()
        h.setSpacing(10)
        h.addStretch(1)
        no = FlatButton("拒绝")
        no.setObjectName("ghost")
        no.setCursor(Qt.PointingHandCursor)
        yes = FlatButton("同意接收")
        yes.setObjectName("primary")
        yes.setCursor(Qt.PointingHandCursor)
        no.clicked.connect(dlg.reject)
        yes.clicked.connect(dlg.accept)
        h.addWidget(no)
        h.addWidget(yes)
        v.addLayout(h)
        # 180 秒无操作自动关闭（与服务端超时一致，避免对话框残留）
        QTimer.singleShot(180_000, dlg.reject)
        dlg.show()
        self.raise_()
        self.activateWindow()
        return dlg.exec() == QDialog.Accepted

    # ---------- 首次配对确认 ----------
    def on_pair_prompt(self, device: str, ip: str):
        """服务线程入口：发信号到界面线程弹窗，超时返回 None（区别于用户点拒绝）。"""
        payload = {"device": device, "ip": ip, "ev": threading.Event(), "result": [None]}
        self.pairAsk.emit(payload)
        if not payload["ev"].wait(90):
            srv.log("!! 配对确认超时（90 秒），本次配对未确认")
            return None
        return payload["result"][0]

    def show_pair_ask(self, payload: dict) -> None:
        accepted = self._pair_dialog(payload)
        payload["result"][0] = accepted      # True / False / None(超时)
        payload["ev"].set()

    def _pair_dialog(self, p: dict) -> bool:
        dlg = RoundDialog(self, 400)
        dlg.setStyleSheet("QLabel{background:transparent;color:#dbe6ff;font-size:13px;}")
        v = QVBoxLayout(dlg)
        v.setContentsMargins(26, 24, 26, 22)
        v.setSpacing(12)
        head = QHBoxLayout()
        head.setSpacing(8)
        t = QLabel("配对请求")
        t.setStyleSheet("font-size:15px;font-weight:700;color:#ffffff;")
        head.addWidget(t)
        head.addStretch(1)
        x = FlatButton("✕")
        x.setObjectName("mini")
        x.setCursor(Qt.PointingHandCursor)
        x.setFixedSize(28, 28)
        x.clicked.connect(dlg.reject)
        head.addWidget(x)
        v.addLayout(head)
        body = QLabel(
            f"新设备请求连接本电脑：<br>"
            f"<b style=\"color:#ffffff\">{html.escape(str(p['device']))}</b>"
            f"<span style=\"color:#8b9ab8\">（{html.escape(str(p['ip']))}）</span><br><br>"
            f"是否允许配对？<b style=\"color:#ffffff\">允许后该设备可以控制此电脑</b>的鼠标键盘、"
            f"查看屏幕并传输文件。")
        body.setWordWrap(True)
        body.setTextFormat(Qt.RichText)
        v.addWidget(body)
        note = QLabel("仅配对码正确且在此确认后才会放行；之后可在「总览」强制断开")
        note.setStyleSheet("color:#63718f;font-size:11px;")
        note.setWordWrap(True)
        v.addWidget(note)
        h = QHBoxLayout()
        h.setSpacing(10)
        h.addStretch(1)
        no = FlatButton("拒绝")
        no.setObjectName("ghost")
        no.setCursor(Qt.PointingHandCursor)
        yes = FlatButton("允许配对")
        yes.setObjectName("primary")
        yes.setCursor(Qt.PointingHandCursor)
        no.clicked.connect(dlg.reject)
        yes.clicked.connect(dlg.accept)
        h.addWidget(no)
        h.addWidget(yes)
        v.addLayout(h)
        timed_out = [False]

        def _on_timeout() -> None:
            timed_out[0] = True
            dlg.reject()

        QTimer.singleShot(90_000, _on_timeout)
        dlg.activateWindow()
        res = dlg.exec()
        if timed_out[0]:
            return None                     # 超时自动关闭，不等于用户拒绝
        return res == QDialog.Accepted

    def toggle_input(self, on: bool) -> None:
        self.api.set_enabled(on)
        self.refresh()

    def reset_pair(self) -> None:
        self.api.reset_pair()
        self.refresh()

    def firewall(self) -> None:
        self.api.firewall()

    def clear_logs(self) -> None:
        self.api.clear_logs()
        self.log_view.clear()
        self.last_logs = 0

    def clear_attempts(self) -> None:
        self.api.clear_attempts()
        self.refresh()

    def on_quality(self, value: int) -> None:
        self.quality_val.setText(str(value))
        self.api.set_quality(value)

    def on_scale(self, value: int) -> None:
        self.scale_val.setText(f"{value}%")
        self.api.set_max_scale(value / 100)

    def on_boot_autostart(self, on: bool) -> None:
        res = self.api.set_boot_autostart(on)
        if not res.get("ok"):
            Toast(self, res.get("message", "设置开机自启失败")).popup()
            self.boot_autostart_check.setChecked(not on)
            self.refresh()
            return
        Toast(self, "已开启开机自动启动" if on else "已关闭开机自动启动").popup()
        self.refresh()

    def open_mac_privacy(self) -> None:
        """打开 macOS「隐私与安全性」设置，集中授权辅助功能与屏幕录制。"""
        if not IS_MAC:
            return
        subprocess.Popen(
            ["open", "x-apple.systempreferences:com.apple.preference.security?Privacy"],
            shell=False)

    def refresh_mac_permissions(self) -> None:
        """刷新 macOS 权限状态提示（在后台抓屏避免阻塞 UI）。"""
        if not IS_MAC or not hasattr(self, "mac_perm_label"):
            return

        def _check() -> None:
            import input_ctl
            import screen
            acc = input_ctl.accessibility_trusted()
            scr = screen.screen_recording_granted()
            text = (f"辅助功能：{'已授权' if acc else '未授权'} · "
                    f"屏幕录制：{'已授权' if scr else '未授权'}")
            color = "#4ade80" if acc and scr else "#fbbf24"
            QTimer.singleShot(0, lambda: self._apply_mac_perm_label(text, color))

        threading.Thread(target=_check, daemon=True).start()

    def _apply_mac_perm_label(self, text: str, color: str) -> None:
        if hasattr(self, "mac_perm_label"):
            self.mac_perm_label.setText(text)
            self.mac_perm_label.setStyleSheet(f"color:{color};font-size:12px;")

    def open_save_dir(self) -> None:
        """点击存储路径：在资源管理器中打开对应目录（不存在则先创建）。"""
        path = str(self.api.config.get("save_dir") or "").strip()
        if not path:
            return
        try:
            Path(path).mkdir(parents=True, exist_ok=True)
            if IS_MAC:
                subprocess.Popen(["open", path], shell=False)
            else:
                os.startfile(path)  # noqa: S606 - Windows 资源管理器打开目录
        except Exception as exc:
            srv.log(f"!! 打开目录失败: {exc}")

    def change_save_dir(self) -> None:
        cur = str(self.api.config.get("save_dir") or "")
        chosen = QFileDialog.getExistingDirectory(self, "选择默认存储位置", cur or str(Path.home()))
        if not chosen:
            return
        self.api.set_save_dir(chosen)
        self.save_dir_label.setText(chosen)

    # ---------- 自定义打开程序 ----------
    @staticmethod
    def _wrap_name(fm: QFontMetrics, name: str, max_w: int, max_lines: int) -> list[str]:
        """按整词把名称折到 max_lines 行内；末行仍超宽才省略。"""
        words = name.split()
        if not words:
            return [""]
        lines: list[str] = []
        cur = ""
        for w in words:
            trial = (cur + " " + w).strip()
            if fm.horizontalAdvance(trial) <= max_w or not cur:
                cur = trial
            else:
                lines.append(cur)
                cur = w
        if cur:
            lines.append(cur)
        if len(lines) > max_lines:
            head = lines[:max_lines - 1]
            rest = " ".join(lines[max_lines - 1:])
            head.append(fm.elidedText(rest, Qt.ElideRight, max_w))
            lines = head
        return lines

    def refresh_custom_apps(self) -> None:
        """按当前配置重建自定义程序列表：固定宽度卡片 + 流式自动换行布局。"""
        lay = self.custom_apps_layout
        while lay.count():
            item = lay.takeAt(0)
            w = item.widget()
            if w:
                w.deleteLater()
        apps = self.api.config.get("custom_apps", [])
        if not apps:
            lay.addWidget(self.label("还没有自定义程序，点下方「添加程序」", "muted"))
            return
        icons = QFileIconProvider()
        fm = QFontMetrics(self.font())
        for app in apps:
            name = str(app.get("name", ""))
            path = str(app.get("path", ""))
            cell = QFrame()
            cell.setObjectName("appCell")
            cell.setToolTip(f"{name}\n{path}")
            cell.setCursor(Qt.PointingHandCursor)
            # 单行卡片：图标 + 名称一行，名称超宽显示省略号，整卡不超过最大宽度
            hl = QHBoxLayout(cell)
            hl.setContentsMargins(10, 7, 8, 7)
            hl.setSpacing(8)
            ic = QLabel()
            ic.setPixmap(icons.icon(QFileInfo(path)).pixmap(20, 20))
            ic.setFixedSize(20, 20)
            hl.addWidget(ic)
            max_text = 128  # 名称区最大宽度，超出省略
            shown = fm.elidedText(name, Qt.ElideRight, max_text)
            name_lab = QLabel(shown)
            name_lab.setObjectName("appCellName")
            name_lab.setFixedHeight(fm.lineSpacing() + 2)
            hl.addWidget(name_lab)
            hl.addStretch(1)
            del_btn = FlatButton("✕")
            del_btn.setObjectName("appDel")
            del_btn.setFixedSize(16, 16)
            del_btn.setCursor(Qt.PointingHandCursor)
            del_btn.setToolTip("移除 " + name)
            del_btn.clicked.connect(lambda _, n=name: self.remove_custom_app(n))
            hl.addWidget(del_btn, 0, Qt.AlignVCenter)
            # 卡片宽度按内容自适应，封顶：边距10+8 + 图标20 + 间距8 + 文字 + stretch4 + ✕16
            cell.setFixedWidth(min(10 + 20 + 8 + fm.horizontalAdvance(shown) + 4 + 16 + 8 + 8, 196))
            cell.setFixedHeight(fm.lineSpacing() + 16)
            lay.addWidget(cell)

    def add_custom_app(self) -> None:
        """弹窗列出已安装程序：已添加的回显勾选，可勾选新增 / 取消勾选移除。"""
        apps = list(self.api.config.get("custom_apps", []))
        dlg = AppPickerDialog(self, existing=apps)
        if dlg.exec() != QDialog.Accepted:
            return
        if dlg._browse_mode:
            # 手动选择：纯添加单个，不动其他
            if not dlg.picked:
                return
            name, path = dlg.picked[0]
            apps.append({"name": name.strip(), "path": path})
            self.api.set_custom_apps(apps)
            self.refresh_custom_apps()
            srv.log(f"手动添加自定义程序: {name} -> {path}")
            return

        # 纯新增：弹窗只返回新勾选的程序，绝不删除已有项（移除统一走卡片 ✕）
        old_paths = {str(a.get("path", "")).lower() for a in apps}
        final = list(apps)
        final_names = {str(a.get("name", "")) for a in final}
        added = 0
        for name, path in dlg.picked:
            name = str(name).strip()
            if not name:
                continue
            if path.lower() in old_paths:
                continue  # 已存在（按路径去重）
            if name in final_names:
                continue  # 同名跳过
            final.append({"name": name, "path": path})
            final_names.add(name)
            old_paths.add(path.lower())
            added += 1
        if added:
            self.api.set_custom_apps(final)
            self.refresh_custom_apps()
            srv.log(f"自定义程序新增: +{added}")

    def remove_custom_app(self, name: str) -> None:
        apps = [a for a in self.api.config.get("custom_apps", [])
                if str(a.get("name", "")) != name]
        self.api.set_custom_apps(apps)
        self.refresh_custom_apps()
        srv.log(f"移除自定义程序: {name}")

    def refresh(self) -> None:
        s = self.api.state()
        self.code_label.setText(s["code"])
        if not s["running"]:
            pill_name, pill_text = "pill", "● 服务未启动"
        elif s["enabled"]:
            pill_name, pill_text = "pillOn", "● 服务运行中"
        else:
            pill_name, pill_text = "pillOff", "● 输入已暂停"
        self.pill.setText(pill_text)
        self.pill.setObjectName(pill_name)
        self.repolish(self.pill)
        # hero 右上角圆球随服务状态变色：运行=青紫光，未启动=灰
        self.orb.setObjectName("orb" if s["running"] else "orbOff")
        self.repolish(self.orb)
        self.orb_inner.setStyleSheet(
            "border-radius:38px;border:1px solid rgba(124,108,255,180);"
            "background:qlineargradient(x1:0,y1:0,x2:1,y2:1,stop:0 #54d6ff,stop:1 #7c6cff);"
            if s["running"] else
            "border-radius:38px;border:1px solid rgba(120,134,163,140);"
            "background:qlineargradient(x1:0,y1:0,x2:1,y2:1,stop:0 #77839d,stop:1 #4c5877);")
        self.start_btn.setText("停止服务" if s["running"] else "启动服务")
        self.start_btn.setObjectName("danger" if s["running"] else "primary")
        self.repolish(self.start_btn)
        self.side_service.setText("运行中" if s["running"] else "未启动")
        self.side_service.setStyleSheet("color:#4ade80;font-weight:700;" if s["running"] else "color:#8b9ab8;")
        self.side_clients.setText(str(s["clients"]))
        # 设备上线提示：客户端数量增加时右下角弹提示
        if s["clients"] > self._last_clients and s["clients"] > 0:
            names = "、".join(d.get("model", "设备") for d in s["sessions"]) or "设备"
            Toast(self, f"✓ {names} 已连接").popup()
        self._last_clients = s["clients"]
        self.side_input.setText("允许" if s["enabled"] else "已停止")
        self.side_input.setStyleSheet("color:#4ade80;font-weight:700;" if s["enabled"] else "color:#fb7185;font-weight:700;")
        self.big_count.setText(str(s["clients"]))
        self.permission_state.setText("已允许" if s["enabled"] else "已暂停")
        self.permission_state.setObjectName("switchStateOn" if s["enabled"] else "switchStateOff")
        self.repolish(self.permission_state)
        self.permission_switch.setChecked(bool(s["enabled"]))
        if not self.port_edit.hasFocus():
            self.port_edit.setText(str(s["port"]))
        if s["running"]:
            self.port_err.hide()

        # 设置页状态同步（业务只监听 clicked，setChecked 仅驱动开关动画）
        self.discovery_check.setChecked(bool(s["discovery"]))
        self.autostart_check.setChecked(bool(s["autostart"]))
        self.boot_autostart_check.setChecked(bool(s.get("boot_autostart")))

        # 公网模式：显示通路检测卡片并自动检测（30 秒内不重复跑；
        # 但服务启停状态变化后必须立即重测，否则旧结果会和按钮状态打架）
        running_now = bool(s["running"])
        if s.get("conn_mode") == "wan":
            self.diag_card.show()
            if running_now != self._diag_last_running:
                self._diag_last = 0  # 状态变了：丢掉 30 秒节流，马上重测
            if not self._diag_busy and time.time() - self._diag_last > 30:
                self.start_diag()
        else:
            self.diag_card.hide()
        self._diag_last_running = running_now
        with QSignalBlocker(self.recv_combo):
            self.recv_combo.setCurrentIndex(0 if bool(s.get("upload_confirm", True)) else 1)
        with QSignalBlocker(self.quality_slider):
            self.quality_slider.setValue(int(s["quality"]))
        with QSignalBlocker(self.scale_slider):
            self.scale_slider.setValue(round(float(s["max_scale"]) * 100))
        self.quality_val.setText(str(int(s["quality"])))
        self.scale_val.setText(f"{round(float(s['max_scale']) * 100)}%")

        # 在线设备列表：只在设备信息变化时重建，避免打断点击
        self.attempts_label.setText(f"配对失败 {s['attempts']} 次")
        sig = json.dumps(s["sessions"], sort_keys=True, ensure_ascii=False)
        if sig != self.dev_sig:
            self.dev_sig = sig
            while self.dev_layout.count():
                item = self.dev_layout.takeAt(0)
                if item.widget():
                    item.widget().deleteLater()
            if not s["sessions"]:
                self.dev_layout.addWidget(self.label("暂无设备连接。手机打开 App 连接后会出现在这里。", "emptyHint"))
            else:
                for dev in s["sessions"]:
                    row = QFrame()
                    row.setObjectName("devRow")
                    rh = QHBoxLayout(row)
                    rh.setContentsMargins(14, 10, 14, 10)
                    rh.setSpacing(10)
                    left = QWidget()
                    lv = QVBoxLayout(left)
                    lv.setContentsMargins(0, 0, 0, 0)
                    lv.setSpacing(3)
                    lv.addWidget(self.label(dev.get("model") or "未知设备", "devName"))
                    lv.addWidget(self.label(
                        f"{dev['ip']} · 连接于 {dev['since']} · 活动 {dev['last']}", "devMeta"))
                    rh.addWidget(left, 1)
                    kick = FlatButton("断开")
                    kick.setObjectName("danger")
                    kick.setCursor(Qt.PointingHandCursor)
                    sid = dev["id"]
                    kick.clicked.connect(lambda checked=False, i=sid: (self.api.kick(i), self.refresh()))
                    rh.addWidget(kick)
                    self.dev_layout.addWidget(row)

        # 地址列表（按连接模式过滤）
        while self.addr_layout.count():
            item = self.addr_layout.takeAt(0)
            if item.widget():
                item.widget().deleteLater()
        wan = self.api.config.get("conn_mode") == "wan"
        want_tag = "公网IPv6" if wan else "局域网"
        addrs = [a for a in s["addresses"] if a.get("tag") == want_tag]
        if not s["running"]:
            lab = self.label("服务启动后显示访问地址", "muted")
            self.addr_layout.addWidget(lab)
        elif not addrs:
            lab = self.label(
                "未检测到公网 IPv6 地址（宽带或光猫可能不支持），\n可切回「局域网」模式使用"
                if wan else "未检测到局域网地址，请检查网络连接", "muted")
            self.addr_layout.addWidget(lab)
        else:
            urls = [a["url"] for a in addrs]
            sel = getattr(self, "qr_url", None)
            if sel not in urls:  # 首次或地址列表变化时回落到第一条
                sel = urls[0]
                self.qr_url = sel
            for addr in addrs:
                row = QWidget()
                row.setCursor(Qt.PointingHandCursor)
                h = QHBoxLayout(row)
                h.setContentsMargins(0, 0, 0, 0)
                h.setSpacing(8)
                tag_text = "公网" if addr.get("tag") == "公网IPv6" else "局域网"
                tag = self.label(tag_text, "addrTag")
                h.addWidget(tag)
                lab = self.label(addr["url"], "address")
                lab.setProperty("sel", "true" if addr["url"] == sel else "false")
                h.addWidget(lab, 1)
                b = FlatButton("复制")
                b.setObjectName("mini")
                b.setCursor(Qt.PointingHandCursor)
                b.clicked.connect(lambda checked=False, a=addr["url"], bb=b: self.copy_text(bb, a, "复制"))
                h.addWidget(b)
                url = addr["url"]
                row.mousePressEvent = lambda event, u=url: self._select_addr(u)
                self.addr_layout.addWidget(row)

        # 连接二维码（默认第一条，点击某条地址后跟随切换）
        if addrs:
            self.qr_label.setPixmap(self._qr_pixmap(self.qr_url))
            self.qr_label.show()
            self.qr_hint.show()
        else:
            # 服务未启动时显示占位图；已启动但无可用地址则留空
            if not s["running"]:
                self.qr_label.setPixmap(self._qr_offline_pixmap())
                self.qr_label.show()
            else:
                self.qr_label.hide()
            self.qr_hint.hide()

        logs = s["logs"]
        if len(logs) < self.last_logs:
            self.last_logs = 0
            self.log_view.clear()
        for line in logs[self.last_logs:]:
            color = "#fb7185" if ("!!" in line or "失败" in line or "错误" in line) else (
                "#4ade80" if ("已连接" in line or "启动" in line or "恢复" in line) else (
                    "#54d6ff" if "界面" in line else "#a9bbda"))
            self.log_view.appendHtml(f'<span style="color:{color}">{html.escape(line)}</span>')
        self.last_logs = len(logs)


_INSTANCE_LOCK_FH = None  # macOS flock 句柄，需伴随进程存活


def _acquire_single_instance(wake: bool = True) -> bool:
    """Windows 命名互斥体 / macOS 文件锁防重复启动；已有实例时唤起其窗口并返回 False。"""
    if IS_MAC:
        global _INSTANCE_LOCK_FH
        import fcntl
        lock_path = Path.home() / ".pocketdesk" / "single_instance.lock"
        lock_path.parent.mkdir(parents=True, exist_ok=True)
        fh = open(lock_path, "w")
        try:
            fcntl.flock(fh, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            fh.close()
            if wake:
                try:
                    sock = QLocalSocket()
                    sock.connectToServer("PocketDesk_SingleInstance")
                    if sock.waitForConnected(500):
                        sock.writeData(b"wake")
                        sock.waitForBytesWritten(500)
                    sock.disconnectFromServer()
                except Exception:
                    pass
            return False
        _INSTANCE_LOCK_FH = fh
        return True
    if sys.platform != "win32":
        return True
    import ctypes
    kernel32 = ctypes.windll.kernel32
    handle = kernel32.CreateMutexW(None, False, "PocketDesk_SingleInstance_Mutex")
    if kernel32.GetLastError() != 183:  # ERROR_ALREADY_EXISTS
        return True
    # 拿到的其实是"已存在互斥体"的句柄，必须关掉：否则旧进程退出后互斥体仍被本进程
    # 维系，重试时一直报已存在（升级重启等待会死循环）。
    if handle:
        kernel32.CloseHandle(handle)
    if not wake:
        return False
    user32 = ctypes.windll.user32
    hwnd = user32.FindWindowW(None, "PocketDesk · 掌中桌面")
    if hwnd:
        if user32.IsIconic(hwnd):
            user32.ShowWindow(hwnd, 9)  # SW_RESTORE
        user32.SetForegroundWindow(hwnd)
    return False


def _wait_single_instance(after_update: bool) -> bool:
    """升级后重启时旧进程可能还没退干净：最多等 15 秒再放弃。"""
    deadline = time.time() + 15
    while True:
        if _acquire_single_instance(wake=not after_update):
            return True
        if not after_update or time.time() > deadline:
            return False
        time.sleep(0.3)


def main() -> None:
    after_update = "--after-update" in sys.argv
    boot = "--boot" in sys.argv  # 由开机自启项拉起：窗口最小化，服务照常自动开启
    if not _wait_single_instance(after_update):
        if after_update:
            # 升级重启是脱离终端拉起的，静默 return 等于「升级完窗口凭空消失」。
            # 旧进程可能还卡在关闭某个传输/杀软扫描里，明确告诉用户怎么办。
            app = QApplication(sys.argv)
            QMessageBox.warning(
                None, "PocketDesk",
                "旧版本还没有完全退出（可能有正在进行的传输）。\n"
                "请等十几秒后重新打开 PocketDesk；若一直打不开，"
                + ("在「活动监视器」里结束 PocketDesk 进程再启动。" if IS_MAC
                 else "在任务管理器里结束 PocketDesk 进程再启动。"))
            return
        srv.log("已有 PocketDesk 在运行，本窗口已唤起原窗口")
        return
    _cleanup_update_leftovers()
    if after_update:
        _ulog(f"updated build started v{srv.APP_VERSION} pid={os.getpid()}")
    api = Api()
    if IS_WIN:
        # 源码运行（python pc_app.py）时 Windows 任务栏会沿用 python.exe / .py 的图标；
        # 先设显式 AppUserModelID，再给 QApplication 设图标，任务栏才会显示 PocketDesk 图标
        try:
            ctypes.windll.shell32.SetCurrentProcessExplicitAppUserModelID("PocketDesk.Desktop")
        except Exception:
            pass
    app = QApplication(sys.argv)
    app.setWindowIcon(QIcon(str(app_icon_path())))
    app.setFont(QFont("PingFang SC" if IS_MAC else "Microsoft YaHei UI", 10))
    win = MainWindow(api)
    if boot:
        win.showMinimized()
    else:
        win.show()
    if boot or "--autostart" in sys.argv or api.config["autostart"]:
        # 升级重启时旧进程刚交还端口，等得久一点（8 秒）再判定「被占用」
        result = api.start(int(api.config["port"]), wait=8.0 if after_update else 1.6,
                           auto=bool(api.config.get("port_auto")))
        if result.get("ok") and result.get("moved_from"):
            # 端口是自动选的，被占就悄悄让开，说明一句免得用户看到端口变了发懵
            Toast(win, f"端口 {result['moved_from']} 被占用，已自动改用 {result['port']}").popup()
        if not result.get("ok"):
            srv.log("自动启动失败: " + str(result.get("message")))
            # 自动启动也会失败（典型是上次没退干净、端口被占），同样给出一键引导
            if result.get("alt"):
                win.show_port_error(int(result.get("port", api.config["port"])), int(result["alt"]))
        win.refresh()
    sys.exit(app.exec())


if __name__ == "__main__":
    main()
