@echo off
chcp 65001 >nul
title PocketDesk - PC 端服务
cd /d "%~dp0"
python pc\server\main.py %*
if errorlevel 1 (
  echo.
  echo 启动失败。请确认已安装 Python 3 并加入 PATH。
  pause
)
