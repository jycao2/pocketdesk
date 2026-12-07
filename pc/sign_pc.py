#!/usr/bin/env python3
"""PocketDesk exe 签名（可选步骤）：Authenticode + RFC3161 时间戳。

设计原则：未配置签名环境时静默跳过（exit 0），CI 与本地构建都不受影响。

支持的签名方式：
1. 本机 USB 令牌 / 自建 runner（推荐）：
   - 证书（含私钥）导入当前用户证书库，令牌插在签名机器上
   - 设置环境变量 PD_SIGN_THUMBPRINT 为证书 SHA1 指纹（certmgr 查看）
2. 云签服务（Sectigo / SSL.com eSigner 等）：
   - 按服务商文档安装其 CodeSignTool / dlib 插件后，
     用 PD_SIGN_CMD 传入自定义签名命令模板，模板中 {file} 会被替换为目标路径

环境变量：
  PD_SIGN_THUMBPRINT     证书 SHA1 指纹（方式 1）
  PD_SIGN_TIMESTAMP_URL  RFC3161 时间戳服务器（默认 DigiCert）
  PD_SIGN_DESC           文件描述（默认 PocketDesk）
  PD_SIGN_URL            发布者 URL（默认 GitHub 仓库）
  PD_SIGN_CMD            自定义签名命令模板（方式 2，{file} 占位）
"""
from __future__ import annotations

import os
import subprocess
import sys
from pathlib import Path

# runner 默认 cp1252 等编码打不出中文，统一强制 UTF-8（失败时替换而不是崩）
try:
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    sys.stderr.reconfigure(encoding="utf-8", errors="replace")
except Exception:
    pass

DEFAULT_TIMESTAMP_URL = "http://timestamp.digicert.com"
DEFAULT_DESC = "PocketDesk"
DEFAULT_URL = "https://github.com/jycao2/pocketdesk"


def find_signtool() -> str | None:
    """按 Windows Kits 版本倒序找 signtool.exe；找不到再试 PATH。"""
    pf = os.environ.get("ProgramFiles(x86)", r"C:\Program Files (x86)")
    kits = Path(pf) / "Windows Kits" / "10" / "bin"
    if kits.exists():
        for ver in sorted((d for d in kits.iterdir() if d.is_dir()), reverse=True):
            for arch in ("x64",):
                p = ver / arch / "signtool.exe"
                if p.exists():
                    return str(p)
    try:
        r = subprocess.run(["where", "signtool"], capture_output=True, text=True)
        if r.returncode == 0 and r.stdout.strip():
            return r.stdout.strip().splitlines()[0]
    except Exception:
        pass
    return None


def sign(file: str) -> bool:
    thumb = (os.environ.get("PD_SIGN_THUMBPRINT") or "").strip()
    cmd_tpl = (os.environ.get("PD_SIGN_CMD") or "").strip()
    if not thumb and not cmd_tpl:
        print("未配置签名（PD_SIGN_THUMBPRINT / PD_SIGN_CMD 均为空），跳过签名。")
        return True
    if not Path(file).exists():
        print(f"签名目标不存在：{file}")
        return False
    if cmd_tpl:
        print("使用自定义签名命令：", cmd_tpl)
        subprocess.run(cmd_tpl.replace("{file}", file), shell=True, check=True)
        return True
    tool = find_signtool()
    if not tool:
        print("找不到 signtool.exe（请安装 Windows SDK），签名跳过失败。")
        return False
    ts = (os.environ.get("PD_SIGN_TIMESTAMP_URL") or DEFAULT_TIMESTAMP_URL).strip()
    desc = (os.environ.get("PD_SIGN_DESC") or DEFAULT_DESC).strip()
    url = (os.environ.get("PD_SIGN_URL") or DEFAULT_URL).strip()
    cmd = [
        tool, "sign", "/fd", "SHA256", "/td", "SHA256",
        "/tr", ts,
        "/sha1", thumb,
        "/d", desc, "/du", url,
        file,
    ]
    print("签名：", " ".join(cmd[:2]), "/sha1", thumb, "/tr", ts, file)
    subprocess.run(cmd, check=True)
    # 签完验证一下
    subprocess.run([tool, "verify", "/pa", "/all", file], check=False)
    return True


if __name__ == "__main__":
    if len(sys.argv) < 2:
        print("用法: python sign_pc.py <exe 路径>")
        sys.exit(2)
    sys.exit(0 if sign(sys.argv[1]) else 1)
