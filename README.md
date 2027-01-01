# PocketDesk · 掌中桌面

用手机控制电脑。电脑端是深色卡片风格的桌面软件（PySide6 / PySide2 双兼容，支持 Win7~Win11 与 macOS 14+（Apple 芯片）），手机端是真正可安装的 APK（Android WebView，兼容 Android 5.0+）；两端通过同一 Wi‑Fi 局域网直连，**不经过任何外部服务器**。

## 界面预览

电脑端（总览 / 连接与安全 / 设置）：

<p align="center">
  <img src="docs/screenshots/pc-overview.png" width="49%" alt="电脑端总览页：配对码、访问地址与二维码" />
  <img src="docs/screenshots/pc-security.png" width="49%" alt="电脑端连接与安全页：在线设备与控制权限" />
</p>
<p align="center">
  <img src="docs/screenshots/pc-settings.png" width="70%" alt="电脑端设置页：端口、文件传输与自定义打开程序" />
</p>

手机端（首页设备列表 / 触控板 / 快捷操作 / 长按替换 / 远程屏幕 / 我的）：

<p align="center">
  <img src="docs/screenshots/mobile-home.png" width="26%" alt="手机端首页：设备列表与在线状态" />
  <img src="docs/screenshots/mobile-touch.png" width="26%" alt="手机端触控板" />
  <img src="docs/screenshots/mobile-quick.png" width="26%" alt="手机端快捷操作：锁屏 / 关机 / 休眠排第一行" />
</p>
<p align="center">
  <img src="docs/screenshots/mobile-pick.png" width="26%" alt="长按任意格子替换快捷操作" />
  <img src="docs/screenshots/mobile-screen.png" width="26%" alt="手机端远程屏幕" />
  <img src="docs/screenshots/mobile-mine.png" width="26%" alt="我的页：版本号与运行日志" />
</p>

## 特性

- **触摸板**：单指移动光标、轻点左键、双指滑动滚动、双指轻点右键、长按拖动；独立滚动条与左右中键
- **键盘**：发送中文/emoji 文本（系统 Unicode 输入），常用按键与 Ctrl/Alt/Shift/Win 组合键
- **快捷操作**：默认 12 格——锁屏 / 关机 / 休眠（会断连的排第一行）、显示桌面、任务视图、任务管理器、切换窗口、截屏、搜索、静音、音量±；**长按任意格子可替换成别的操作**（内置 15 个操作，含播放/暂停、上一曲/下一曲，不能换成同一个，配置按格子记在本机，可一键恢复默认）。锁屏 / 关机 / 休眠 这类会让控制断开或电脑离线的操作，点击后先弹二次确认，关机/休眠下发后不再疯狂重连；支持自定义打开程序（自动扫描已安装程序，带图标，点击即在电脑上启动）
- **远程屏幕**：查看电脑画面，轻点定位并单击；全屏查看铺满手机屏幕，全屏内**单击即定位并左键点击**、长按拖动、双指捏合缩放 100%~400%、放大后单指拖动平移，点击位置精确映射回电脑；右上角 HUD 可展开「快捷」操作（任务视图/切换窗口/显示桌面/任务管理器/搜索/截屏，默认隐藏）与「输入」文字条（支持中文/emoji 直接发到电脑）；分辨率可选 480p/720p/1080p/2K
- **文件传输**：手机向电脑上传文件，可设置接收确认或自动接收
- **手机互传**（AirDrop 风格）：「我的」页进入互传，进入即雷达扫描发现同一 Wi‑Fi 下其他 PocketDesk 手机；点选设备后可投送**文本**或**文件**，对方弹卡片确认接收。文本在对方屏幕以文本框显示并可一键复制到剪贴板；文件保存到「下载/PocketDesk」。「历史」页以三行卡片记录所有接收内容（类型图标 + 文件名/文本摘要、类型·大小、时间·来源），支持单个删除与长按多选批量删除（文件同步删除）（不依赖电脑或外部服务器）
- **安全**：6 位配对码 + 随机令牌鉴权，错误尝试限流；同一设备重复连接自动去重；手机端和电脑端都能紧急停止；电脑端可查看在线设备并强制断开
- **局域网自动发现**：UDP 广播发现电脑，无需手动输入地址（也可扫码/手动添加）。电脑有多张网卡时（如以太网 + Wi‑Fi 分属不同网段），应答会按请求方所在 /24 网段重排，手机端也按自身网段优先，避免默认选中连不上的那张网卡
- **应用内更新**：安装版电脑端与手机 App 都支持检查更新并展示更新日志，一键下载升级；免安装版引导到发布页手动下载；macOS 下载 `.dmg` 并打开，拖入「应用程序」完成升级；更新源为 GitHub Releases
- **开机自启动（可配置）**：电脑端设置页或安装向导可开启「开机自动启动」，登录系统后自动运行并开启服务（窗口最小化）；Windows 写当前用户 `Run` 启动项、macOS 写 `~/Library/LaunchAgents`，均无需管理员权限；升级/移动后自动修正路径
- **macOS 原生支持**：同一套代码按平台切换后端——输入注入用 Quartz `CGEvent`（中文/emoji 走 Unicode 事件）、抓屏用系统 `screencapture`（Retina 屏缩回点坐标保证点击 1:1）、开机自启用 LaunchAgent、单实例用文件锁 + 本地 IPC；首次使用按设置页提示授予「辅助功能」与「屏幕录制」权限

