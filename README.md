# 应用同步 / AppSync

> **中文**：局域网多设备应用同步工具。主设备勾选已更新应用，一键通过 ADB 推送到另外几台设备；
> 也可以对比差异，把对方更新的应用反向拉回本机。无需 root、账号或公网，应用本体留在自己手里。
>
> **English**: LAN app sync across multiple Android devices over ADB. Pick updated apps on the
> source phone and push them to other devices in one tap, or diff and pull newer apps back.
> No root, no account, no cloud — your APKs stay on your own devices.

---

## 中文

### 这是什么

手机上装了同几款 App，主设备更新后，另外两台还得一台台手动去更新。这个 App
解决的是「**主设备更新了，后续另外两台设备，当我打开可以选择同步更新的应用**」。

所以是局域网直连而不是云同步：应用本体留在你手里，不走网络带宽、不需要账号、不信任第三方。

### 功能一览

- **多语言**：界面支持英文（默认）、简体中文、繁体中文，可在设置里切换（默认跟随系统）。

- **应用页**：列出已安装应用（第三方 / 系统 / 全部），带版本号与体积；可搜索、全选；
  选择「发送到」哪几台设备后一键推送，同步中可停止（停止会中断当前传输，已完成记录保留）。
  发送时显示**字节级进度**（已发 MB / 总 MB、百分比、速度、剩余时间，发完切「对方安装中」），
  通知栏同步显示；多台设备**并发 2 路**推送。
- **待同步收件箱**（应用页顶部）：点「检查待同步」自动对比全部已启用设备，；全局忽略应用（长按忽略，全选/一键同步自动跳过）
  汇总本机更新 / 对方没有的应用与目标设备，一键只推更新的；可把不想推的应用加入
  排除名单（持久保存，可清空）。
- **同步前预检**：推送前批量拉对方版本表，同版 / 对方更高自动跳过并标注；
  提前查 ABI 分包、密度分包、剩余空间与签名一致性，查不到不阻断。
  APK 免拷贝直传源文件（不可读才回退拷贝并先查本机空间）。
- **设备页**：手动添加 IP:端口；按网卡真实子网（prefixLength）扫描同一 WiFi 网段里开着 ADB 端口的设备（大网段设上限）并**逐个验证 ADB 可用性**
  （标出 ✓ 可用 / ✗ 不可连，显示销售名与 Android 版本，可一键添加全部可用设备）；Android 11+
  可扫「无线调试配对二维码」自动配对；设备支持改名 / 改 IP / 改端口；「测试连接」会读取
  对方销售名（如 `ro.product.marketname`）并自动显示在设备卡片上；连接成功时记录设备
  稳定身份（android_id / 序列号），无线调试端口变化后点「测试连接」会用 mDNS 自动找回新端口。
  - **热点 IP 引导**：设备页顶部卡片显示本机 WiFi IP 与网关（连对方热点时网关就是对方手机 IP），
    可一键「把网关添加为设备」，并有「对方 IP 怎么查？」图解弹窗（设置 → WLAN → 热点详情 → 网关）。
  - **虚拟网卡识别**：开着代理 TUN/VPN（本机地址变成 198.18.x.x 假地址）时扫描会弹窗提醒，
    推荐关闭代理；也提供「仍然扫描（尝试绕过）」，绑定真实 WiFi 网卡直连局域网（不保证所有代理都放行）。
- **对比页**：读取对方第三方应用版本，与本机逐项对比（本机更新 / 仅本机 / 对方更新 /
  仅对方）；顶部搜索框可按应用名或包名过滤，芯片只勾选搜索结果里的对应项；芯片一键勾选某类差异，
  **已勾选的项自动排到列表顶部并滚回顶部**；
  可推送、可反向拉回（从对方 `pm path` 拉取 APK，再交给系统安装器确认安装）。
