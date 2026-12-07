#!/usr/bin/env python3
"""生成 PocketDesk 统一图标：PC ico + Android 桌面图标 / 自适应图标前景。

设计要点：背景整幅不透明（消除 Android 桌面图标白边），前景为「显示器 + 光标」标识。
"""
from __future__ import annotations

from pathlib import Path

from PIL import Image, ImageDraw, ImageFilter

ROOT = Path(__file__).resolve().parent
ARROW = [(250, 150), (250, 760), (400, 610), (500, 830), (610, 780), (510, 555), (720, 545)]
DENSITIES = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}


def _gradient(size: int) -> Image.Image:
    top, bottom = (14, 25, 47), (58, 39, 126)
    column = Image.new("RGB", (1, 256))
    px = column.load()
    for y in range(256):
        t = y / 255
        px[0, y] = tuple(round(top[i] + (bottom[i] - top[i]) * t) for i in range(3))
    im = column.resize((size, size), Image.BICUBIC).convert("RGBA")

    glow = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    d = ImageDraw.Draw(glow)
    d.ellipse((size * .02, -size * .18, size * .62, size * .42), fill=(77, 212, 255, 78))
    d.ellipse((size * .55, size * .62, size * 1.12, size * 1.2), fill=(124, 108, 255, 92))
    glow = glow.filter(ImageFilter.GaussianBlur(size * .12))
    return Image.alpha_composite(im, glow)


def _draw_mark(draw: ImageDraw.ImageDraw, size: int, scale: float = 1.0) -> None:
    def p(x: float, y: float) -> tuple[float, float]:
        return (size / 2 + (x - 500) * scale * size / 1000,
                size / 2 + (y - 500) * scale * size / 1000)

    sw = max(2, round(26 * scale * size / 1000))
    # 显示器轮廓
    draw.rounded_rectangle((*p(245, 395), *p(755, 685)), radius=round(58 * scale * size / 1000),
                           outline=(146, 205, 255, 150), width=sw)
    draw.line((*p(500, 685), *p(500, 730)), fill=(146, 205, 255, 150), width=sw)
    draw.line((*p(430, 738), *p(570, 738)), fill=(146, 205, 255, 150), width=sw)

    # 光标投影 + 主体
    shadow = [p(x + 16, y + 20) for x, y in ARROW]
    draw.polygon(shadow, fill=(2, 6, 18, 110))
    draw.polygon([p(x, y) for x, y in ARROW], fill=(244, 250, 255, 255),
                 outline=(77, 212, 255, 255))
    draw.line([p(x, y) for x, y in ARROW[:2]], fill=(77, 212, 255, 255), width=sw)

    # 右上角紫色信号点
    draw.ellipse((*p(768, 148), *p(858, 238)), fill=(139, 122, 255, 255))


def legacy_icon(size: int) -> Image.Image:
    im = _gradient(size)
    d = ImageDraw.Draw(im)
    _draw_mark(d, size)
    return im


def foreground_icon(size: int) -> Image.Image:
    """自适应图标前景：透明底，图案收缩到中心安全区（约 66/108）。"""
    im = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    d = ImageDraw.Draw(im)
    _draw_mark(d, size, scale=0.70)
    return im


def generate() -> None:
    pc_dir = ROOT / "pc"
    android_res = ROOT / "mobile" / "android" / "app" / "src" / "main" / "res"

    # Windows 软件图标
    master = legacy_icon(256)
    master.save(pc_dir / "app.ico",
                sizes=[(16, 16), (24, 24), (32, 32), (48, 48), (64, 64), (128, 128), (256, 256)])
    master.resize((512, 512), Image.LANCZOS).save(pc_dir / "app_icon.png")

    # Android 传统桌面图标（整幅不透明，四角无透明像素）
    for folder, size in DENSITIES.items():
        target = android_res / f"mipmap-{folder}"
        target.mkdir(parents=True, exist_ok=True)
        legacy_icon(size).save(target / "ic_launcher.png")
        foreground_icon(round(size * 108 / 48)).save(target / "ic_launcher_foreground.png")

    print("图标已生成：app.ico / app_icon.png / android mipmap-*")


if __name__ == "__main__":
    generate()
