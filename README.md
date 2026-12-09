# PocketDesk · 掌中桌面

用手机控制电脑。电脑端是深色卡片风格的桌面软件（PySide6 / PySide2 双兼容，支持 Win7~Win11），手机端是真正可安装的 APK（Android WebView，兼容 Android 5.0+）；两端通过同一 Wi‑Fi 局域网直连，**不经过任何外部服务器**。

## 界面预览

电脑端（总览 / 连接与安全 / 设置）：

<p align="center">
  <img src="docs/screenshots/pc-overview.png" width="49%" alt="电脑端总览页：配对码、访问地址与二维码" />
  <img src="docs/screenshots/pc-security.png" width="49%" alt="电脑端连接与安全页：在线设备与控制权限" />
</p>
<p align="center">
  <img src="docs/screenshots/pc-settings.png" width="70%" alt="电脑端设置页：端口、文件传输与自定义打开程序" />
</p>

手机端（触控板 / 快捷操作 / 远程屏幕）：

<p align="center">
  <img src="docs/screenshots/mobile-touch.png" width="26%" alt="手机端触控板" />
  <img src="docs/screenshots/mobile-quick.png" width="26%" alt="手机端快捷操作" />
  <img src="docs/screenshots/mobile-screen.png" width="26%" alt="手机端远程屏幕" />
</p>

## 特性

- **触摸板**：单指移动光标、轻点左键、双指滑动滚动、双指轻点右键、长按拖动；独立滚动条与左右中键
- **键盘**：发送中文/emoji 文本（系统 Unicode 输入），常用按键与 Ctrl/Alt/Shift/Win 组合键
- **快捷操作**：锁屏、显示桌面、任务视图、任务管理器、切换窗口、截屏、音量、媒体播放；支持自定义打开程序（自动扫描已安装程序，带图标，点击即在电脑上启动）
- **远程屏幕**：查看电脑画面，轻点定位光标、双击点击；全屏查看铺满手机屏幕，双指捏合缩放 100%~400%、放大后拖动平移，点击位置精确映射回电脑；分辨率可选 480p/720p/1080p/2K
- **文件传输**：手机向电脑上传文件，可设置接收确认或自动接收
- **手机互传**（AirDrop 风格）：「我的」页进入互传，进入即雷达扫描发现同一 Wi‑Fi 下其他 PocketDesk 手机；点选设备后可投送**文本**或**文件**，对方弹卡片确认接收。文本在对方屏幕以文本框显示并可一键复制到剪贴板；文件保存到「下载/PocketDesk」。「历史」页记录所有接收内容（文件名/大小/类型/时间/来源），支持单个删除与长按多选批量删除（文件同步删除）（不依赖电脑或外部服务器）
- **安全**：6 位配对码 + 随机令牌鉴权，错误尝试限流；同一设备重复连接自动去重；手机端和电脑端都能紧急停止；电脑端可查看在线设备并强制断开
- **局域网自动发现**：UDP 广播发现电脑，无需手动输入地址（也可扫码/手动添加）
- **应用内更新**：安装版电脑端与手机 App 都支持检查更新并展示更新日志，一键下载升级；免安装版引导到发布页手动下载；更新源为 GitHub Releases

## 下载安装

