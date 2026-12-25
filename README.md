# 应用同步 / AppSync

> **中文**：局域网多设备应用同步工具。在主设备上勾选已更新的应用，即可通过 ADB 推送至其他设备；
> 也可对比版本差异，将目标设备上较新的应用反向拉回本机。无需 root、账号或公网连接，应用安装包始终保留在用户自己的设备上。
>
> **English**: LAN app sync across multiple Android devices over ADB. Pick updated apps on the
> source phone and push them to other devices in one tap, or diff and pull newer apps back.
> No root, no account, no cloud — your APKs stay on your own devices.

---

## 中文

### 概述

多台设备安装了相同的应用时，主设备更新后，其他设备仍需逐台手动更新。AppSync
用于解决这一问题：**主设备完成更新后，打开 AppSync 即可选择需要同步更新的应用，并推送至其他设备**。

本项目采用局域网直连方式，不采用云同步：应用安装包保留在用户自己的设备上，不占用公网带宽，无需账号，也不依赖第三方服务。

### 功能一览

- **多语言**：界面支持英文（默认）、简体中文、繁体中文，可在设置中切换（默认跟随系统）。

- **应用页**：列出已安装应用（第三方、系统或全部），显示版本号与体积；支持搜索与全选；
  选择目标设备后即可一键推送，同步过程中可停止（停止将中断当前传输，已完成记录予以保留）。
  发送时显示**字节级进度**（已发送 MB / 总 MB、百分比、速度与剩余时间，发送完成后切换为「目标设备安装中」），
  通知栏同步显示进度；向多台设备推送时**并发 2 路**。
- **待同步收件箱**（位于应用页顶部）：点击「检查待同步」后，自动对比全部已启用设备，
  汇总本机版本较新或目标设备未安装的应用及其目标设备，可一键仅推送待更新应用；
  不希望推送的应用可加入忽略名单（长按应用即可忽略；全选与一键同步时自动跳过，名单持久保存且可清空）。
- **同步前预检**：推送前批量获取目标设备的应用版本信息，版本相同或目标设备版本更高时自动跳过并标注；
  预先检查 ABI 分包、密度分包、剩余空间与签名一致性，无法获取相关信息时不阻断同步。
  APK 直接传输源文件、无需预先拷贝（源文件不可读时才回退为拷贝方式，并预先检查本机剩余空间）。
- **设备页**：支持手动添加设备（填写 IP 地址与端口）；按网卡的实际子网（prefixLength）扫描同一 Wi-Fi 网段内已开启 ADB 端口的设备（大网段设有扫描上限），并**逐台验证 ADB 可用性**
  （标注「✓ 可用」或「✗ 不可连接」，显示设备销售名称与 Android 版本，可一键添加全部可用设备）；Android 11 及更高版本
  可扫描「无线调试配对二维码」自动配对；设备支持修改名称、IP 地址与端口；「测试连接」将读取
  目标设备的销售名称（如 `ro.product.marketname`）并自动显示在设备卡片上；连接成功时记录设备的
  稳定身份标识（android_id 或序列号），无线调试端口变化后，点击「测试连接」即可通过 mDNS 自动重新发现新端口。
  - **热点 IP 地址引导**：设备页顶部卡片显示本机 Wi-Fi IP 地址与网关地址（连接目标设备热点时，网关即为目标设备的 IP 地址），
    可一键「将网关添加为设备」，并提供「如何查询目标设备 IP 地址？」图解对话框（设置 → WLAN → 热点详情 → 网关）。
  - **虚拟网卡识别**：代理 TUN 或 VPN 处于启用状态（本机地址为 198.18.x.x 虚拟地址）时，扫描前将弹出对话框提醒，
    建议关闭代理；也可选择「仍然扫描（尝试绕过）」，绑定实际 Wi-Fi 网卡直连局域网（不保证所有代理均会放行）。
