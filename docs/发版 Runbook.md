# PocketDesk 发版 Runbook

> 发版当天照着勾的操作清单。目标是「版本一可见，8 个包必定齐全且签名正确」。
> 随代码维护、随仓库开源（位于 `docs/`）。CI 全流程在 `.github/workflows/release.yml`。

---

## 1. 发版前检查（T-1 天 / 当天上午）

- [ ] **CHANGELOG.md 写好当前版本段落**，格式严格为：
      ```
      ## vX.Y.Z — YYYY-MM-DD
      ### 新功能 / 改进 / 修复
      - …
      ```
      CI 按 `## v<版本号>` 精确匹配；写错格式 → Release 正文截取为空。
- [ ] **版本号三处一致**：
      - 仓库根 `VERSION`（如 `1.0.47`）
      - `mobile/android/app/build.gradle` 的 `versionCode` / `versionName`（当前 10053 / 1.0.53，发版同步升）
      - CHANGELOG 顶部版本号
- [ ] **CI 守卫已满足**：`release.yml` 的 `verify-version` job 会比对 `VERSION` 与 tag，不一致直接失败。
- [ ] **本地冒烟**：`python tests/smoke_test.py --port 18788`（服务先起）；GUI 离屏测试 `test_copy_btn.py` / `test_fix_dialog.py` 等。
- [ ] **回归验收**：按《回归验收清单.md》过一遍关键路径（尤其签名、互传双向、更新安装）。
- [ ] **签名密钥就绪**：确认 GitHub Secrets 中 `PD_ANDROID_KEYSTORE_B64`、`PD_ANDROID_STORE_PASSWORD`、`PD_ANDROID_KEY_PASSWORD` 有效（缺失会让 CI 产出 debug 签名包并拒绝发布）。
- [ ] **无未提交的文档/代码遗漏**：`git status` 干净。`docs/` 下的文档与代码一并提交，随仓库开源。

---

## 2. 打 tag 触发 CI

```bash
git tag v1.0.47
git push origin v1.0.47
```

- 只推 `v*` 标签会触发发布 workflow。
- 推之前再确认一次 `VERSION` —— 一旦 tag 推出去，`verify-version` 失败就得删 tag 重打。

### CI 流水线阶段（自动）

```mermaid
flowchart LR
    A["verify-version<br/>VERSION==tag"] --> B["build-pc-win64"]
    A --> C["build-pc-win7-64"]
    A --> D["build-pc-win7-32"]
    A --> E["build-android<br/>签名指纹校验"]
    A --> M["build-macos<br/>.app → .dmg"]
    B & C & D & E & M --> F["release: 建草稿"]
    F --> G["上传 8 资产"]
    G --> H{"资产数>=8?"}
    H -->|是| I["转正式 + --latest"]
    H -->|否| J["失败，保持草稿"]
```

- **五个构建并行**：PC 三架构 + Android + macOS（`macos-latest`，Python 3.12 + PySide6 + qrcode + Pillow + PyInstaller）。PC 用 `PD_SKIP_BUMP=1`（不递增版本，以 tag 为准）+ `PD_RELEASE=1`（正式包，无 beta 标记）。
- **macOS**：`macos-latest` 当前为 arm64 运行器、PySide6 6.12 轮子要求 macOS 14+，产物仅支持 Apple 芯片且最低 macOS 14（不支持 Intel）；`pc/build_mac.py` → `iconutil` 生成 `app.icns` → PyInstaller `--onedir --windowed --icon app.icns --osx-bundle-identifier com.pocketdesk.app` 产出 `dist/PocketDesk.app` → ad-hoc `codesign --force --deep --sign -` → `hdiutil create` 打 `PocketDesk-v<版本>-macos.dmg`。无 Apple Developer ID 签名与公证，macOS 15+ 用户首次打开需在「系统设置 → 隐私与安全性 → 安全性」点「仍要打开」（详见《故障排查手册》§4.7）；要彻底消除该提示需接入 Developer ID 签名 + 公证（notarytool）。
- **Android**：从 Secret 还原 keystore 到 `$RUNNER_TEMP`，用环境变量指向它；随后 `apksigner verify --print-certs` 校验 SHA‑256 必须等于 `13a609ed75eb434c37c38464f7ca5a5b3aa1804643d1c1d9239de02e5a465e38`，否则构建失败。
- **release job**：先 `gh release create --draft` → `gh release upload` 全部资产 → 校验资产数≥8 → `gh release edit --draft=false --latest`。草稿阶段不进 `/releases/latest` 与 `releases.atom`，客户端看不到半成品。
- **一个仓库只留一个 latest**：`gh release edit --latest` 会把本版设为最新。

