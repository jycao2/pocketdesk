"""跨平台输入控制：Windows 用 user32 SendInput，macOS 用 Quartz CGEvent，均零第三方依赖。"""
from __future__ import annotations

import ctypes
import os
import subprocess
import sys
import time
from ctypes import wintypes

IS_WINDOWS = os.name == "nt"
IS_MAC = sys.platform == "darwin"

# ---------- Windows 常量 ----------
MOUSEEVENTF_MOVE = 0x0001
MOUSEEVENTF_LEFTDOWN = 0x0002
MOUSEEVENTF_LEFTUP = 0x0004
MOUSEEVENTF_RIGHTDOWN = 0x0008
MOUSEEVENTF_RIGHTUP = 0x0010
MOUSEEVENTF_MIDDLEDOWN = 0x0020
MOUSEEVENTF_MIDDLEUP = 0x0040
MOUSEEVENTF_WHEEL = 0x0800
MOUSEEVENTF_ABSOLUTE = 0x8000
MOUSEEVENTF_VIRTUALDESK = 0x4000

KEYEVENTF_EXTENDEDKEY = 0x0001
KEYEVENTF_KEYUP = 0x0002
KEYEVENTF_UNICODE = 0x0004

VK = {
    "BACK": 0x08, "TAB": 0x09, "ENTER": 0x0D, "RETURN": 0x0D,
    "SHIFT": 0x10, "CTRL": 0x11, "CONTROL": 0x11, "ALT": 0x12,
    "PAUSE": 0x13, "CAPS": 0x14, "ESC": 0x1B, "ESCAPE": 0x1B,
    "SPACE": 0x20, "PGUP": 0x21, "PGDN": 0x22, "END": 0x23,
    "HOME": 0x24, "LEFT": 0x25, "UP": 0x26, "RIGHT": 0x27,
    "DOWN": 0x28, "PRINTSCREEN": 0x2C, "INSERT": 0x2D, "DELETE": 0x2E,
    "WIN": 0x5B, "WINDOWS": 0x5B, "MENU": 0x5D,
    "VOLMUTE": 0xAD, "VOLDOWN": 0xAE, "VOLUP": 0xAF,
    "MEDIANEXT": 0xB0, "MEDIAPREV": 0xB1, "MEDIASTOP": 0xB2,
    "PLAYPAUSE": 0xB3,
}
for _i in range(10):
    VK[str(_i)] = 0x30 + _i
for _i in range(26):
    VK[chr(ord("A") + _i)] = 0x41 + _i
for _i in range(1, 25):
    VK[f"F{_i}"] = 0x6F + _i

EXTENDED_KEYS = {
    0x21, 0x22, 0x23, 0x24, 0x25, 0x26, 0x27, 0x28, 0x2D, 0x2E,
    0x5B, 0x5D, 0xAD, 0xAE, 0xAF, 0xB0, 0xB1, 0xB2, 0xB3,
} | set(range(0x70, 0x88))

ULONG_PTR = ctypes.c_ulonglong if ctypes.sizeof(ctypes.c_void_p) == 8 else ctypes.c_ulong

if IS_WINDOWS:
    class MOUSEINPUT(ctypes.Structure):
        _fields_ = [
            ("dx", wintypes.LONG), ("dy", wintypes.LONG),
            ("mouseData", wintypes.DWORD), ("dwFlags", wintypes.DWORD),
            ("time", wintypes.DWORD), ("dwExtraInfo", ULONG_PTR),
        ]

    class KEYBDINPUT(ctypes.Structure):
        _fields_ = [
            ("wVk", wintypes.WORD), ("wScan", wintypes.WORD),
            ("dwFlags", wintypes.DWORD), ("time", wintypes.DWORD),
            ("dwExtraInfo", ULONG_PTR),
        ]

    class HARDWAREINPUT(ctypes.Structure):
        _fields_ = [
            ("uMsg", wintypes.DWORD), ("wParamL", wintypes.WORD),
            ("wParamH", wintypes.WORD),
        ]

    class _INPUTUNION(ctypes.Union):
        _fields_ = [
            ("mi", MOUSEINPUT), ("ki", KEYBDINPUT), ("hi", HARDWAREINPUT),
        ]

    class INPUT(ctypes.Structure):
        _fields_ = [("type", wintypes.DWORD), ("u", _INPUTUNION)]

    _user32 = ctypes.WinDLL("user32", use_last_error=True)
    _user32.SendInput.argtypes = [wintypes.UINT, ctypes.c_void_p, ctypes.c_int]
    _user32.SendInput.restype = wintypes.UINT