- **对比页**：读取目标设备的第三方应用版本，并与本机逐项对比（本机版本较新、仅本机安装、目标设备版本较新、
  仅目标设备安装）；顶部搜索框可按应用名称或包名过滤，筛选标签仅勾选搜索结果中的对应项，并可一键勾选某一类差异，
  **已勾选项自动排列至列表顶部，列表同时滚动至顶部**；
  支持推送与反向拉回（通过目标设备的 `pm path` 拉取 APK 后安装至本机：本机已完成无线调试自配对时经本机 ADB 静默安装，未配对时交由系统安装器逐个确认）。
- **历史页**：记录每次推送与拉回的结果及中文失败原因，最多保留 500 条。
- **设置**：主题可选择跟随系统、浅色或深色；提供使用引导页与诊断功能（运行日志查看、筛选与导出）；**Agent 外部接口**（局域网 HTTP 服务，供外部 AI Agent 调用同步能力，详见 [AGENT_API.md](AGENT_API.md)）；**手机本地 CLI**（`cli/appsync`，可在 Termux 中通过命令行完成全部操作，见 [CLI.md](CLI.md)）；**关于**（项目主页 https://github.com/K-S-D-M/app-sync 与「检查更新」；联网对比 GitHub Releases 最新版本，发现新版本后可直接在应用内下载安装，或前往发布页手动下载；检查与下载均支持 GitHub 直连，并可在失败时自动回退至国内镜像）。
- **同步期间保持运行**：同步与拉回期间启动前台服务（通知栏显示进度），并启用 WakeLock 与 Wi-Fi 锁，
  同时保持主设备屏幕常亮，切换至后台或息屏均不会中断安装。

### 工作方式

1. 在主设备上打开 AppSync，勾选待推送的应用并选择目标设备；
2. 目标设备应预先启用 ADB（执行 `adb tcpip 5555`，或在 Android 11 及更高版本上开启无线调试并已在 AppSync 中完成配对）；
3. AppSync 使用内置 ADB 客户端（dadb，纯 Kotlin 实现，无需 adb 二进制文件）将 APK 推送至目标设备并安装：
   - 单个 APK：`cmd package install -S <大小> -r`；
   - split APK：`install-create` → `install-write`（逐个流式写入）→ `install-commit`，
     并读取实际错误信息文本，用于归类失败原因（签名不一致、版本降级、空间不足、ABI 不兼容等）；
4. 每次安装结果均写入「历史」；出现签名冲突时可选择「卸载并重新安装」（**将清空目标设备上该应用的数据**，
   对话框中设有明确警告，**30 秒内未确认则默认跳过重新安装**，不改动目标设备上的原有应用，也不影响其他设备的同步）；
5. 对比页支持反向拉回：本机通过目标设备的 `pm path` 获取 APK 路径并拉取 APK（含 split APK）。
   在「设置 → 拉回静默安装」中用系统无线调试配对码将本机与自身配对一次后，拉回经本机 ADB 静默安装，
   不再逐个弹出确认对话框；未配对或本机 ADB 不可达时回退至系统 `PackageInstaller`，由系统对话框确认安装。
   拉回时本机已有同包名不同签名版本将提示签名冲突，可选择「卸载并重新安装」（**将清空本机上该应用的数据**，
   已自配对时静默完成，未自配对时经系统卸载界面后自动继续安装）或「保留本机版本」；批量拉回中单个冲突不中断其余应用。

> 注意：`-r` 仅支持覆盖安装，**不支持降级安装**（系统返回 `INSTALL_FAILED_VERSION_DOWNGRADE`）；
> 如需降级，必须先卸载目标设备上的应用再重新安装，原有数据将被清空。

### ADB 密钥与安全

- **ADB 密钥不再打包至 APK 中**：首次启动时在设备本地随机生成 RSA 2048 密钥对
  （`filesDir/adbkey/`），并据此生成自签 X.509 证书，供无线调试配对使用。
- 旧版本（≤ v1.6.3）曾将固定私钥置于 `assets/adbkey/` 并提交至公开仓库，相当于公开的后门。
  升级至 v1.7.0 后，首次启动将自动**作废旧密钥并重新生成**：目标设备需要重新进行二维码配对，
  或重新确认「允许 USB 调试」。
- 如目标设备曾与旧版本配对，建议在该设备上重置无线调试并清除已授权的 ADB 密钥，
  以确保旧公钥不再受信任。