---

## 3. 发布后抽查（转正式后 15 分钟内）

- [ ] **Release 页**：8 个资产齐全，文件名版本号一致，正文含更新日志 + 安装包说明表格（`pc/release_packages.md` 模板由 CI 替换版本号后拼接）。
- [ ] **应用内更新不提前弹**：用一个旧版客户端检查更新，确认看到的是本版且资产能下载（不是 404）。
- [ ] **APK 验签**：下载 Release 里的 APK 跑 `apksigner verify --print-certs`，指纹与上面一致；装机覆盖旧版能成功（不报 -7）。
- [ ] **PC 安装包**：至少装一个架构（win64 安装版），确认自更新链路 `update.log` 正常、界面无 BETA 标记。
- [ ] **macOS 包**：下载 `PocketDesk-v<版本>-macos.dmg`，挂载后把 PocketDesk.app 拖入「应用程序」，首次打开按提示授权辅助功能与屏幕录制；确认能配对、能看到画面、能点准、开关开机自启写 `~/Library/LaunchAgents/com.pocketdesk.app.plist`；有旧版时在应用内检查更新能下载并打开新 dmg。
- [ ] **版本号**：App「我的」页 / PC「关于」显示正确版本，无 `-beta` 后缀。

---

## 4. 回滚预案

> 发布后发现严重问题（装不上 / 控制失效 / 签名错）时的处理顺序。

### 4.1 判断能否"只修不回滚"

- 若问题只在某一端/某一包：可补发一个修订版（如 v1.0.47 → v1.0.47.1），走完整 CI 流程，不必删旧 Release。
- 若问题是**签名错 / 全员装不上**：必须回滚。

### 4.2 回滚步骤

1. **停止扩散**：把有问题的 Release 改回草稿（`gh release edit <tag> --draft`），使其退出 latest/atom，客户端不再检测到。
   - 注意：已下载安装的客户端不会自动降级，只能靠下一版修复。
2. **恢复 latest**：把上一个好版本重新设为 latest：
   ```bash
   gh release edit v<上一个好版本> --latest
   ```
3. **回退代码与版本**：在 `main` 上 revert 引入问题的提交；把 `VERSION` / `build.gradle` 改回上一个版本号（或升到修订版号）。
4. **重新发版**：修好后按第 1–3 节重走完整流程。
5. **公告**：若用户已大量升级，在 CHANGELOG / Release 正文说明问题与修复版本。

### 4.3 回滚禁忌

- **不要**直接删除 Release 资产再重传同名文件——客户端可能已缓存旧文件大小/ETag，会出现下载校验失败。
- **不要**用临时/调试密钥重签——会导致所有用户无法覆盖升级，比原问题更严重。
- **不要**修改 `.gitignore` 试图把 keystore/APK 提交进仓库（密钥与产物永远不入库）。

---

## 5. 版本号与渠道速查

| 项 | 位置 | 规则 |
|---|---|---|
| 版本号源 | 仓库根 `VERSION` | 本地 `build_pc.py` 每次 +1；CI `PD_SKIP_BUMP=1` 跳过 |
| Android 版本 | `build.gradle` 的 `versionCode`/`versionName` | 发版手动升 |
| 渠道 | `PD_RELEASE=1` → release；否则 beta | 临时 `channel.txt` 打进包内，不落仓库 |
| beta 标记 | 本地包版本名 `-beta` + BETA 角标 | CI 正式包无标记 |
| 8 个包 | win64 / win7-64 / win7-32 各安装版+免安装版 + macOS dmg + Android APK | Windows 安装版才自更新，免安装版引导手动下载，macOS 拖入「应用程序」升级 |

---

## 6. 一页 Checklist（打印版）

```
发版前：
  □ CHANGELOG 写好（## vX.Y.Z — 日期）
  □ VERSION / build.gradle / CHANGELOG 三处一致
  □ 冒烟 + 回归验收通过
  □ 签名 Secrets 有效
  □ git status 干净（含 docs 文档）
触发：
  □ git tag vX.Y.Z && git push origin vX.Y.Z
CI 后：
  □ Release 8 资产齐全、正文正确
  □ APK 验签指纹 13a609ed…e38
  □ macOS dmg 可挂载、能拖入应用程序打开
  □ 装一个安装版验自更新、无 BETA
  □ 旧客户端检查更新不报 404
出问题：
  □ 改回草稿 → 恢复上一版 latest → revert → 修好重发
```