- **历史页**：每次推送 / 拉回的结果与中文失败原因，最多保留 500 条。
- **设置**：跟随系统 / 浅色 / 深色主题；使用引导页；诊断（运行日志查看/筛选/导出）；**Agent 外部接口**（局域网 HTTP 服务，供外部 AI Agent 调用同步能力，详见 [AGENT_API.md](AGENT_API.md)）；**手机本地 CLI**（`cli/appsync`，Termux 中命令行实现全部操作，见 [CLI.md](CLI.md)）；**关于**（项目主页 https://github.com/K-S-D-M/app-sync 与「检查更新」，联网对比 GitHub Releases 最新版本，发现新版本可直接在 App 内下载安装或前往发布页手动下载；检查与下载均支持 GitHub 直连 + 国内镜像自动回退）。
- **同步保活**：同步/拉取期间启动前台服务（通知栏显示进度）+ WakeLock + WiFi 锁，
  并保持主设备屏幕常亮，切后台或息屏不会把安装打断。

### 工作方式

1. 主设备打开 App，勾选要推的应用，选择目标设备；
2. 目标设备提前开好 ADB（`adb tcpip 5555`，或 Android 11+ 无线调试且已在本 App 配对）；
3. App 用内置 ADB 客户端（dadb，纯 Kotlin，不需要 adb 二进制）把 APK 推送到对方并安装：
   - 单 APK：`cmd package install -S <大小> -r`；
   - split APK：`install-create` → `install-write`（逐个流式写入）→ `install-commit`，
     并读取真实报错文本，用于归类失败原因（签名不一致、版本降级、空间不足、ABI 不兼容…）；
4. 每次安装结果写入「历史」；签名冲突时可「卸载对方并重装」（**会清空对方该应用数据**，
   弹窗里有明确警告，**30 秒内未点确定则默认跳过重装**，不改动对方旧包、不卡住其它设备）；
5. 对比页可反向拉取：本机向对方 `pm path` → 拉取 APK → 提交系统 `PackageInstaller` 弹窗安装。

> 注意：`-r` 只能覆盖安装，**不能降级**（系统返回 `INSTALL_FAILED_VERSION_DOWNGRADE`）；
> 需要降级时只能先卸载对方应用再装，数据会清空。

### ADB 密钥与安全

- **不再把 ADB 密钥打包进 APK**：首次启动时在手机本地随机生成 RSA 2048 密钥对
  （`filesDir/adbkey/`），并用它现场签一张自签 X.509 证书供无线调试配对使用。
- 旧版本（≤ v1.6.3）曾把固定私钥放在 `assets/adbkey/` 并提交到公开仓库，等同于公开后门。
  v1.7.0 升级后首次启动会自动**作废旧密钥并重新生成**：目标手机需要重新扫码配对，
  或重新点一次「允许 USB 调试」。
- 如果某台目标手机曾与旧版本配对过，建议在它上面重置无线调试 / 清除已授权的 ADB 密钥，
  旧公钥就不会继续被信任。
- ADB 连接本身是局域网明文 TCP（`adb tcpip` 的固有特性），只应在可信 WiFi 下使用。
- Agent HTTP 接口所有调用（含本机回环）都必须带 Bearer token，不接受 URL 参数 token；全量同步必须显式确认。应用内更新下载后校验更新日志末尾声明的 SHA-256 与包名/版本/签名，解析不到哈希时拒绝自动安装。

### 何时需要重新连接

- 目标设备重启后 `adbd` 不再监听 TCP 端口：Android 11+ 重新打开无线调试并用本 App 扫码；
  Android 10 及更早需在电脑上重新执行 `adb tcpip 5555`。
- Android 11+ 无线调试的连接端口是随机高位端口，关闭/重开无线调试后会变化，
  用「扫码配对」或「扫描」重新发现端口即可。
- 配对成功但提示找不到连接端口：确认对方停在「无线调试」页面并保持亮屏后重新扫码。

### 构建

- GitHub Actions 自动构建（`.github/workflows/build.yml`）：先跑单元测试，再打 release 包，
  产物附带 `SHA256SUMS.txt`，在 Actions artifacts 里。
- 本地（Windows / macOS / Linux）：
  - `./gradlew assembleDebug`（Windows：`gradlew.bat assembleDebug`）
  - `./gradlew testDebugUnitTest` 跑纯 JVM 单元测试（差异对比 / 失败归类 / 二维码解析 /
    SPAKE2 自检 / 自签证书生成）
  - 打 release 包需要环境变量：`KEYSTORE_FILE`、`KEYSTORE_PASSWORD`、`KEY_ALIAS`、`KEY_PASSWORD`；
    缺省时不会静默回退 debug 签名，而是直接报错提示。