- ADB 连接本身采用局域网明文 TCP（`adb tcpip` 的固有特性），仅应在可信 Wi-Fi 网络下使用。
- Agent HTTP 接口的全部调用（包括本机回环调用）均必须携带 Bearer Token，不接受通过 URL 参数传递 Token；全量同步必须显式确认。应用内更新下载完成后，将校验更新日志末尾声明的 SHA-256 以及包名、版本与签名；无法解析哈希时拒绝自动安装。

### 重新连接条件

- 目标设备重启后，`adbd` 不再监听 TCP 端口：Android 11 及更高版本需重新开启无线调试，并使用 AppSync 扫码连接；
  Android 10 及更早版本需在电脑上重新执行 `adb tcpip 5555`。
- Android 11 及更高版本的无线调试连接端口为随机高位端口，关闭并重新开启无线调试后端口将发生变化，
  可通过「二维码配对」或「扫描」重新发现端口。
- 配对成功但提示未找到连接端口时，应确认目标设备停留在「无线调试」页面并保持亮屏，然后重新扫码。

### 构建

- GitHub Actions 自动构建（`.github/workflows/build.yml`）：先运行单元测试，再构建 Release 安装包，
  产物附带 `SHA256SUMS.txt`，位于 Actions 构建产物（Artifacts）中。
- 本地构建（Windows、macOS 或 Linux）：
  - `./gradlew assembleDebug`（Windows：`gradlew.bat assembleDebug`）
  - `./gradlew testDebugUnitTest`：运行纯 JVM 单元测试（差异对比、失败归类、二维码解析、
    SPAKE2 自检与自签证书生成）
  - 构建 Release 安装包需要设置环境变量：`KEYSTORE_FILE`、`KEYSTORE_PASSWORD`、`KEY_ALIAS`、`KEY_PASSWORD`；
    未设置时不会静默回退至 Debug 签名，而是直接报告错误。
- minSdk 26、targetSdk 35、JVM 17；Release 构建启用 R8 与资源压缩，仅打包 `arm64-v8a` ABI（约 4.2 MB）。
- 所需权限：相机（扫描配对二维码）、通知（Android 13 及更高版本的进度与失败提醒）、前台服务（dataSync）、
  WakeLock、安装未知应用（应用内检查更新）；局域网扫描与同步不依赖公网，仅检查更新时访问 GitHub Releases。本应用不申请定位权限。

### 文档与 CLI 同步约定

> 每次更新功能、设置或接口时，必须同步更新对应文档与命令行工具，详见 [AGENT_API.md](AGENT_API.md) 第 2.7 节。
> 新增设置项时，应同步更新 `cli/appsync` 的 `settings` 子命令、`CLI.md` 与 `AGENT_API.md`；新增接口时，应同步更新 `AGENT_API.md` 与 `CLI.md`。
>
> **分支约定**：仓库采用 `main` 单主干模式（无 `dev` 分支）；文档类改动可直接合入 `main`，功能与代码改动经确认后构建发布，GitHub Actions 仅监听 `main` 分支。

### 目录结构

