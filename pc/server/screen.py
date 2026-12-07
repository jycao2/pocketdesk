"""屏幕截图：PIL ImageGrab，输出 JPEG 字节流。"""
from __future__ import annotations

import io

from PIL import ImageGrab


def capture(scale: float = 1.0, quality: int = 72,
            target_height: int = 0) -> tuple[bytes, int, int]:
    """截图并输出 JPEG。
    target_height: 目标分辨率高度（480/720/1080…），等比例缩放；超过原始高度不放大。
                   传 0 时回退到 scale 比例缩放（兼容旧的清晰度档位）。
    返回 (jpeg 字节, 原始宽, 原始高) —— X-Screen-Size 始终报告电脑真实分辨率。
    """
    img = ImageGrab.grab(all_screens=True)
    width, height = img.size
    if target_height:
        # 选了分辨率档位就只按目标高度等比缩放，超过原始高度则保持原始，绝不回退 scale
        if 0 < target_height < height:
            s = float(target_height) / height
            img = img.resize((max(1, int(width * s)), int(target_height)))
    elif scale and 0 < scale < 1:
        img = img.resize((max(1, int(width * scale)), max(1, int(height * scale))))
    buf = io.BytesIO()
    img.convert("RGB").save(buf, format="JPEG", quality=max(20, min(95, int(quality))))
    return buf.getvalue(), width, height
