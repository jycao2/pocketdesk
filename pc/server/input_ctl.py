"""Windows 输入控制：纯 ctypes + user32 SendInput，零第三方依赖。"""
from __future__ import annotations

import ctypes
import os
import time
from ctypes import wintypes

IS_WINDOWS = os.name == "nt"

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
else:  # 便于在非 Windows 上做 dry-run 测试
    INPUT = object
    _user32 = None


def enable_dpi_awareness() -> None:
    """让截图与鼠标坐标保持 1:1，避免高 DPI 缩放下点击错位。"""
    if not IS_WINDOWS:
        return
    try:
        ctypes.windll.shcore.SetProcessDpiAwareness(2)  # PER_MONITOR_AWARE_V2
    except Exception:
        try:
            _user32.SetProcessDPIAware()
        except Exception:
            pass


def screen_size() -> tuple[int, int]:
    """返回虚拟桌面（多显示器合并）的尺寸。"""
    _, _, w, h = _screen_geometry()
    return w, h


def _screen_geometry() -> tuple[int, int, int, int]:
    if not IS_WINDOWS:
        return 0, 0, 1920, 1080
    x = _user32.GetSystemMetrics(76)
    y = _user32.GetSystemMetrics(77)
    w = _user32.GetSystemMetrics(78) or _user32.GetSystemMetrics(0)
    h = _user32.GetSystemMetrics(79) or _user32.GetSystemMetrics(1)
    return x, y, w, h


def _send(*inputs: INPUT) -> int:
    if not IS_WINDOWS:
        return len(inputs)
    arr = (INPUT * len(inputs))(*inputs)
    return _user32.SendInput(len(inputs), arr, ctypes.sizeof(INPUT))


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


# ---------- 对外动作 ----------

def move(dx: int, dy: int) -> None:
    _send(_mouse(MOUSEEVENTF_MOVE, dx, dy))


def move_abs(nx: float, ny: float) -> None:
    """nx / ny 为 0~1 的归一化坐标，映射到整个虚拟桌面。"""
    x0, y0, w, h = _screen_geometry()
    px = x0 + max(0.0, min(1.0, nx)) * w
    py = y0 + max(0.0, min(1.0, ny)) * h
    _send(_mouse(MOUSEEVENTF_MOVE | MOUSEEVENTF_ABSOLUTE,
                 round(px * 65535 / max(w - 1, 1)),
                 round(py * 65535 / max(h - 1, 1))))


_BUTTON_FLAGS = {
    "left": (MOUSEEVENTF_LEFTDOWN, MOUSEEVENTF_LEFTUP),
    "right": (MOUSEEVENTF_RIGHTDOWN, MOUSEEVENTF_RIGHTUP),
    "middle": (MOUSEEVENTF_MIDDLEDOWN, MOUSEEVENTF_MIDDLEUP),
}


def button_down(button: str = "left") -> None:
    flags = _BUTTON_FLAGS.get(button, _BUTTON_FLAGS["left"])[0]
    _send(_mouse(flags))


def button_up(button: str = "left") -> None:
    flags = _BUTTON_FLAGS.get(button, _BUTTON_FLAGS["left"])[1]
    _send(_mouse(flags))


def click(button: str = "left", count: int = 1) -> None:
    for _ in range(max(1, min(int(count), 3))):
        button_down(button)
        button_up(button)
        time.sleep(0.06)


def scroll(delta: int) -> None:
    # 正数向上、负数向下；手机端已按习惯转换方向
    _send(_mouse(MOUSEEVENTF_WHEEL, data=int(delta) & 0xFFFFFFFF))


def key_down(name: str) -> None:
    _send(_key(_resolve_vk(name)))


def key_up(name: str) -> None:
    _send(_key(_resolve_vk(name), up=True))


def _resolve_vk(name: str) -> int:
    key = str(name).strip().upper()
    if key in VK:
        return VK[key]
    if len(key) == 1:
        return ord(key)
    return 0


def tap_key(name: str) -> None:
    vk = _resolve_vk(name)
    if not vk:
        return
    _send(_key(vk), _key(vk, up=True))


def combo(names: list[str]) -> None:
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