```
app/src/main/java/com/lh/appsync/
  ui/MainActivity.kt       入口与 AppRoot 导航
  ui/AppsTab.kt            应用页（含待同步收件箱、字节进度卡片）
  ui/DevicesTab.kt         设备页（扫描、配对与管理）
  ui/SettingsTab.kt        历史与设置（含检查更新）
  ui/SyncViewModel.kt      状态与流程调度
  sync/SyncEngine.kt         同步编排（预检、直接传输、并发安装与记录），停止时中断传输并保留已完成记录
  sync/SyncCoordinator.kt    全局同步锁与停止标记（UI 与 Agent 共用）
  agent/HttpRequest.kt        Agent HTTP 字节级请求解析、鉴权与限速
  sync/TransferProgress.kt   字节进度、预检判定、网段与端口解析（纯逻辑）
  sync/SyncService.kt        同步期间的前台服务（通知、WakeLock 与 Wi-Fi 锁）
  sync/LocalInstaller.kt     本机安装器（拉回后提交系统安装会话）
  data/AppScanner2.kt        扫描本机已安装应用
  sync/ApkExtractor.kt       提取 APK（含 split APK）
  adb/AdbClient.kt          dadb 封装（含 split APK 安装的实际错误信息回传）
  adb/AdbKeyAssets.kt       ADB 密钥管理（运行时生成、旧密钥作废）
  adb/AdbCert.kt            自签名 X.509 证书生成器（纯 JVM）
  adb/AdbMdns.kt            mDNS 发现无线调试配对与连接端口
  adb/SelfAdb.kt            本机自连 ADB 发现（拉回静默安装）
  adb/WirelessPairing.kt    SPAKE2 与 AES-GCM 配对协议
  adb/Spake2.java           Ed25519 群上的 SPAKE2 实现
  adb/WirelessDebugPairing.kt  配对二维码解析
  adb/LanScanner.kt         局域网按 prefixLength 扫描端口（识别虚拟网卡、获取 Wi-Fi 网关、尝试绕过 TUN）
  adb/NetCheck.kt           纯 JVM 判断：198.18.0.0/15 虚拟地址（fake-ip）识别
  ui/CompareScreen.kt      对比页（搜索过滤、一键勾选与已选项置顶）
  ui/QrScanScreen.kt       扫码页
  ui/HelpScreen.kt         使用引导
  data/DeviceCompare.kt      版本差异计算
  data/InstallFailures.kt    ADB 与 pm 错误信息转换为中文原因
  data/DeviceStore.kt        DataStore 持久化（设备、历史与主题）
  data/AppLogger.kt          运行日志（内存环形缓冲与持久化保存，支持导出与清空）
  ui/LogScreen.kt          运行日志查看页（级别筛选、清空与分享）
  agent/AgentApiConfig.kt     Agent 接口配置（开关、端口与 Bearer Token）
  agent/AgentHttpServer.kt    纯 JDK ServerSocket 的局域网 HTTP 服务
  agent/AgentApiService.kt    Agent 接口后台前台服务（保持运行）
  ui/AgentApiSection.kt    设置页 Agent 接口管理区
  data/AppUpdate.kt          项目主页、检查更新（GitHub 直连与镜像回退）及应用内下载安装
  data/Models.kt / Theme.kt / AppFilter.kt / ConflictRegistry.kt /
  sync/InstallResultBus.kt / InstallResultReceiver.kt / SystemNotifier.kt / App.kt
app/src/test/java/com/lh/appsync/   纯 JVM 单元测试（LogicTests 与 SecurityAndProgressTests）
fastlane/metadata/android/   F-Droid 与 IzzyOnDroid 商店资料（中文与英文）
docs/f-droid/          fdroiddata 元数据草稿与上架提交说明
cli/appsync           手机本地 CLI 脚本（Termux 等，覆盖全部操作）
CLI.md                命令行工具说明与命令速查（供外部 Agent 调用）
AGENT_API.md          功能汇总与 Agent 外部接口文档
```

### 第三方库

| 库 | 用途 |
|---|---|
| `dev.mobile:dadb:1.2.9` | 纯 Kotlin ADB 客户端（连接、推送、拉回与安装会话） |
| `androidx.compose.material3` | UI |
| `androidx.datastore` | 设备与历史数据持久化 |
| `org.conscrypt:conscrypt-android` | TLS 1.3 exportKeyingMaterial（无线调试配对） |
| CameraX 与 ZXing | 扫描配对二维码 |

ADB 协议、Sync 协议与安装会话由第三方库提供；本项目实现部分包括编排层、UI、SPAKE2 配对流程与证书生成。

---

## English

### Overview

A LAN app-update pusher for multiple Android devices. Update an app on the source
phone, select it here, and push it to the other phones over ADB; you can also
diff against a target and pull its newer apps back. Everything stays on your
local network — no account, no cloud, no third-party server.

### Highlights

- **Languages**: English (default), Simplified Chinese and Traditional Chinese, switchable in Settings (follows the system by default).
- Application list (third-party, system, or all) with search, select-all, per-device targets,
  and a stop button that interrupts the current transfer and keeps completed history.