## 下载安装

到 [Releases](https://github.com/jycao2/pocketdesk/releases) 下载对应安装包（每次发布 8 个包，版本号一致）：

| 包 | 文件 | 系统要求 | 说明 |
|---|---|---|---|
| 电脑端安装版（推荐） | `PocketDesk-v*.*.*-win64-setup.exe` | Windows 10 / 11 64 位 | 安装到用户目录，带桌面快捷方式与卸载项，**支持应用内自动更新** |
| 电脑端免安装版 | `PocketDesk-v*.*.*-win64.exe` | Windows 10 / 11 64 位 | 单文件绿色版，双击即用；**不自动替换**，更新时跳转发布页手动下载 |
| 电脑端 Win7 64 位安装版 | `PocketDesk-v*.*.*-win7-64-setup.exe` | Windows 7 / 8 / 8.1 64 位 | 安装版，**支持应用内自动更新** |
| 电脑端 Win7 64 位免安装 | `PocketDesk-v*.*.*-win7-64.exe` | Windows 7 / 8 / 8.1 64 位 | 单文件绿色版 |
| 电脑端 Win7 32 位安装版 | `PocketDesk-v*.*.*-win7-32-setup.exe` | Windows 7 / 8 / 8.1 32 位（也兼容 64 位系统） | 安装版，**支持应用内自动更新** |
| 电脑端 Win7 32 位免安装 | `PocketDesk-v*.*.*-win7-32.exe` | Windows 7 / 8 / 8.1 32 位（也兼容 64 位系统） | 单文件绿色版 |
| 电脑端 macOS 版 | `PocketDesk-v*.*.*-macos.dmg` | macOS 14+（Apple 芯片 / arm64） | 打开 dmg 拖入「应用程序」；首次打开需按提示授予辅助功能与屏幕录制；更新时下载 dmg 并打开，拖入覆盖即可 |
| 手机端 | `PocketDesk-v*.*.*-android.apk` | Android 5.0+ | 安装时允许「未知来源」即可 |

> Win7/8 包基于 Qt 5（PySide2）构建；Win10 及以上请优先使用 `win64` 包（Qt 6，性能与渲染更好）。
> macOS 版未做 Apple Developer ID 签名与公证，首次打开若提示「Apple 无法验证"PocketDesk"是否包含可能危害 Mac 安全的软件」，请按下方常见问题在「系统设置 → 隐私与安全性 → 安全性」点「仍要打开」（macOS 15+ 右键打开通常无效）。
> 「应用内自动更新」只在 Windows **安装版**可用：安装版启动时自动检查新版本，确认后自动下载并替换重启；免安装版为避免自替换受中文路径/杀软干扰，只提供「检查更新 → 打开发布页」手动下载；macOS 下载 dmg 并打开，由用户拖入「应用程序」（不做运行中 .app 自替换）。

**更新方式**：**安装版**电脑端启动时自动检查新版本（设置页也可手动「检查更新」），弹窗内直接展示更新日志，确认后自动下载并替换重启；**免安装版**检查到新版本后跳转发布页手动下载覆盖（不自替换，避免中文路径/杀软干扰）；**macOS** 下载 dmg 到「下载」并自动打开，拖入「应用程序」覆盖。手机 App 启动时自动检查新版本、「我的」页点版本号可手动检查，新版本 APK 直接从 GitHub Releases 下载安装（不依赖电脑在线）。

每次发布的更新内容维护在 [CHANGELOG.md](CHANGELOG.md)，发布时自动生成 Release 说明，应用内弹窗展示的就是这份内容。Release 正文除更新日志外，还会自动追加一张「安装包说明」表格（左列包名、右列适用的系统 / 用途 / 更新方式），表格模板在 `pc/release_packages.md`，由 CI 在发版时替换版本号后拼接；表格只出现在 Release 页，应用内弹窗会自动过滤掉。

**升级失败怎么报障**：安装版自更新会在 `%LOCALAPPDATA%\PocketDesk\update\update.log` 逐条记录「开始 → 改名备份 → 拷入新版 → 拉起新进程」，任何一步失败都会回滚旧版并在弹窗里给出原因（被占用 / 无权限 / 包损坏）。遇到升级问题把这个日志发出来即可定位。

## 工作原理

- 电脑端：`pc/server/` 用 Python 标准库实现 HTTP/WebSocket 服务（默认端口 `18788`，可在设置中修改；端口被占用且未手动指定过时会自动顺延一个空闲口），`input_ctl.py` 在 Windows 用 user32 `SendInput`、在 macOS 用 Quartz `CGEvent`（纯 ctypes）注入鼠标键盘，`screen.py` 在 Windows 用 Pillow `ImageGrab`、在 macOS 用系统 `screencapture` 抓屏经 JPEG 压缩下发；UDP `8790` 广播用于局域网发现
- 手机端：`mobile/web/index.html` 单文件页面由电脑端托管，Android WebView 加载；`MainActivity.java` 承载原生壳（首页设备列表，带在线状态探测 / 我的 / 添加设备 + 底部导航）、扫码、连接预探测、GitHub 检查更新（DownloadManager 下载 → 下载完自动拉起系统安装器）、运行日志（按天落盘 → 保存到手机下载目录并显示路径）、缓存统计与清理、全屏
- 手机互传：`TransferService.java` 常驻前台服务，UDP `8792` 广播发现同类设备、HTTP `8793` 提供 ping/offer/status/upload 接口（offer 带 `kind=text|file`）；发送方 offer 后轮询 status，接收方弹卡确认后上传；文本存 `SharedPreferences` 接收历史（key `history`），文件落盘并把完整路径写入历史，删除时按路径同步删文件。雷达发现页进入自动扫描，通知栏提醒后台可收
- 互传的边界处理：**发现**每轮广播 `255.255.255.255` 加各网卡子网广播、每秒重播（丢包可补），UDP/HTTP 循环遇到异常不再永久退出而是自动重建监听，另有 8 秒环回自检看门狗（socket 还在但不收包时主动重建）、Wi‑Fi 变化自动重建，扫描与监听都持组播锁（否则会出现「我能搜到他、他搜不到我」的单向不可见）；扫描结果为空时保留上次发现的设备，不清空列表和已选目标。**接收**用声明长度校验实际收到的字节数，对方中途退出/断网只报失败、不落半截文件；离开应用（回桌面/切走/退出）时未确认的接收请求立即回绝，发送方马上得到「拒绝或已取消」，不用干等 3 分钟，已经开始传输的由前台服务继续收完并发通知。**页面**输入框高度自适应、按钮固定在键盘上方（之前键盘一弹「投送」就被挤出屏幕点不到），扫描结束不清空已选设备；发送结果只在用户还停留在投送页时才回跳。**崩溃与报错**统一写进手机外部私有目录 `logs/pocketdesk-YYYY-MM-DD.log`：按天分段、单文件满 512KB 滚动，最多保留 7 天 / 10 个文件 / 4MB；崩溃后下次启动弹框显示堆栈（可复制、可保存），日常也可在「我的 → 运行日志」看到占用与最近崩溃时间；点「保存到手机」把最近 7 天日志合并成一个 txt 存进手机「下载/PocketDesk」，弹窗直接显示文件名与完整路径（可复制、可直接分享给开发者），也支持清空。**应用内更新**下载完成由广播 + 轮询双通道检测（DownloadManager 广播在部分 ROM 会收不到），前台直接弹安装器、后台发通知并在回到前台时自动续装；安装走 `ACTION_VIEW` + `FileProvider`，并对安装器包名显式 `grantUriPermission`——小米等国产 ROM 的安装器在独立进程里读文件，不显式授权会表现为「下载完不弹安装界面」，会话安装（PackageInstaller）作为兜底
- 鉴权：首次连接输入 6 位配对码换取随机令牌，此后所有请求携带令牌；配对信息保存在 `~/.pocketdesk/secret.json`。首次配对需电脑端弹窗确认（显示设备型号与 IP）：`POST /api/pair` 校验配对码后**立即返回 ticket**，手机轮询 `GET /api/pair/status?ticket=` 取结果（pending / approved 带 token / denied / expired / timeout），确认在后台线程完成——避免「等用户走到电脑点允许」期间 HTTP 长阻塞被移动网络 NAT 回收导致的连接失败。**超时（电脑端 90 秒未点）与「用户拒绝」是两种状态**，手机端分别提示「电脑端未及时确认，请重试」和「电脑端已拒绝本次配对」，不再把没点到当成被拒绝。配对页提示与失败文案按场景区分：hostname 是 IPv6 字面地址时提示公网可达（防火墙/端口映射），否则提示同一 Wi-Fi
- 手机端弹窗样式规范（统一）：所有自定义弹窗（确认 / 文本查看 / 接收 / 更新提示）走同一套深色 Material 风格——背景 `bg_card`（#151f34 底 + #2a3859 描边 + 18dp 圆角，窗口透明）、标题 16sp 粗体 #E9F0FF、正文 14sp #B9C7E4、次按钮 `btn_secondary`「取消」+ 主按钮 `btn_primary`「确定」（青蓝渐变 + 深色字）；窗口宽度统一由 `styleDialogWindow()` 控制（最大 340dp、两侧留边、屏幕居中，禁止撑满全屏）；确认弹窗统一走 `confirmDialog()`，不要用系统默认白底 AlertDialog

## 快速开始

### 直接使用（免构建）

1. 电脑双击 `dist/PocketDesk.exe`（单文件，无需安装 Python），窗口显示 6 位配对码和访问地址
2. 手机安装 `PocketDesk.apk`，首页右下角点 **＋** 添加设备：扫码对准电脑上的二维码，或「自动发现电脑」/ 手动输入地址（如 `http://192.168.1.10:18788`）
3. 连接成功的电脑会保存到首页设备列表（显示电脑名 + **在线/离线状态**，每 8 秒自动探测一次，后台自动暂停），下次轻点即可直连；长按可打开「设备设置」自定义名称或删除（自定义名会被记住，不会被重新连接时上报的电脑名覆盖，名字过长会单行省略）
4. 「我的」页可查看当前版本、点版本号检查更新（启动时也会自动检查），新版本 APK 直接从 GitHub 下载安装；「清理缓存」显示当前缓存大小，二次确认后仅清理应用缓存，互传文件与接收历史保留

> 防火墙放行：右键 `pc/allow_firewall.bat` 以管理员身份运行（按程序放行 TCP/UDP，不限端口，改端口无需重跑）。
>
> 端口被占用：启动失败时「总览 → 手机访问地址」会直接给出方案——如果是另一个 PocketDesk 占着（上次没退干净），提示切到那个窗口或一键换端口；如果是其它程序占用，点「改用 8789 端口启动」自动换到空闲端口，或「去设置改端口」手动指定（`设置 → 监听端口`，1024-65535，改完点「启动服务」生效，占用情况会即时提示）。换端口后手机端重新「自动发现电脑」或重新扫码即可，旧地址失效。UDP `8790` 是固定的发现端口，不随监听端口变化。

### 从源码构建

PC 端主包需要 **Python 3.12 + PySide6 + qrcode + Pillow + PyInstaller**：

```bash
pip install PySide6 qrcode pillow pyinstaller
py -3.12 pc/build_pc.py     # 产出 dist/PocketDesk.exe，VERSION 自动 +1
```

> 本地构建默认是 **beta 测试包**：界面版本显示为 `vX.Y.Z-beta`，侧栏与「设置 → 软件更新」标注 BETA。
> 只有 CI 发布构建（`PD_RELEASE=1`）才产出正式包，版本号与界面文案都和原来完全一致，不带任何 beta 标记。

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
python mobile/build_apk.py  # 调用本机 Gradle 构建产出 PocketDesk-beta.apk
```

macOS 包需在 Mac 上（Python 3.12 + PySide6 + qrcode + Pillow + PyInstaller；`iconutil`/`hdiutil`/`codesign` 系统自带）：

```bash
pip install PySide6 qrcode pillow pyinstaller
python3 pc/build_mac.py     # 产出 dist/PocketDesk.app 与 dist/PocketDesk-v<版本>-macos.dmg
```

> 本地构建是 **beta 测试包**：版本名带 `-beta`（如 `1.0.43-beta`），首页标题与「我的」页显示 BETA 角标。
> CI 发布构建（`PD_RELEASE=1`）产出 `PocketDesk.apk`，版本名与界面文案都和原来完全一致，不带任何 beta 标记。

> **签名**：所有包都必须用同一个密钥签名，否则装过旧版的手机无法覆盖安装（安装器报「与已安装应用签名不同」）。
> 密钥放在 `~/.pocketdesk/pocketdesk-release.jks`，密码写 `~/.pocketdesk/android-signing.properties`
> （`storeFile` / `storePassword` / `keyAlias` / `keyPassword`），或改用 `PD_ANDROID_STORE_FILE`、
> `PD_ANDROID_STORE_PASSWORD`、`PD_ANDROID_KEY_ALIAS`、`PD_ANDROID_KEY_PASSWORD` 环境变量。
> 都没有时退回 debug 签名，只能本地调试，产物装不进正式版；CI 会校验签名指纹并在不匹配时直接失败。

图标统一由 `make_icons.py` 生成（PC ico + Android 桌面/自适应图标）。

### 控制台调试模式

```bash
python pc/server/main.py --dry-run          # 只打印指令，不真的操作鼠标键盘
python pc/server/main.py --port 9000        # 改端口
python pc/server/main.py --reset-pair       # 重置配对码
```

## 开发文档

`docs/` 下有一套随代码维护的开发文档，贡献者接手前建议先读：

| 文档 | 适合什么时候看 |
|---|---|
| [技术设计文档](docs/技术设计文档.md) | 想理解架构、模块职责、关键设计决策（为什么这么设计） |
| [接口与协议参考手册](docs/接口与协议参考手册.md) | 要改/调接口，需要端口、HTTP API、WebSocket 指令、互传协议的精确参数 |
| [新手上手指南](docs/新手上手指南.md) | 第一次接手：环境准备、源码启动、改动定位、打包发版 |
| [故障排查手册](docs/故障排查手册.md) | 遇到诡异问题：按症状查原因、诊断步骤与修复 |
| [发版 Runbook](docs/发版 Runbook.md) | 要发版：发版前检查、8 包验签、发布后抽查、回滚预案 |
| [回归验收清单](docs/回归验收清单.md) | 发版前 / 大改动后的人工验收用例 |
| [UI-交互设计规范](docs/UI-交互设计规范.md) | 改界面：两端配色、弹窗、组件与交互约定 |

这些文档与代码同步更新：**改代码时请按《新手上手指南》第 6 章的对应关系同步相应文档**。

## 项目结构

```
pocketdesk/
├── pc/                        电脑端
│   ├── pc_app.py              GUI（卡片式界面，PySide6/PySide2 双兼容）
│   ├── qt.py                  Qt 绑定兼容层（PySide6 优先，回退 PySide2 支持 Win7）
│   ├── build_pc.py            Windows PyInstaller 打包脚本（VERSION 自动递增）
│   ├── build_mac.py           macOS 打包脚本（.app → ad-hoc 签名 → .dmg，需在 Mac 运行）
│   ├── installer.iss          Inno Setup 安装包脚本（安装版带 installed.flag 启用热更新）
│   ├── installed.flag         安装版标记（仅由安装包写入 exe 同目录）
│   ├── allow_firewall.bat     防火墙放行脚本（exe 内置资源）
│   ├── app.ico                软件图标
│   └── server/
│       ├── main.py            HTTP/WebSocket 服务、UDP 发现、鉴权
│       ├── input_ctl.py       鼠标键盘注入（Windows user32 / macOS Quartz CGEvent）
│       └── screen.py          截屏与分辨率缩放（Windows ImageGrab / macOS screencapture）
├── mobile/                    手机端
│   ├── web/index.html         手机页面（PC 服务端托管，WebView 加载）
│   ├── android/               Android 工程（Java + WebView + 扫码，minSdk 21）
│   └── build_apk.py           Gradle 构建脚本
├── docs/                       开发文档（见上「开发文档」小节）
│   ├── screenshots/           界面截图
│   └── *.md                   7 份技术/设计/上手/排障/发版/验收/UI 规范文档
├── CHANGELOG.md               更新日志（发版前手写，CI 截取为 Release 正文）
├── make_icons.py              图标生成
├── start.bat                  控制台方式启动 PC 端
└── tests/                     冒烟测试与 GUI 离屏测试
```

## 常见问题

- **浏览器提示「通常不会下载 PocketDesk-*.exe」**：这是未签名新软件的正常提示，点 **查看更多 → 保留 → 仍然保留** 即可；若双击时弹出蓝色「Windows 已保护你的电脑」，点 **更多信息 → 仍要运行**。警告会随下载量积累自动消失（一般数周）
- **连不上**：手机和电脑要在同一 Wi‑Fi（不能是访客网络）；公司/酒店网络若开了 AP 隔离，改用手机热点让电脑连接；电脑多网卡时「自动发现」会按手机所在网段优先排序（Wi‑Fi 与以太网不同网段时默认选能连上的那个），也可手动输入电脑端「手机访问地址」里与手机同网段的那条
- **服务已启动但手机找不到**：运行 `pc/allow_firewall.bat`（管理员）；或确认手机/电脑未开 VPN
- **手机互传「我能搜到他，他搜不到我」**：两台手机要在同一 Wi‑Fi 且都停在互传页；若对方是 Android 14 及以上，请确认它已升级到 **v1.0.46** —— v1.0.45 及更早的版本在 Android 14+ 上读取设备名会抛权限异常，导致该机的发现应答和接收接口全部静默失败（端口能连、但不回任何数据），表现就是「别人永远搜不到我、也传不进来」。升级后无需重新配对
- **手机提示「电脑端未及时确认」**：电脑端此时会弹出「配对请求」窗口，90 秒内未点「允许配对」即判为超时（超时与拒绝分开提示），在手机上重新点「连接」再配一次即可
- **Android 安装提示未知来源**：允许「安装未知来源应用」，或数据线连接后 `adb install PocketDesk.apk`；小米/红米等机型在系统安装界面还会多一步「安全提醒 / 未备案提示」，勾选「已了解此应用未经安全检测」后点「继续更新」即可
- **升级时提示「安装失败(-7) / 与已安装应用签名不同」**：v1.0.44 及更早的安装包用的是构建时临时生成的调试签名，每个版本签名都不一样，系统因此拒绝覆盖安装。从 **v1.0.45** 起改用固定签名，**卸载旧版后装一次 v1.0.45**，之后的应用内升级就能正常覆盖（只需这一次）
- **手机端怎么把日志发出来**：App 内「我的 → 运行日志」会显示当前占用与最近崩溃时间，点「保存到手机」把最近 7 天日志合并成一个 txt 存到手机「下载/PocketDesk」（Android 10+ 走 MediaStore，不需要存储权限），弹窗里会显示文件名和完整路径，可复制路径或直接分享给开发者；也可以直接用数据线取 `Android/data/com.pocketdesk.app/files/logs/`
- **公网屏幕帧率低 / 画面滞后**：公网每帧要付一次网络往返，新版已取消固定空等并按实测耗时自动降画质/分辨率（公网默认 720p / 50% 缩放）；想更流畅可在全屏右上角切 480p、屏幕页切 50%，右下角时间旁会显示实时 fps
- **设置保存在哪**：`~/.pocketdesk/gui.json`；配对凭据在 `~/.pocketdesk/secret.json`；开机自启项 Windows 在注册表 `HKCU\Software\Microsoft\Windows\CurrentVersion\Run`（值名 `PocketDesk`），macOS 在 `~/Library/LaunchAgents/com.pocketdesk.app.plist`
- **开机自启没反应**：确认设置页「开机自动启动」为开；安全软件可能拦截启动项；或直接运行 `"<安装目录>\PocketDesk.exe" --boot`（macOS：`/Applications/PocketDesk.app/Contents/MacOS/PocketDesk --boot`）自检（应最小化并自动起服务）。Windows 软件内开关与安装向导勾选项读写同一个注册表值
- **Windows 任务栏显示 Python / .py 图标**：说明当前是源码运行（`python pc_app.py`），Windows 默认沿用解释器或 `.py` 文件关联图标；`main()` 已设 `SetCurrentProcessExplicitAppUserModelID("PocketDesk.Desktop")` 与 `QApplication.setWindowIcon(app.ico)`，任务栏会显示 PocketDesk 图标；发布包 exe 本身也由 `build_pc.py --icon app.ico` 内嵌图标
- **macOS Dock / 访达图标是默认图标**：v1.0.51 的 macOS 打包漏传 `--icon app.icns`，只影响 `.app` 的 Finder/Dock 图标，不影响窗口内图标；重新打包发布后恢复
- **macOS 首次打开提示「Apple 无法验证"PocketDesk"是否包含可能危害 Mac 安全的软件」**：这是 Gatekeeper 拦截未公证应用，不是病毒。macOS 15+ 右键「打开」通常无效：先双击触发提示点「完成」，再到「系统设置 → 隐私与安全性 → 安全性」找到「已阻止 PocketDesk 以保护你的 Mac」点「仍要打开」（首次尝试打开后约 1 小时内有效，超时重新双击触发），再确认「打开」并输入密码即可；更快的办法是挂载 dmg 前先执行 `xattr -dr com.apple.quarantine ~/Downloads/PocketDesk-v*-macos.dmg`（已拖入应用程序则对 `/Applications/PocketDesk.app` 执行），清掉下载隔离属性后即可直接双击打开；若提示已损坏，同样用此命令处理后再打开
- **Windows 画面正常但点击/键盘没反应**：先看手机点屏幕时电脑光标动不动；光标不动时查电脑端日志面板是否出现「Windows SendInput 被系统拒绝（错误码 N）」。错误码 5 表示目标窗口是管理员权限、PocketDesk 是普通权限（UIPI 拦截），以管理员身份运行 PocketDesk 即可；另外确认没误点手机上的「紧急停止」、也不是在远程桌面/锁屏会话中。多显示器由 `MOUSEEVENTF_VIRTUALDESK` 统一到虚拟桌面坐标
- **macOS 手机点不动 / 看不到画面**：画面能看但点击没反应，多半是「辅助功能」未授权（CGEvent 注入会被系统静默丢弃）；到 系统设置 → 隐私与安全性 → 辅助功能 勾选 PocketDesk，看不到画面则另外给「屏幕录制」授权。**授权后必须重启 PocketDesk**；ad-hoc 签名的包更新替换后 TCC 授权可能失效，需在辅助功能里取消勾选再重新勾上。源码运行则给终端授权；设置页可查看两项授权状态并一键打开系统设置，服务端日志也会在未授权时给出告警
- **macOS 首次连接没反应**：系统会弹「允许传入网络连接」，点「允许」；误点拒绝可在 系统设置 → 网络 → 防火墙 放行

## 安全说明

- 所有流量仅在本机与手机之间传输，不经过任何第三方服务器
- 配对码错误尝试有限流；令牌随机生成，每次重置配对全部失效
- 电脑端可以随时「紧急停止」或单独断开任意设备；关闭「允许手机控制」后所有输入指令被拒绝
- 请勿在不受信任的公共 Wi‑Fi 中使用

## 测试

```bash
py -3.12 tests/smoke_test.py --port 18788  # 接口冒烟测试
py -3.12 tests/test_copy_btn.py            # GUI 离屏测试（QT_QPA_PLATFORM=offscreen）
```

## License

[MIT](LICENSE)