elif IS_MAC:
    # ---------- macOS Quartz CGEvent ----------
    # 只加载系统 framework，不依赖 pyobjc；PyInstaller 打包无需额外 wheel。
    class CGPoint(ctypes.Structure):
        _fields_ = [("x", ctypes.c_double), ("y", ctypes.c_double)]

    class CGSize(ctypes.Structure):
        _fields_ = [("width", ctypes.c_double), ("height", ctypes.c_double)]

    class CGRect(ctypes.Structure):
        _fields_ = [("origin", CGPoint), ("size", CGSize)]

    _app_services = ctypes.CDLL(
        "/System/Library/Frameworks/ApplicationServices.framework/ApplicationServices")
    _core_foundation = ctypes.CDLL(
        "/System/Library/Frameworks/CoreFoundation.framework/CoreFoundation")

    _app_services.CGEventCreate.argtypes = [ctypes.c_void_p]
    _app_services.CGEventCreate.restype = ctypes.c_void_p
    _app_services.CGEventCreateMouseEvent.argtypes = [
        ctypes.c_void_p, ctypes.c_uint32, CGPoint, ctypes.c_uint32]
    _app_services.CGEventCreateMouseEvent.restype = ctypes.c_void_p
    _app_services.CGEventCreateScrollWheelEvent.argtypes = [
        ctypes.c_void_p, ctypes.c_uint32, ctypes.c_uint32, ctypes.c_int32]
    _app_services.CGEventCreateScrollWheelEvent.restype = ctypes.c_void_p
    _app_services.CGEventCreateKeyboardEvent.argtypes = [
        ctypes.c_void_p, ctypes.c_uint16, ctypes.c_bool]
    _app_services.CGEventCreateKeyboardEvent.restype = ctypes.c_void_p
    _app_services.CGEventKeyboardSetUnicodeString.argtypes = [
        ctypes.c_void_p, ctypes.c_uint32, ctypes.c_void_p]
    _app_services.CGEventKeyboardSetUnicodeString.restype = None
    _app_services.CGEventSetLocation.argtypes = [ctypes.c_void_p, CGPoint]
    _app_services.CGEventSetLocation.restype = None
    _app_services.CGEventGetLocation.argtypes = [ctypes.c_void_p]
    _app_services.CGEventGetLocation.restype = CGPoint
    _app_services.CGEventPost.argtypes = [ctypes.c_uint32, ctypes.c_void_p]
    _app_services.CGEventPost.restype = None
    _app_services.CGMainDisplayID.argtypes = []
    _app_services.CGMainDisplayID.restype = ctypes.c_uint32
    _app_services.CGGetActiveDisplayList.argtypes = [
        ctypes.c_uint32, ctypes.c_void_p, ctypes.c_void_p]
    _app_services.CGGetActiveDisplayList.restype = ctypes.c_int32
    _app_services.CGDisplayBounds.argtypes = [ctypes.c_uint32]
    _app_services.CGDisplayBounds.restype = CGRect
    _core_foundation.CFRelease.argtypes = [ctypes.c_void_p]
    _core_foundation.CFRelease.restype = None
    try:
        _app_services.AXIsProcessTrusted.argtypes = []
        _app_services.AXIsProcessTrusted.restype = ctypes.c_bool
    except AttributeError:
        _app_services.AXIsProcessTrusted = None

    # CGEvent 常量
    _K_CGHID_EVENT_TAP = 0
    _K_CGEVENT_MOUSE_MOVED = 5
    _K_CGEVENT_LEFT_MOUSE_DOWN = 1
    _K_CGEVENT_LEFT_MOUSE_UP = 2
    _K_CGEVENT_RIGHT_MOUSE_DOWN = 3
    _K_CGEVENT_RIGHT_MOUSE_UP = 4
    _K_CGEVENT_OTHER_MOUSE_DOWN = 8
    _K_CGEVENT_OTHER_MOUSE_UP = 9
    _K_CGSCROLL_EVENT_UNIT_LINE = 1
    _MAC_LAST_PT = None  # 最近一次 move_abs 的点坐标，供按键/点击兜底
    _MAC_MOUSE_BUTTON = {"left": 0, "right": 1, "middle": 2}
    _MAC_BUTTON_EVENTS = {
        "left": (_K_CGEVENT_LEFT_MOUSE_DOWN, _K_CGEVENT_LEFT_MOUSE_UP),
        "right": (_K_CGEVENT_RIGHT_MOUSE_DOWN, _K_CGEVENT_RIGHT_MOUSE_UP),
        "middle": (_K_CGEVENT_OTHER_MOUSE_DOWN, _K_CGEVENT_OTHER_MOUSE_UP),
    }
    # macOS 虚拟键码（与键盘布局无关的物理位置码）
    MAC_VK = {
        "BACK": 51, "DELETE": 117, "TAB": 48, "ENTER": 36, "RETURN": 36,
        "SHIFT": 56, "CTRL": 59, "CONTROL": 59, "ALT": 58, "OPTION": 58,
        "CMD": 55, "COMMAND": 55, "WIN": 55, "WINDOWS": 55, "MENU": 55,
        "PAUSE": 113, "CAPS": 57, "ESC": 53, "ESCAPE": 53, "SPACE": 49,
        "PGUP": 116, "PGDN": 121, "END": 119, "HOME": 115,
        "LEFT": 123, "UP": 126, "RIGHT": 124, "DOWN": 125,
        "F1": 122, "F2": 120, "F3": 99, "F4": 118, "F5": 96, "F6": 97,
        "F7": 98, "F8": 100, "F9": 101, "F10": 109, "F11": 103, "F12": 111,
        "PRINTSCREEN": 115,  # macOS 无独立 PrintScreen，映射到 Home/前置功能键
    }
    for _i, _code in enumerate([29, 18, 19, 20, 21, 23, 22, 26, 28, 25]):
        MAC_VK[str(_i)] = _code
    for _i, _code in enumerate(
            [0, 1, 2, 3, 5, 4, 34, 38, 40, 37, 46, 42, 45, 31, 35, 12,
             15, 13, 16, 14, 17, 32, 9, 7, 24, 6]):
        MAC_VK[chr(ord("A") + _i)] = _code

    # 音量/媒体/锁屏等没有标准 CGEvent 虚拟键码，用 AppleScript 执行
    _MAC_APPLESCRIPT = {
        "VOLMUTE": 'set volume output muted true',
        "VOLUP": 'set volume output volume ((output volume of (get volume settings)) + 10)',
        "VOLDOWN": 'set volume output volume ((output volume of (get volume settings)) - 10)',
        "PLAYPAUSE": 'tell application "Music" to playpause',
        "MEDIANEXT": 'tell application "Music" to next track',
        "MEDIAPREV": 'tell application "Music" to previous track',
        "MEDIASTOP": 'tell application "Music" to stop',
    }