到 [Releases](https://github.com/jycao2/pocketdesk/releases) 下载对应安装包（每次发布 7 个包，版本号一致）：

| 包 | 文件 | 系统要求 | 说明 |
|---|---|---|---|
| 电脑端安装版（推荐） | `PocketDesk-v*.*.*-win64-setup.exe` | Windows 10 / 11 64 位 | 安装到用户目录，带桌面快捷方式与卸载项，**支持应用内自动更新** |
| 电脑端免安装版 | `PocketDesk-v*.*.*-win64.exe` | Windows 10 / 11 64 位 | 单文件绿色版，双击即用；**不自动替换**，更新时跳转发布页手动下载 |
| 电脑端 Win7 64 位安装版 | `PocketDesk-v*.*.*-win7-64-setup.exe` | Windows 7 / 8 / 8.1 64 位 | 安装版，**支持应用内自动更新** |
| 电脑端 Win7 64 位免安装 | `PocketDesk-v*.*.*-win7-64.exe` | Windows 7 / 8 / 8.1 64 位 | 单文件绿色版 |
| 电脑端 Win7 32 位安装版 | `PocketDesk-v*.*.*-win7-32-setup.exe` | Windows 7 / 8 / 8.1 32 位（也兼容 64 位系统） | 安装版，**支持应用内自动更新** |
| 电脑端 Win7 32 位免安装 | `PocketDesk-v*.*.*-win7-32.exe` | Windows 7 / 8 / 8.1 32 位（也兼容 64 位系统） | 单文件绿色版 |
| 手机端 | `PocketDesk-v*.*.*-android.apk` | Android 5.0+ | 安装时允许「未知来源」即可 |

> Win7/8 包基于 Qt 5（PySide2）构建；Win10 及以上请优先使用 `win64` 包（Qt 6，性能与渲染更好）。
> 「应用内自动更新」只在**安装版**可用：安装版启动时自动检查新版本，确认后自动下载并替换重启；免安装版为避免自替换受中文路径/杀软干扰，只提供「检查更新 → 打开发布页」手动下载。

**更新方式**：**安装版**电脑端启动时自动检查新版本（设置页也可手动「检查更新」），弹窗内直接展示更新日志，确认后自动下载并替换重启；**免安装版**检查到新版本后跳转发布页手动下载覆盖（不自替换，避免中文路径/杀软干扰）。手机 App 启动时自动检查新版本、「我的」页点版本号可手动检查，新版本 APK 直接从 GitHub Releases 下载安装（不依赖电脑在线）。

每次发布的更新内容维护在 [CHANGELOG.md](CHANGELOG.md)，发布时自动生成 Release 说明，应用内弹窗展示的就是这份内容。Release 正文除更新日志外，还会自动追加一张「安装包说明」表格（左列包名、右列适用的系统 / 用途 / 更新方式），表格模板在 `pc/release_packages.md`，由 CI 在发版时替换版本号后拼接；表格只出现在 Release 页，应用内弹窗会自动过滤掉。

**升级失败怎么报障**：安装版自更新会在 `%LOCALAPPDATA%\PocketDesk\update\update.log` 逐条记录「开始 → 改名备份 → 拷入新版 → 拉起新进程」，任何一步失败都会回滚旧版并在弹窗里给出原因（被占用 / 无权限 / 包损坏）。遇到升级问题把这个日志发出来即可定位。

## 工作原理

- 电脑端：`pc/server/` 用 Python 标准库实现 HTTP/WebSocket 服务（端口 `8788`，可在设置中修改），`input_ctl.py` 通过 Windows API 注入鼠标键盘，`screen.py` 用 Pillow 抓屏经 JPEG 压缩下发；UDP `8790` 广播用于局域网发现
- 手机端：`mobile/web/index.html` 单文件页面由电脑端托管，Android WebView 加载；`MainActivity.java` 承载原生壳（首页设备列表 / 我的 / 添加设备 + 底部导航）、扫码、连接预探测、GitHub 检查更新、缓存统计与清理、全屏
- 手机互传：`TransferService.java` 常驻前台服务，UDP `8792` 广播发现同类设备、HTTP `8793` 提供 ping/offer/status/upload 接口（offer 带 `kind=text|file`）；发送方 offer 后轮询 status，接收方弹卡确认后上传；文本存 `SharedPreferences` 接收历史（key `history`），文件落盘并把完整路径写入历史，删除时按路径同步删文件。雷达发现页进入自动扫描，通知栏提醒后台可收
- 鉴权：首次连接输入 6 位配对码换取随机令牌，此后所有请求携带令牌；配对信息保存在 `~/.pocketdesk/secret.json`。首次配对需电脑端弹窗确认（显示设备型号与 IP）：`POST /api/pair` 校验配对码后**立即返回 ticket**，手机轮询 `GET /api/pair/status?ticket=` 取结果（pending / approved 带 token / denied / expired），确认在后台线程完成——避免「等用户走到电脑点允许」期间 HTTP 长阻塞被移动网络 NAT 回收导致的连接失败。配对页提示与失败文案按场景区分：hostname 是 IPv6 字面地址时提示公网可达（防火墙/端口映射），否则提示同一 Wi-Fi
- 手机端弹窗样式规范（统一）：所有自定义弹窗（确认 / 文本查看 / 接收 / 更新提示）走同一套深色 Material 风格——背景 `bg_card`（#151f34 底 + #2a3859 描边 + 18dp 圆角，窗口透明）、标题 16sp 粗体 #E9F0FF、正文 14sp #B9C7E4、次按钮 `btn_secondary`「取消」+ 主按钮 `btn_primary`「确定」（青蓝渐变 + 深色字）；窗口宽度统一由 `styleDialogWindow()` 控制（最大 340dp、两侧留边、屏幕居中，禁止撑满全屏）；确认弹窗统一走 `confirmDialog()`，不要用系统默认白底 AlertDialog

## 快速开始

### 直接使用（免构建）

1. 电脑双击 `dist/PocketDesk.exe`（单文件，无需安装 Python），窗口显示 6 位配对码和访问地址
2. 手机安装 `PocketDesk.apk`，首页右下角点 **＋** 添加设备：扫码对准电脑上的二维码，或「自动发现电脑」/ 手动输入地址（如 `http://192.168.1.10:8788`）
3. 连接成功的电脑会保存到首页设备列表（显示电脑名），下次轻点即可直连；长按可打开「设备设置」自定义名称或删除
4. 「我的」页可查看当前版本、点版本号检查更新（启动时也会自动检查），新版本 APK 直接从 GitHub 下载安装；「清理缓存」显示当前缓存大小，二次确认后仅清理应用缓存，互传文件与接收历史保留

> 防火墙放行：右键 `pc/allow_firewall.bat` 以管理员身份运行（按程序放行 TCP/UDP，不限端口，改端口无需重跑）。

### 从源码构建

PC 端主包需要 **Python 3.12 + PySide6 + qrcode + Pillow + PyInstaller**：

```bash
pip install PySide6 qrcode pillow pyinstaller
py -3.12 pc/build_pc.py     # 产出 dist/PocketDesk.exe，VERSION 自动 +1
```

Win7/8 兼容包需要 **Python 3.8 + PySide2 + PyInstaller 5.x**（3.8 是最后支持 Win7 的 Python，Qt 5.15 是最后支持 Win7 的 Qt；32 位包用 32 位 Python 构建，代码通过 `pc/qt.py` 兼容层自动切换绑定）：

```bash
pip install PySide2==5.15.2.1 qrcode pillow pyinstaller==5.13.2
py -3.8 pc/build_pc.py      # 同一脚本，产出 Win7 可用的 exe
```

安装包（Win10/11）需要先打好 `dist/PocketDesk.exe`，再用 [Inno Setup 6](https://jrsoftware.org/isinfo.php) 编译：

```bat
"C:\Program Files (x86)\Inno Setup 6\ISCC.exe" /DMyAppVersion=1.0.36 pc\installer.iss
:: 产出 dist\PocketDesk-v1.0.36-win64-setup.exe
```

Android 端需要 Android SDK / Gradle：

```bash
python mobile/build_apk.py  # 调用本机 Gradle 构建产出 PocketDesk.apk
```

图标统一由 `make_icons.py` 生成（PC ico + Android 桌面/自适应图标）。

### 控制台调试模式

```bash
python pc/server/main.py --dry-run          # 只打印指令，不真的操作鼠标键盘
python pc/server/main.py --port 9000        # 改端口
python pc/server/main.py --reset-pair       # 重置配对码
```

## 项目结构

```
pocketdesk/
├── pc/                        电脑端
│   ├── pc_app.py              GUI（卡片式界面，PySide6/PySide2 双兼容）
│   ├── qt.py                  Qt 绑定兼容层（PySide6 优先，回退 PySide2 支持 Win7）
│   ├── build_pc.py            PyInstaller 打包脚本（VERSION 自动递增）
│   ├── installer.iss          Inno Setup 安装包脚本（安装版带 installed.flag 启用热更新）
│   ├── installed.flag         安装版标记（仅由安装包写入 exe 同目录）
│   ├── allow_firewall.bat     防火墙放行脚本（exe 内置资源）
│   ├── app.ico                软件图标
│   └── server/
│       ├── main.py            HTTP/WebSocket 服务、UDP 发现、鉴权
│       ├── input_ctl.py       鼠标键盘注入（Windows API）
│       └── screen.py          截屏与分辨率缩放
├── mobile/                    手机端
│   ├── web/index.html         手机页面（PC 服务端托管，WebView 加载）
│   ├── android/               Android 工程（Java + WebView + 扫码，minSdk 21）
│   └── build_apk.py           Gradle 构建脚本
├── docs/screenshots/          界面截图
├── CHANGELOG.md               更新日志（发版前手写，CI 截取为 Release 正文）
├── make_icons.py              图标生成
├── start.bat                  控制台方式启动 PC 端
└── tests/                     冒烟测试与 GUI 离屏测试
```

## 常见问题

- **浏览器提示「通常不会下载 PocketDesk-*.exe」**：这是未签名新软件的正常提示，点 **查看更多 → 保留 → 仍然保留** 即可；若双击时弹出蓝色「Windows 已保护你的电脑」，点 **更多信息 → 仍要运行**。警告会随下载量积累自动消失（一般数周）
- **连不上**：手机和电脑要在同一 Wi‑Fi（不能是访客网络）；公司/酒店网络若开了 AP 隔离，改用手机热点让电脑连接；电脑多网卡时软件会列出多个地址，逐个试
- **服务已启动但手机找不到**：运行 `pc/allow_firewall.bat`（管理员）；或确认手机/电脑未开 VPN
- **Android 安装提示未知来源**：允许「安装未知来源应用」，或数据线连接后 `adb install PocketDesk.apk`
- **设置保存在哪**：`~/.pocketdesk/gui.json`；配对凭据在 `~/.pocketdesk/secret.json`

## 安全说明

- 所有流量仅在本机与手机之间传输，不经过任何第三方服务器
- 配对码错误尝试有限流；令牌随机生成，每次重置配对全部失效
- 电脑端可以随时「紧急停止」或单独断开任意设备；关闭「允许手机控制」后所有输入指令被拒绝
- 请勿在不受信任的公共 Wi‑Fi 中使用

## 测试

```bash
py -3.12 tests/smoke_test.py --port 8788   # 接口冒烟测试
py -3.12 tests/test_copy_btn.py            # GUI 离屏测试（QT_QPA_PLATFORM=offscreen）
```

## License

[MIT](LICENSE)