- minSdk 26 / targetSdk 35 / JVM 17；release 开启 R8 + 资源压缩，仅打包 `arm64-v8a` ABI（约 4.2 MB）。
- 需要权限：相机（扫配对码）、通知（Android 13+ 进度/失败提醒）、前台服务（dataSync）、
  WakeLock、安装未知应用（应用内检查更新）；局域网扫描与同步不依赖公网，仅检查更新访问 GitHub Releases。不再申请定位权限。

### 维护约定（文档与 CLI 同步）

> 每次功能 / 设置 / 接口更新，必须同步更新对应文档与命令行，详见 [AGENT_API.md](AGENT_API.md) §2.7。
> 新增设置项 → `cli/appsync` 的 `settings` 子命令 + `CLI.md` + `AGENT_API.md`；新增接口 → `AGENT_API.md` + `CLI.md`。
>
> **分支约定**：仓库采用 `main` 单主干（无 `dev` 分支）；文档类改动可直接合入 `main`，功能/代码改动经确认后构建发布，GitHub Actions 仅监听 `main`。

### 目录结构

```
app/src/main/java/com/lh/appsync/
  ui/MainActivity.kt       入口 + AppRoot 导航
  ui/AppsTab.kt            应用页（含待同步收件箱、字节进度卡片）
  ui/DevicesTab.kt         设备页（扫描/配对/管理）
  ui/SettingsTab.kt        历史 + 设置（含检查更新）
  ui/SyncViewModel.kt      状态与流程调度
  sync/SyncEngine.kt         同步编排（预检 -> 直传 -> 并发装 -> 记），停止中断传输保留已完成记录
  sync/SyncCoordinator.kt    全局同步锁/停止标记（UI 与 Agent 共用）
  agent/HttpRequest.kt        Agent HTTP 字节级请求解析与鉴权/限速
  sync/TransferProgress.kt   字节进度、预检判定、网段与端口解析（纯逻辑）
  sync/SyncService.kt        同步期间的前台服务（通知 + WakeLock + WiFi 锁）
  sync/LocalInstaller.kt     本机安装器（拉回后提交系统安装会话）
  data/AppScanner2.kt        扫描本机已安装应用
  sync/ApkExtractor.kt       提取 APK（含 split）
  adb/AdbClient.kt          dadb 封装（含 split APK 安装的真实错误回传）
  adb/AdbKeyAssets.kt       ADB 密钥管理（运行时生成、旧密钥作废）
  adb/AdbCert.kt            自签 X.509 证书生成器（纯 JVM）
  adb/AdbMdns.kt            mDNS 发现无线调试配对/连接端口
  adb/WirelessPairing.kt    SPAKE2 + AES-GCM 配对协议
  adb/Spake2.java           Ed25519 群上的 SPAKE2 实现
  adb/WirelessDebugPairing.kt  配对二维码解析
  adb/LanScanner.kt         局域网按 prefixLength 端口扫描（识别虚拟网卡、取 WiFi 网关、尝试绕过 TUN）
  adb/NetCheck.kt           纯 JVM 判断：198.18.0.0/15 fake-ip 假地址识别
  ui/CompareScreen.kt      对比页（搜索过滤 + 一键勾选 + 已选项置顶）
  ui/QrScanScreen.kt       扫码页
  ui/HelpScreen.kt         使用引导
  data/DeviceCompare.kt      版本差异计算
  data/InstallFailures.kt    ADB/pm 报错 -> 中文原因
  data/DeviceStore.kt        DataStore 持久化（设备/历史/主题）
  data/AppLogger.kt          运行日志（内存环形缓冲 + 落盘，可导出/清空）
  ui/LogScreen.kt          运行日志查看页（级别筛选/清空/分享）
  agent/AgentApiConfig.kt     Agent 接口配置（开关/端口/Bearer token）
  agent/AgentHttpServer.kt    纯 JDK ServerSocket 的局域网 HTTP 服务
  agent/AgentApiService.kt    Agent 接口后台前台服务（保活）
  ui/AgentApiSection.kt    设置页 Agent 接口管理区
  data/AppUpdate.kt          项目主页、检查更新（GitHub 直连 + 镜像回退）与应用内下载安装
  data/Models.kt / Theme.kt / AppFilter.kt / ConflictRegistry.kt /
  sync/InstallResultBus.kt / InstallResultReceiver.kt / SystemNotifier.kt / App.kt
app/src/test/java/com/lh/appsync/   纯 JVM 单元测试（LogicTests + SecurityAndProgressTests）
fastlane/metadata/android/   F-Droid / IzzyOnDroid 商店资料（中英）
docs/f-droid/          fdroiddata metadata 草稿与上架提交说明
cli/appsync           手机本地 CLI 脚本（Termux 等，覆盖全部操作）
CLI.md                外部 Agent 调用 CLI 的说明与命令速查
AGENT_API.md          功能汇总 + Agent 外部接口文档
```

