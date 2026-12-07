; PocketDesk 安装包（Inno Setup 6）
; 编译：ISCC.exe /DMyAppVersion=1.0.36 pc\installer.iss
; 产物：dist\PocketDesk-v<版本>-win64-setup.exe
; 说明：安装到用户目录（无需管理员），会带 installed.flag 以启用应用内热更新。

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
OutputBaseFilename=PocketDesk-v{#MyAppVersion}-win64-setup
SetupIconFile=app.ico
UninstallDisplayIcon={app}\PocketDesk.exe
Compression=lzma2/max
SolidCompression=yes
WizardStyle=modern

[Languages]
Name: "english"; MessagesFile: "compiler:Default.isl"

[Tasks]
Name: "desktopicon"; Description: "创建桌面快捷方式 / Create a desktop shortcut"; GroupDescription: "附加任务 / Additional tasks:"

[Files]
Source: "..\dist\PocketDesk.exe"; DestDir: "{app}"; DestName: "PocketDesk.exe"; Flags: ignoreversion
Source: "installed.flag"; DestDir: "{app}"; Flags: ignoreversion

[Icons]
Name: "{autoprograms}\PocketDesk"; Filename: "{app}\PocketDesk.exe"
Name: "{autodesktop}\PocketDesk"; Filename: "{app}\PocketDesk.exe"; Tasks: desktopicon

[Run]
Filename: "{app}\PocketDesk.exe"; Description: "启动 PocketDesk / Launch PocketDesk"; Flags: nowait postinstall skipifsilent
