# 应用同步 / AppSync

> 局域网多设备应用同步工具。主设备勾选已更新应用，一键通过 ADB 推送到另外两台设备。
>
> LAN tool that pushes installed-app updates from one source device to multiple
> target devices over ADB.

---

## 中文

### 这是什么

手机上装了同几款 App，主设备更新后，另外两台还得一台台手动去更新。这个 App
解决的是「**主设备更新了，后续另外两台设备，当我打开可以选择同步更新的应用**」。

所以在设计而不是云同步：应用本体留在你手里，不走网络带宽、不需要账号、不信任第三方。

### 工作方式

1. 主设备打开 App，列出已安装的第三方应用（带版本号），勾选要推的那几个；
2. 目标设备提前开好 ADB over Wi-Fi（`adb tcpip 5555`），填 IPv4 地址和端口；
3. App 用内置 ADB 客户端（纯 Kotlin，不需要 adb 二进制）把 APK 直接 `pm install -r`；
4. 每次安装结果写进「历史」，包含应用、版本、目标设备、成功/失败原因；
5. 主设备下次打开，已同步记录和未同步项一目了然。

### 为什么用 ADB 而不是自己搭中转服务

- 三台设备都在同一局域网，不需要云中转；
- ADB 的 `pm install -r` 是安卓原生安装路径，覆盖安装、版本降级、split APK 全支持；
- 不需要 root；只要目标设备开了 ADB 调试即可。

### 何时需要重新连接

- Android 重启后，`adbd` 不再监听 TCP 端口，需要在目标设备上重新执行 `adb tcpip 5555`；
- Android 11+ 的「无线调试配对」端口是随机的，本 App 走的是传统 `tcpip 5555` 方式，
  所以每台设备只要在电脑上做过一次 `adb tcpip 5555` 即可，之后重启需重做。
- 以 Android 10 的 SP300 为例：它没有无线调试配对功能，只能 USB 插电脑跑一次 `adb tcpip 5555`。

### 构建

- GitHub Actions 自动构建（见 `.github/workflows/build.yml`）
- 推送 `main` 或手动 `workflow_dispatch` 触发，产物在 Actions artifacts 里
- 本地构建：`./gradlew assembleDebug`
- minSdk 26 / targetSdk 35 / JVM 17

### 目录结构

```
app/src/main/java/com/lh/appsync/
  MainActivity.kt    Compose UI（应用/设备/历史 三页）
  SyncViewModel.kt   状态与流程调度
  SyncEngine.kt      同步编排（扫 -> 拷 -> 装 -> 记）
  AppScanner.kt      扫描本机已装应用
  ApkExtractor.kt    提取 APK（含 split）
  AdbClient.kt       dadb 封装
  DeviceStore.kt     DataStore 持久化
  Models.kt          数据模型
```

### 现成轮子

| 库 | 用途 |
|---|---|
| `dev.mobile:dadb:1.2.9` | 纯 Kotlin ADB 客户端（含 install/installMultiple） |
| `androidx.compose.material3` | UI |
| `androidx.datastore` | 设备/历史持久化 |

底层（ADB 协议、安装会话、split 处理）全部用现成库，只自写编排层与 UI。

---

## English

### What it is

A LAN app-update pusher for multiple Android devices. Update an app on the
source phone, select it here, and push it to the other two phones over ADB.

Everything stays on your local network — no account, no cloud, no third-party
server.

### How it works

1. Source device lists all installed third-party apps with versions; check the
   ones you want to push.
2. Target devices enable ADB over Wi-Fi (`adb tcpip 5555`) and are added by
   IPv4 address and port.
3. The app embeds a pure-Kotlin ADB client (no `adb` binary) and runs
   `pm install -r` directly on the target.
4. Every result goes into History: app, version, device, success/failure reason.
5. Next time you open the app, synced and pending items are clearly shown.

### Why ADB (and not a custom relay)

- All three devices share one LAN; a cloud relay adds no value.
- `pm install -r` is Android's native install path: in-place upgrade, version
  downgrade, split APKs all supported.
- No root required; target devices only need ADB debugging enabled.

### When you have to reconnect

- `adbd` stops listening on TCP after an Android reboot; run `adb tcpip 5555`
  again on the target.
- Android 11+ randomizes the wireless-debugging pairing port. This app uses the
  classic `tcpip 5555` mode, so one-time setup from a computer is enough until
  the next reboot.

### Build

- GitHub Actions (`.github/workflows/build.yml`)
- Triggered on push to `main` or manual `workflow_dispatch`; artifacts live in
  the Actions run.
- Local: `./gradlew assembleDebug`
- minSdk 26 / targetSdk 35 / JVM 17

### Third-party libraries

| Library | Purpose |
|---|---|
| `dev.mobile:dadb:1.2.9` | Pure-Kotlin ADB client (`install` / `installMultiple`) |
| `androidx.compose.material3` | UI |
| `androidx.datastore` | Persistence for devices and history |

ADB protocol, install sessions and split handling come from existing libraries;
only the orchestration layer and UI are custom.