else:  # 便于在其它平台上做 dry-run 测试
    INPUT = object
    _user32 = None


def accessibility_trusted() -> bool:
    """macOS：是否已授予「辅助功能」权限（输入注入必需）；其它平台恒为 True。"""
    if IS_MAC:
        try:
            return bool(_app_services.AXIsProcessTrusted()) if _app_services.AXIsProcessTrusted else True
        except Exception:
            return False
    return True


def _osascript(script: str) -> None:
    try:
        subprocess.Popen(
            ["osascript", "-e", script], shell=False,
            stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
            start_new_session=True)
    except Exception:
        pass


def enable_dpi_awareness() -> None:
    """让截图与鼠标坐标保持 1:1，避免高 DPI 缩放下点击错位。"""
    if IS_WINDOWS:
        try:
            ctypes.windll.shcore.SetProcessDpiAwareness(2)  # PER_MONITOR_AWARE_V2
        except Exception:
            try:
                _user32.SetProcessDPIAware()
            except Exception:
                pass
    # macOS：截图像素在 screen.py 里按 Retina 缩放回「点」坐标，与 CGEvent 1:1 对应


def screen_size() -> tuple[int, int]:
    """返回虚拟桌面（多显示器合并）的尺寸。"""
    _, _, w, h = _screen_geometry()
    return w, h


