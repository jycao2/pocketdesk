#!/usr/bin/env python3
"""打包 macOS 端：生成 .app bundle 与可拖入「应用程序」的 .dmg。

仅需在 macOS 上运行（GitHub Actions 的 macos-latest job 会自动执行）。
依赖：Python 3.12 + PySide6 + qrcode + Pillow + PyInstaller；系统自带 iconutil / hdiutil / codesign。
"""
from __future__ import annotations

import os
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent          # pc/
PROJECT = ROOT.parent                            # 仓库根目录
WEB = PROJECT / "mobile" / "web"
DIST = PROJECT / "dist"
BUILD = PROJECT / "build"
ICNS = ROOT / "app.icns"
PNG = ROOT / "app_icon.png"


def bump_version() -> str:
    """本地打包自动 +1；CI 设 PD_SKIP_BUMP=1 跳过（版本以 tag / VERSION 为准）。"""
    vf = PROJECT / "VERSION"
    parts = vf.read_text(encoding="utf-8").strip().split(".")
    while len(parts) < 3:
        parts.append("0")
    if os.environ.get("PD_SKIP_BUMP") != "1":
        parts[-1] = str(int(parts[-1]) + 1)
        vf.write_text(".".join(parts) + "\n", encoding="utf-8")
    ver = ".".join(parts)
    print(f"版本号: v{ver}")
    return ver


def make_icns() -> None:
    """把 app_icon.png 转成 macOS .icns（iconutil 是系统自带工具）。"""
    if shutil.which("iconutil") is None:
        print("警告: 未找到 iconutil，跳过 icns 生成（将使用默认应用图标）")
        return
    from PIL import Image
    sizes = [
        ("icon_16x16.png", 16), ("icon_16x16@2x.png", 32),
        ("icon_32x32.png", 32), ("icon_32x32@2x.png", 64),
        ("icon_128x128.png", 128), ("icon_128x128@2x.png", 256),
        ("icon_256x256.png", 256), ("icon_256x256@2x.png", 512),
        ("icon_512x512.png", 512), ("icon_512x512@2x.png", 1024),
    ]
    with tempfile.TemporaryDirectory() as tmp:
        iconset = Path(tmp) / "PocketDesk.iconset"
        iconset.mkdir()
        with Image.open(PNG) as im:
            src = im.convert("RGBA")
            for name, px in sizes:
                src.resize((px, px), Image.Resampling.LANCZOS).save(iconset / name)
        subprocess.run(["iconutil", "-c", "icns", "-o", str(ICNS), str(iconset)], check=True)
    print(f"图标: {ICNS}")


def main() -> None:
    if sys.platform != "darwin":
        raise SystemExit("build_mac.py 必须在 macOS 上运行（GitHub Actions macos-latest 会自动执行）")

    ver = bump_version()
    channel = "release" if os.environ.get("PD_RELEASE") == "1" else "beta"
    print(f"构建渠道: {channel}")
    make_icns()

    DIST.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory() as tmp:
        ch_file = Path(tmp) / "channel.txt"
        ch_file.write_text(channel, encoding="utf-8")
        cmd = [
            sys.executable, "-m", "PyInstaller", "--noconfirm", "--clean",
            "--onedir", "--windowed", "--name", "PocketDesk",
            "--osx-bundle-identifier", "com.pocketdesk.app",
            "--icon", str(ICNS if ICNS.is_file() else PNG),  # Finder / Dock 的 .app 图标
            "--add-data", f"{WEB}{os.pathsep}web",
            "--add-data", f"{ICNS if ICNS.is_file() else PNG}{os.pathsep}.",
            "--add-data", f"{PNG}{os.pathsep}.",
            "--add-data", f"{ROOT / 'combo_arrow.png'}{os.pathsep}.",
            "--add-data", f"{PROJECT / 'VERSION'}{os.pathsep}.",
            "--add-data", f"{ch_file}{os.pathsep}.",
            "--hidden-import", "qrcode",
            "--paths", str(ROOT / "server"),
            "--distpath", str(DIST),
            "--workpath", str(BUILD),
            str(ROOT / "pc_app.py"),
        ]
        print("运行:", " ".join(cmd), flush=True)
        subprocess.run(cmd, cwd=ROOT, check=True)

    app = DIST / "PocketDesk.app"
    if not app.is_dir():
        raise SystemExit(f"未生成 {app}")

    # ad-hoc 签名：避免 untrusted binary 被 Gatekeeper 直接拦下；
    # 未做 Apple Developer ID 签名与公证，macOS 15+ 首次打开需在「系统设置 → 隐私与安全性 → 安全性」点「仍要打开」
    if shutil.which("codesign"):
        subprocess.run(["codesign", "--force", "--deep", "--sign", "-", str(app)], check=True)

    dmg = DIST / f"PocketDesk-v{ver}-macos.dmg"
    if dmg.exists():
        dmg.unlink()
    subprocess.run(
        ["hdiutil", "create", "-volname", "PocketDesk", "-srcfolder", str(app),
         "-ov", "-format", "UDZO", str(dmg)],
        check=True,
    )
    print(f"\n完成: {dmg}  ({dmg.stat().st_size / 1048576:.1f} MB)")


if __name__ == "__main__":
    main()
