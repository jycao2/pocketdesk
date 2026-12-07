@echo off
chcp 65001 >nul
title PocketDesk Firewall Setup (Admin required)
net session >nul 2>&1
if errorlevel 1 (
  echo Please right-click this file and choose "Run as administrator".
  pause
  exit /b 1
)
rem --- remove old rules, incl. the auto-created BLOCK rules from a cancelled prompt ---
netsh advfirewall firewall delete rule name="PocketDesk TCP" >nul 2>&1
netsh advfirewall firewall delete rule name="PocketDesk Discovery" >nul 2>&1
netsh advfirewall firewall delete rule name="pocketdesk" >nul 2>&1
netsh advfirewall firewall delete rule name="PocketDesk.old" >nul 2>&1
netsh advfirewall firewall delete rule name="pocketdesk.old" >nul 2>&1
rem --- allow inbound by program on ALL profiles, ANY port (port changes won't break it) ---
netsh advfirewall firewall add rule name="PocketDesk TCP" dir=in action=allow program="%~dp0..\dist\PocketDesk.exe" protocol=TCP profile=Any
netsh advfirewall firewall add rule name="PocketDesk Discovery" dir=in action=allow program="%~dp0..\dist\PocketDesk.exe" protocol=UDP profile=Any
echo.
echo Done: PocketDesk allowed on all network profiles (TCP/UDP, any port).
pause
