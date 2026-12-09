#!/usr/bin/env python3
"""打包 PC 端为单文件 exe。目录结构：pc/（本目录）+ ../mobile/web。请用 Python 3.12 运行。"""
from __future__ import annotations

import os
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent          # pc/
PROJECT = ROOT.parent                            # 仓库根目录
ICO = ROOT / "app.ico"
WEB = PROJECT / "mobile" / "web"
DIST = PROJECT / "dist"


def bump_version() -> str:
    """每次打包自动把 VERSION 的修订号 +1，返回新版本号。
    CI 发布构建设 PD_SKIP_BUMP=1 跳过递增（版本以 tag / VERSION 为准）。"""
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


def main() -> None:
    sys.path.insert(0, str(PROJECT))
    bump_version()

    # 构建渠道：CI 正式发布构建设 PD_RELEASE=1 → release；其余（本地打包）→ beta 测试包。
    # channel.txt 只作为 PyInstaller 的 data 打进包内，不落进仓库，避免源码运行读到脏标记。
    channel = "release" if os.environ.get("PD_RELEASE") == "1" else "beta"
    print(f"构建渠道: {channel}")

    from make_icons import generate
    generate()
    sep = os.pathsep
    with tempfile.TemporaryDirectory() as tmp:
        ch_file = Path(tmp) / "channel.txt"
        ch_file.write_text(channel, encoding="utf-8")
        cmd = [
            sys.executable, "-m", "PyInstaller", "--noconfirm", "--clean",
            "--onefile", "--noconsole", "--name", "PocketDesk",
            "--icon", str(ICO),
            "--add-data", f"{WEB}{sep}web",
            "--add-data", f"{ICO}{sep}.",
            "--add-data", f"{ROOT / 'combo_arrow.png'}{sep}.",
            "--add-data", f"{ROOT / 'allow_firewall.bat'}{sep}.",
            "--add-data", f"{PROJECT / 'VERSION'}{sep}.",
            "--add-data", f"{ch_file}{sep}.",
            "--paths", str(ROOT / "server"),
            "--distpath", str(DIST),
            "--workpath", str(PROJECT / "build"),
            str(ROOT / "pc_app.py"),
        ]
        print("运行:", " ".join(cmd), flush=True)
        subprocess.run(cmd, cwd=ROOT, check=True)
    exe = DIST / "PocketDesk.exe"
    print(f"\n完成: {exe}  ({exe.stat().st_size / 1024 / 1024:.1f} MB)")
    # 可选签名：未配置 PD_SIGN_THUMBPRINT / PD_SIGN_CMD 时自动跳过
    sys.path.insert(0, str(ROOT))
    import sign_pc
    sign_pc.sign(str(exe))


if __name__ == "__main__":
    main()