def _screen_geometry() -> tuple[int, int, int, int]:
    """返回虚拟桌面（多显示器合并）的尺寸，单位是「点」而非 Retina 像素。"""
    if IS_WINDOWS:
        x = _user32.GetSystemMetrics(76)
        y = _user32.GetSystemMetrics(77)
        w = _user32.GetSystemMetrics(78) or _user32.GetSystemMetrics(0) or 1920
        h = _user32.GetSystemMetrics(79) or _user32.GetSystemMetrics(1) or 1080
        return x, y, w, h
    if IS_MAC:
        ids = (ctypes.c_uint32 * 16)()
        count = ctypes.c_uint32(0)
        if _app_services.CGGetActiveDisplayList(16, ids, ctypes.byref(count)) != 0 or not count.value:
            return 0, 0, 1920, 1080
        rects = [_app_services.CGDisplayBounds(ids[i]) for i in range(count.value)]
        x0 = min(int(r.origin.x) for r in rects)
        y0 = min(int(r.origin.y) for r in rects)
        x1 = max(int(r.origin.x + r.size.width) for r in rects)
        y1 = max(int(r.origin.y + r.size.height) for r in rects)
        return x0, y0, max(1, x1 - x0), max(1, y1 - y0)
    return 0, 0, 1920, 1080


_LAST_SEND_ERR = 0


def last_send_error() -> int:
    """最近一次 Windows SendInput 失败时的 GetLastError（0 表示成功）；供服务端打诊断日志。"""
    return _LAST_SEND_ERR


def reset_send_error() -> None:
    global _LAST_SEND_ERR
    _LAST_SEND_ERR = 0


def _send(*inputs: INPUT) -> int:
    global _LAST_SEND_ERR
    if IS_WINDOWS:
        arr = (INPUT * len(inputs))(*inputs)
        ctypes.set_last_error(0)
        sent = _user32.SendInput(len(inputs), arr, ctypes.sizeof(INPUT))
        _LAST_SEND_ERR = 0 if sent == len(inputs) else ctypes.get_last_error()
        return sent
    return len(inputs)  # macOS 走下方的 _mac_* 专用路径


def _mouse(flags: int, dx: int = 0, dy: int = 0, data: int = 0) -> INPUT:
    return INPUT(type=0, u=_INPUTUNION(mi=MOUSEINPUT(
        dx=int(dx), dy=int(dy), mouseData=data,
        dwFlags=flags, time=0, dwExtraInfo=0,
    )))


def _key(vk: int, up: bool = False, unicode_char: str | None = None) -> INPUT:
    if unicode_char is not None:
        return INPUT(type=1, u=_INPUTUNION(ki=KEYBDINPUT(
            wVk=0, wScan=ord(unicode_char),
            dwFlags=KEYEVENTF_UNICODE | (KEYEVENTF_KEYUP if up else 0),
            time=0, dwExtraInfo=0,
        )))
    flags = (KEYEVENTF_EXTENDEDKEY if vk in EXTENDED_KEYS else 0) | (
        KEYEVENTF_KEYUP if up else 0)
    return INPUT(type=1, u=_INPUTUNION(ki=KEYBDINPUT(
        wVk=vk, wScan=0, dwFlags=flags, time=0, dwExtraInfo=0,
    )))


# ---------- macOS CGEvent 辅助 ----------
def _mac_post(event: int) -> None:
    if event:
        _app_services.CGEventPost(_K_CGHID_EVENT_TAP, event)
        _core_foundation.CFRelease(event)


