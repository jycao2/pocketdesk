; PocketDesk 安装包（Inno Setup 6）
; 编译：ISCC.exe /DMyAppVersion=<版本号> pc\installer.iss
; 产物：dist\PocketDesk-v<版本>-setup.exe
; 说明：
;   1. 安装到用户目录（无需管理员），会带 installed.flag 以启用应用内热更新；
;   2. 三个架构（win64 / win7-64 / win7-32）共用这一个脚本：各自 job 打完 exe 后编译，
;      再由 CI 把产物改名成 PocketDesk-v<版本>-<架构>-setup.exe；
;   3. 共用同一个 AppId 与安装目录 —— 同一台机器只会装其中一个架构，装另一个等于原地换版本。

#ifndef MyAppVersion
  #define MyAppVersion "0.0.0"
#endif

[Setup]
AppId={{7C4B1E52-9A3D-4F6B-9E21-5D8C2A7B3F10}
AppName=PocketDesk 掌中桌面
AppVersion={#MyAppVersion}
AppVerName=PocketDesk {#MyAppVersion}
AppPublisher=jycao2
AppPublisherURL=https://github.com/jycao2/pocketdesk
AppSupportURL=https://github.com/jycao2/pocketdesk
DefaultDirName={localappdata}\Programs\PocketDesk
DefaultGroupName=PocketDesk
DisableProgramGroupPage=yes
PrivilegesRequired=lowest
OutputDir=..\dist
OutputBaseFilename=PocketDesk-v{#MyAppVersion}-setup
SetupIconFile=app.ico
UninstallDisplayIcon={app}\PocketDesk.exe
Compression=lzma2/max
SolidCompression=yes
WizardStyle=modern

[Languages]
Name: "english"; MessagesFile: "compiler:Default.isl"

[Tasks]
Name: "desktopicon"; Description: "创建桌面快捷方式 / Create a desktop shortcut"; GroupDescription: "附加任务 / Additional tasks:"
Name: "startonboot"; Description: "开机自动启动 PocketDesk / Start PocketDesk at Windows startup"; GroupDescription: "附加任务 / Additional tasks:"

[Files]
Source: "..\dist\PocketDesk.exe"; DestDir: "{app}"; DestName: "PocketDesk.exe"; Flags: ignoreversion
Source: "installed.flag"; DestDir: "{app}"; Flags: ignoreversion

[Icons]
Name: "{autoprograms}\PocketDesk"; Filename: "{app}\PocketDesk.exe"
Name: "{autodesktop}\PocketDesk"; Filename: "{app}\PocketDesk.exe"; Tasks: desktopicon

[Registry]
; 安装向导勾选时写入当前用户的启动项（无需管理员权限）；界面里的开关也读写同一个值。
; 只写不删：升级安装时不勾选不会覆盖用户在软件内已配好的开关。
Root: HKCU; Subkey: "Software\Microsoft\Windows\CurrentVersion\Run"; ValueType: string; ValueName: "PocketDesk"; ValueData: """{app}\PocketDesk.exe"" --boot"; Tasks: startonboot
; 卸载时无论当初通过安装向导还是软件开关开启，都清理启动项残留。
Root: HKCU; Subkey: "Software\Microsoft\Windows\CurrentVersion\Run"; ValueName: "PocketDesk"; Flags: uninsdeletevalue

[Run]
Filename: "{app}\PocketDesk.exe"; Description: "启动 PocketDesk / Launch PocketDesk"; Flags: nowait postinstall skipifsilent