- Devices: manual IP:port, LAN scan with per-device ADB availability verification
  (✓ reachable / ✗ unreachable, product marketing name and Android version, one-tap add all
  available), Android 11+ wireless-debugging QR pairing, edit name/IP/port, test connection
  (reads the marketing name). The network card shows the device's Wi-Fi IP and the gateway
  (= the hotspot phone's IP) with one-tap "add gateway as device"; a guide dialog explains
  how to find that IP address. If a VPN or proxy TUN interface is active (virtual-address (fake-ip) range
  198.18.0.0/15), a dialog recommends turning it off and offers an "attempt bypass" scan
  bound to the real Wi-Fi network.
- Compare page: diff by versionCode; a search box filters by app name or package name and
  chips only select matching results; one-tap chips select a category, **checked items
  move to the top of the list and the list scrolls back to the top**; push newer local
  apps or pull newer remote apps back. Pull-back installs silently over this device's own
  wireless-debugging ADB after a one-time self-pairing (Settings → Silent install for
  pull-back); otherwise it falls back to the system installer confirmation dialog.
- Foreground service, WakeLock, and Wi-Fi lock, with keep-screen-on during sync.
- History (max 500), runtime logs (filter / clear / export), theme settings, and an
  on-device Agent HTTP API + local `appsync` CLI covering every operation (see `AGENT_API.md`, `CLI.md`).
- About section: project homepage (https://github.com/K-S-D-M/app-sync) and "Check for
  updates" against GitHub Releases; when a newer version exists, download and install
  directly in-app (or open the release page), with automatic GitHub + China mirror fallback.
- Signature-conflict reinstall dialog auto-skips after 30 seconds if not confirmed (keeps the
  target's existing app untouched).

### ADB keys and security

- The ADB key pair is generated on-device at first launch (`filesDir/adbkey/`) and a
  self-signed X.509 certificate is created from it for wireless-debugging pairing.
  Nothing secret is shipped in the APK.
- Upgrading from ≤ v1.6.3 rotates the old bundled key automatically (the old private
  key was committed to this public repo): re-pair targets once, and consider clearing
  authorized ADB keys / resetting wireless debugging on devices paired with old builds.
- ADB over `tcpip` is plain LAN TCP; only use it on trusted networks.

### Build

- GitHub Actions runs unit tests, builds the release APK and attaches `SHA256SUMS.txt`.
- Local: `./gradlew assembleDebug` (Windows: `gradlew.bat assembleDebug`),
  tests: `./gradlew testDebugUnitTest`.
- Release builds require `KEYSTORE_FILE`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`
  and fail fast instead of silently falling back to debug signing.
- minSdk 26 / targetSdk 35 / JVM 17; R8 + resource shrinking enabled, `arm64-v8a` only (~4.2 MB APK).

### Third-party libraries

| Library | Purpose |
|---|---|
| `dev.mobile:dadb:1.2.9` | Pure-Kotlin ADB client |
| `androidx.compose.material3` | UI |
| `androidx.datastore` | Persistence for devices and history |
| `org.conscrypt:conscrypt-android` | TLS 1.3 keying material for pairing |
| CameraX + ZXing | QR pairing scan |

## 隐私与许可

### 隐私说明

本应用不设账号，不收集统计数据，不投放广告，也不集成第三方 SDK 进行跟踪。应用安装包仅通过 ADB
在用户自己的局域网内传输至用户自己的设备；仅「检查更新」功能会访问 GitHub Releases（F-Droid 版本不提供
应用内下载更新）。Agent HTTP 接口默认关闭，启用后全部调用均必须携带 Bearer
Token；ADB 与 Agent 接口仅应在可信 Wi-Fi 网络下使用。设备信息、同步历史与忽略
名单仅保存在本机。

### 开源协议

本项目以 [Apache License 2.0](LICENSE) 开源（Copyright 2026 K-S-D-M），第三方库及其出处见 [NOTICE](NOTICE)。

### License

Licensed under the Apache License, Version 2.0. See [LICENSE](LICENSE) and [NOTICE](NOTICE).