def _mac_point(nx: float, ny: float) -> CGPoint:
    x0, y0, w, h = _screen_geometry()
    return CGPoint(x0 + max(0.0, min(1.0, nx)) * w,
                   y0 + max(0.0, min(1.0, ny)) * h)


def _mac_current_point() -> CGPoint:
    ev = _app_services.CGEventCreate(None)
    if not ev:
        return CGPoint(0, 0)
    try:
        return _app_services.CGEventGetLocation(ev)
    finally:
        _core_foundation.CFRelease(ev)


def _mac_click_point() -> CGPoint:
    """点击位置：优先当前光标；CGEventCreate(None) 返回 (0,0) 时回退最近一次 move_abs 坐标。"""
    pt = _mac_current_point()
    if (pt.x or pt.y) or _MAC_LAST_PT is None:
        return pt
    return _MAC_LAST_PT


def _mac_unicode_event(ch: str, up: bool) -> int:
    """用 CGEventKeyboardSetUnicodeString 发任意字符（中文/emoji 均可）。"""
    ev = _app_services.CGEventCreateKeyboardEvent(None, 0, up)
    if not ev:
        return 0
    units = [ord(c) for c in ch]
    if len(units) > 2:  # UTF-16 代理对最多 2 个 code unit
        units = units[:2]
    buf = (ctypes.c_uint16 * len(units))(*units)
    _app_services.CGEventKeyboardSetUnicodeString(ev, len(units), buf)
    return ev


# ---------- 对外动作 ----------

def move(dx: int, dy: int) -> None:
    if IS_MAC:
        global _MAC_LAST_PT
        cur = _mac_current_point()
        pt = CGPoint(cur.x + dx, cur.y + dy)
        _MAC_LAST_PT = pt
        ev = _app_services.CGEventCreateMouseEvent(
            None, _K_CGEVENT_MOUSE_MOVED, pt, 0)
        _mac_post(ev)
        return
    _send(_mouse(MOUSEEVENTF_MOVE, dx, dy))


def move_abs(nx: float, ny: float) -> None:
    """nx / ny 为 0~1 的归一化坐标，映射到整个虚拟桌面。"""
    if IS_MAC:
        global _MAC_LAST_PT
        pt = _mac_point(nx, ny)
        _MAC_LAST_PT = pt
        ev = _app_services.CGEventCreateMouseEvent(
            None, _K_CGEVENT_MOUSE_MOVED, pt, 0)
        _mac_post(ev)
        return
    x0, y0, w, h = _screen_geometry()
    px = x0 + max(0.0, min(1.0, nx)) * w
    py = y0 + max(0.0, min(1.0, ny)) * h
    _send(_mouse(MOUSEEVENTF_MOVE | MOUSEEVENTF_ABSOLUTE | MOUSEEVENTF_VIRTUALDESK,
                 round(px * 65535 / max(w - 1, 1)),
                 round(py * 65535 / max(h - 1, 1))))


_BUTTON_FLAGS = {
    "left": (MOUSEEVENTF_LEFTDOWN, MOUSEEVENTF_LEFTUP),
    "right": (MOUSEEVENTF_RIGHTDOWN, MOUSEEVENTF_RIGHTUP),
    "middle": (MOUSEEVENTF_MIDDLEDOWN, MOUSEEVENTF_MIDDLEUP),
}


def button_down(button: str = "left") -> None:
    if IS_MAC:
        down, _ = _MAC_BUTTON_EVENTS.get(button, _MAC_BUTTON_EVENTS["left"])
        ev = _app_services.CGEventCreateMouseEvent(
            None, down, _mac_click_point(), _MAC_MOUSE_BUTTON.get(button, 0))
        _mac_post(ev)
        return
    flags = _BUTTON_FLAGS.get(button, _BUTTON_FLAGS["left"])[0]
    _send(_mouse(flags))


def button_up(button: str = "left") -> None:
    if IS_MAC:
        _, up = _MAC_BUTTON_EVENTS.get(button, _MAC_BUTTON_EVENTS["left"])
        ev = _app_services.CGEventCreateMouseEvent(
            None, up, _mac_click_point(), _MAC_MOUSE_BUTTON.get(button, 0))
        _mac_post(ev)
        return
    flags = _BUTTON_FLAGS.get(button, _BUTTON_FLAGS["left"])[1]
    _send(_mouse(flags))


