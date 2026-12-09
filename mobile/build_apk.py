#!/usr/bin/env python3
"""构建 PocketDesk 安卓 APK（优先使用本机已缓存的 Gradle）。

版本策略：项目根 VERSION 统一驱动 PC exe 与 APK 版本。
- 本机构建：每次把 VERSION 修订号 +1 并同步进 build.gradle；
- CI 发布构建（PD_SKIP_BUMP=1）：不递增，仅把 VERSION 同步进 build.gradle。
"""
from __future__ import annotations

import glob
import os
import re
import shutil
import subprocess
from pathlib import Path

ROOT = Path(__file__).resolve().parent           # mobile/
ANDROID = ROOT / "android"
PROJECT = ROOT.parent


def find_gradle() -> str:
    # Windows：优先本机已下载的 gradle 发行版，其次 wrapper
    if os.name == "nt":
        pattern = str(Path.home() / ".gradle" / "wrapper" / "dists" /
                      "gradle-8.14.3-bin" / "*" / "gradle-8.14.3" / "bin" / "gradle.bat")
        hits = glob.glob(pattern)
        if hits:
            return hits[0]
        wrapper = ANDROID / "gradlew.bat"
        if wrapper.exists():
            return str(wrapper)
        raise RuntimeError("找不到 Gradle，请先运行一次 gradlew 下载")
    # Linux / CI：使用项目自带 wrapper
    wrapper = ANDROID / "gradlew"
    if wrapper.exists():
        return str(wrapper)
    raise RuntimeError("找不到 gradlew")


def read_version() -> list[str]:
    parts = (PROJECT / "VERSION").read_text(encoding="utf-8").strip().split(".")
    while len(parts) < 3:
        parts.append("0")
    return parts


def sync_version(skip_bump: bool) -> tuple[str, int]:
    """把 VERSION 同步进 build.gradle；skip_bump=False 时先递增修订号。"""
    vf = PROJECT / "VERSION"
    parts = read_version()
    if not skip_bump:
        parts[-1] = str(int(parts[-1]) + 1)
        vf.write_text(".".join(parts) + "\n", encoding="utf-8")
    ver = ".".join(parts)
    major, minor, patch = (int(p) for p in parts)
    code = major * 10000 + minor * 100 + patch

    gradle = ANDROID / "app" / "build.gradle"
    text = gradle.read_text(encoding="utf-8")
    text = re.sub(r"versionCode \d+", f"versionCode {code}", text)
    text = re.sub(r"versionName '[^']*'", f"versionName '{ver}'", text)
    gradle.write_text(text, encoding="utf-8")
    print(f"版本号: v{ver} (versionCode {code})", flush=True)
    return ver, code


def main() -> None:
    skip_bump = os.environ.get("PD_SKIP_BUMP") == "1"
    # 正式发布构建（CI）标记 release 渠道；本地构建不加该属性 → 打出的包为 beta 测试包
    pd_release = os.environ.get("PD_RELEASE") == "1"
    sync_version(skip_bump)
    print(f"构建渠道: {'release' if pd_release else 'beta'}", flush=True)
    gradle = find_gradle()
    env = os.environ.copy()
    # 本机路径仅在存在时注入，CI 环境沿用 runner 自带的 ANDROID_HOME / JAVA_HOME
    local_sdk = Path("D:/Android/Sdk")
    local_jdk = Path("C:/jdk-17")
    if local_sdk.exists():
        env["ANDROID_HOME"] = str(local_sdk)
        env["ANDROID_SDK_ROOT"] = env["ANDROID_HOME"]
    if local_jdk.exists():
        env["JAVA_HOME"] = str(local_jdk)
    print("Gradle:", gradle, flush=True)
    cmd = [gradle, "assembleDebug", "--no-daemon"]
    if pd_release:
        cmd += ["-PpdRelease=1"]
    subprocess.run(cmd, cwd=ANDROID, env=env, check=True)
    built = ANDROID / "app" / "build" / "outputs" / "apk" / "debug" / "app-debug.apk"
    # 正式发布包保持原有文件名不变；只有本地测试包才带 -beta 后缀
    target = PROJECT / ("PocketDesk.apk" if pd_release else "PocketDesk-beta.apk")
    shutil.copy2(built, target)
    print(f"\n完成: {target}  ({target.stat().st_size / 1024 / 1024:.1f} MB)")


if __name__ == "__main__":
    main()
