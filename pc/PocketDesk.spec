# -*- mode: python ; coding: utf-8 -*-


a = Analysis(
    ['D:/code/pocketdesk/pc/pc_app.py'],
    pathex=['D:/code/pocketdesk/pc/server'],
    binaries=[],
    datas=[('D:/code/pocketdesk/mobile/web', 'web'), ('D:/code/pocketdesk/pc/app.ico', '.'), ('D:/code/pocketdesk/pc/combo_arrow.png', '.'), ('D:/code/pocketdesk/pc/allow_firewall.bat', '.'), ('D:/code/pocketdesk/VERSION', '.')],
    hiddenimports=[],
    hookspath=[],
    hooksconfig={},
    runtime_hooks=[],
    excludes=[],
    noarchive=False,
    optimize=0,
)
pyz = PYZ(a.pure)

exe = EXE(
    pyz,
    a.scripts,
    a.binaries,
    a.datas,
    [],
    name='PocketDesk',
    debug=False,
    bootloader_ignore_signals=False,
    strip=False,
    upx=True,
    upx_exclude=[],
    runtime_tmpdir=None,
    console=False,
    disable_windowed_traceback=False,
    argv_emulation=False,
    target_arch=None,
    codesign_identity=None,
    entitlements_file=None,
    icon=['D:/code/pocketdesk/pc/app.ico'],
)
