"""屏幕截图：Windows 用 PIL ImageGrab，macOS 用系统 screencapture，输出 JPEG 字节流。"""
from __future__ import annotations

import io
import os
import subprocess
import sys
import tempfile

from PIL import Image

IS_MAC = sys.platform == "darwin"
if not IS_MAC:
    from PIL import ImageGrab

# 缩放用 BILINEAR 而不是默认 BICUBIC：实时刷屏时每帧都要缩放，
# 高分辨率下能省下可观的 CPU 时间；老版本 Pillow 没有 Resampling 枚举，做兼容回退。
try:
    _RESAMPLE = Image.Resampling.BILINEAR
except AttributeError:  # Pillow < 9.1（Win7 32 位 Python 3.8 环境）
    _RESAMPLE = getattr(Image, "BILINEAR", Image.BICUBIC)


def _grab_mac() -> Image.Image:
    """用系统 screencapture 抓多显示器联合区域，并缩回「点」坐标。

    Retina 屏的截图像素是逻辑点数的 2 倍，而鼠标注入用的是 Quartz 点坐标；
    若不缩回，手机触摸位置会和画面错位一倍。
    """
    import input_ctl
    x0, y0, w, h = input_ctl._screen_geometry()
    fd, path = tempfile.mkstemp(prefix="pd_shot_", suffix=".png")
    os.close(fd)
    try:
        cmd = ["screencapture", "-x", "-t", "png",
               "-R", f"{x0},{y0},{w},{h}", path]
        subprocess.run(cmd, check=True, capture_output=True, timeout=8)
        with Image.open(path) as shot:
            img = shot.convert("RGB")
        if img.size != (w, h):
            img = img.resize((w, h), _RESAMPLE)
        return img
    finally:
        try:
            os.unlink(path)
        except OSError:
            pass


def screen_recording_granted() -> bool:
    """macOS 判断是否已授予「屏幕录制」权限（未授权时 screencapture 输出全黑）。
    仅作为界面提示，真黑屏可能误判，不阻断抓屏。"""
    if not IS_MAC:
        return True
    try:
        img = _grab_mac()
        return max(ext[1] for ext in img.getextrema()) > 8
    except Exception:
        return False


def capture(scale: float = 1.0, quality: int = 72,
            target_height: int = 0) -> tuple[bytes, int, int]:
    """截图并输出 JPEG。
    target_height: 目标分辨率高度（480/720/1080…），等比例缩放；超过原始高度不放大。
                   传 0 时回退到 scale 比例缩放（兼容旧的清晰度档位）。
    返回 (jpeg 字节, 原始宽, 原始高) —— X-Screen-Size 始终报告电脑真实分辨率。
    """
    img = _grab_mac() if IS_MAC else ImageGrab.grab(all_screens=True)
    width, height = img.size
    if target_height:
        # 选了分辨率档位就只按目标高度等比缩放，超过原始高度则保持原始，绝不回退 scale
        if 0 < target_height < height:
            s = float(target_height) / height
            img = img.resize((max(1, int(width * s)), int(target_height)), _RESAMPLE)
    elif scale and 0 < scale < 1:
        img = img.resize((max(1, int(width * scale)), max(1, int(height * scale))), _RESAMPLE)
    buf = io.BytesIO()
    img.convert("RGB").save(buf, format="JPEG", quality=max(20, min(95, int(quality))))
    return buf.getvalue(), width, height