def click(button: str = "left", count: int = 1) -> None:
    for _ in range(max(1, min(int(count), 3))):
        button_down(button)
        button_up(button)
        time.sleep(0.06)


def scroll(delta: int) -> None:
    # 正数向上、负数向下；手机端已按习惯转换方向
    if IS_MAC:
        ev = _app_services.CGEventCreateScrollWheelEvent(
            None, _K_CGSCROLL_EVENT_UNIT_LINE, 1, int(delta))
        _mac_post(ev)
        return
    _send(_mouse(MOUSEEVENTF_WHEEL, data=int(delta) & 0xFFFFFFFF))


def key_down(name: str) -> None:
    if IS_MAC:
        vk = _resolve_mac_vk(name)
        if vk is not None:
            _mac_post(_app_services.CGEventCreateKeyboardEvent(None, vk, True))
        return
    _send(_key(_resolve_vk(name)))


def key_up(name: str) -> None:
    if IS_MAC:
        vk = _resolve_mac_vk(name)
        if vk is not None:
            _mac_post(_app_services.CGEventCreateKeyboardEvent(None, vk, False))
        return
    _send(_key(_resolve_vk(name), up=True))


def _resolve_vk(name: str) -> int:
    key = str(name).strip().upper()
    if key in VK:
        return VK[key]
    if len(key) == 1:
        return ord(key)
    return 0


def _resolve_mac_vk(name: str) -> int | None:
    key = str(name).strip().upper()
    if key in MAC_VK:
        return MAC_VK[key]
    if len(key) == 1 and key.isascii() and key.isalnum():
        return MAC_VK.get(key)
    return None


def tap_key(name: str) -> None:
    if IS_MAC:
        key = str(name).strip().upper()
        if key in _MAC_APPLESCRIPT:
            _osascript(_MAC_APPLESCRIPT[key])
            return
        vk = _resolve_mac_vk(key)
        if vk is not None:
            _mac_post(_app_services.CGEventCreateKeyboardEvent(None, vk, True))
            _mac_post(_app_services.CGEventCreateKeyboardEvent(None, vk, False))
        return
    vk = _resolve_vk(name)
    if not vk:
        return
    _send(_key(vk), _key(vk, up=True))


def combo(names: list[str]) -> None:
    if IS_MAC:
        keys = [_resolve_mac_vk(n) for n in names]
        keys = [k for k in keys if k is not None]
        for k in keys:
            _mac_post(_app_services.CGEventCreateKeyboardEvent(None, k, True))
        for k in reversed(keys):
            _mac_post(_app_services.CGEventCreateKeyboardEvent(None, k, False))
        return
    keys = [_resolve_vk(n) for n in names]
    keys = [k for k in keys if k]
    if not keys:
        return
    for k in keys:
        _send(_key(k))
    for k in reversed(keys):
        _send(_key(k, up=True))


def type_text(text: str) -> None:
    """用 Unicode 输入，支持中文 / emoji / 任意 IME 已提交文本。"""
    if IS_MAC:
        for ch in str(text):
            if ch == "\n":
                tap_key("ENTER")
                continue
            if ch == "\t":
                tap_key("TAB")
                continue
            _mac_post(_mac_unicode_event(ch, False))
            _mac_post(_mac_unicode_event(ch, True))
            time.sleep(0.012)
        return
    for ch in str(text):
        if ch == "\n":
            tap_key("ENTER")
            continue
        if ch == "\t":
            tap_key("TAB")
            continue
        code = ord(ch)
        if code > 0xFFFF:  # UTF-16 代理对
            code -= 0x10000
            units = [chr(0xD800 + (code >> 10)), chr(0xDC00 + (code & 0x3FF))]
        else:
            units = [ch]
        for unit in units:
            _send(_key(0, unicode_char=unit), _key(0, up=True, unicode_char=unit))
        time.sleep(0.012)