### 现成轮子

| 库 | 用途 |
|---|---|
| `dev.mobile:dadb:1.2.9` | 纯 Kotlin ADB 客户端（连接/推拉/安装会话） |
| `androidx.compose.material3` | UI |
| `androidx.datastore` | 设备/历史持久化 |
| `org.conscrypt:conscrypt-android` | TLS 1.3 exportKeyingMaterial（无线调试配对） |
| CameraX + ZXing | 扫配对二维码 |

ADB 协议、Sync 协议、安装会话来自现成库；自研部分为编排层、UI、SPAKE2 配对流程与证书生成。

---

## English

### What it is

A LAN app-update pusher for multiple Android devices. Update an app on the source
phone, select it here, and push it to the other phones over ADB; you can also
diff against a target and pull its newer apps back. Everything stays on your
local network — no account, no cloud, no third-party server.

### Highlights

- **Languages**: English (default), Simplified Chinese and Traditional Chinese, switchable in Settings (follows the system by default).
- App list (third-party / system / all) with search, select-all, per-device targets,
  and a stop button that finishes the current item and keeps completed history.
- Devices: manual IP:port, LAN scan with per-device ADB availability verification
  (✓ reachable / ✗ unreachable, marketing name and Android version, one-tap add all
  available), Android 11+ wireless-debugging QR pairing, edit name/IP/port, test connection
  (reads the marketing name). The network card shows the device's Wi-Fi IP and the gateway
  (= the hotspot phone's IP) with one-tap "add gateway as device"; a guide dialog explains
  how to find that IP. If a VPN / proxy TUN interface is active (fake-ip range
  198.18.0.0/15), a dialog recommends turning it off and offers an "attempt bypass" scan
  bound to the real Wi-Fi network.
- Compare page: diff by versionCode; a search box filters by app name or package name and
  chips only select matching results; one-tap chips select a category, **checked items
  move to the top of the list and the list scrolls back to the top**; push newer local
  apps or pull newer remote apps back through the system installer.
- Foreground service + WakeLock + WiFi lock and keep-screen-on during sync.
- History (max 500), runtime logs (filter / clear / export), theme settings, and an
  on-device Agent HTTP API + local `appsync` CLI covering every operation (see `AGENT_API.md`, `CLI.md`).
- About section: project homepage (https://github.com/K-S-D-M/app-sync) and "Check for
  updates" against GitHub Releases; when a newer version exists, download and install
  directly in-app (or open the release page), with automatic GitHub + China mirror fallback.
- Signature-conflict reinstall dialog auto-skips after 30s if not confirmed (keeps the
  target's existing app untouched).

### ADB key & security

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

### 隐私说明

无账号、无统计、无广告、无第三方 SDK 跟踪。应用本体只在你的局域网内通过 ADB
传输到你自己的设备；仅「检查更新」会访问 GitHub Releases（F-Droid 版不提供
应用内下载更新）。Agent HTTP 接口默认关闭，开启后所有调用都必须带 Bearer
token；ADB 与 Agent 接口只应在可信 WiFi 下使用。设备信息、同步历史与排除
名单只保存在本机。

### 开源协议

本项目以 [Apache License 2.0](LICENSE) 开源（Copyright 2026 K-S-D-M），第三方库与出处见 [NOTICE](NOTICE)。

## License

Licensed under the Apache License, Version 2.0. See [LICENSE](LICENSE) and [NOTICE](NOTICE).
