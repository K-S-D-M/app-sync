# AppSync 说明文档与 Agent 外部接口

> 本文档汇总**应用同步 / AppSync**的全部功能与使用方法，以及供外部 AI Agent 调用的 HTTP 接口。
> 本项目适用于在局域网内多台 Android 设备之间同步已安装应用的场景，无需 root、账号或公网连接。

---

## 1. 项目总览

### 1.1 概述

多台设备安装了相同的应用时，主设备更新后，其他设备仍需逐台手动更新。AppSync 用于解决这一问题：**主设备完成应用更新后，打开 AppSync 勾选待同步的应用，即可一键推送至其他设备**；也可对比版本差异，将目标设备上较新的应用反向拉回本机。

本项目采用局域网直连方式，应用安装包保留在用户自己的设备上，不使用云服务，也不依赖第三方服务。

### 1.2 功能一览

| 模块 | 能力 |
|---|---|
| **应用页** | 列出已安装应用（第三方、系统或全部），显示版本号与体积；支持搜索与全选；选择目标设备后一键推送，同步过程中可停止 |
| **设备页** | 手动添加设备（填写 IP 地址与端口）；扫描同一 Wi-Fi 网段内已开启 ADB 端口的设备并逐台验证 ADB 可用性（「✓ 可用」时显示销售名称与 Android 版本，可一键添加全部可用设备）；Android 11 及更高版本支持二维码配对；支持修改名称、IP 地址与端口；支持测试连接；网络状态卡片显示本机 IP 地址与网关地址（热点主机 IP 地址），提供一键「将网关添加为设备」与「如何查询目标设备 IP 地址？」引导；支持虚拟网卡（VPN 或代理 TUN）识别与绕过 |
| **对比页** | 读取目标设备的第三方应用版本并逐项对比（本机版本较新、仅本机安装、目标设备版本较新、仅目标设备安装）；搜索框可按应用名称或包名过滤；可一键勾选某一类别，已勾选项自动置顶；支持推送与反向拉回（通过目标设备的 `pm path` 拉取 APK 后安装至本机：本机已完成无线调试自配对时静默安装，未配对时由系统安装器逐个确认） |
| **历史页** | 记录每次推送与拉回的结果及中文失败原因，最多保留 500 条 |
| **运行日志**（设置 → 诊断，或顶栏日志图标） | 记录连接、扫描、安装、签名冲突与超时跳过等事件，支持按级别筛选、清空及分享导出文本，最多保留 500 条并持久化保存 |
| **设置** | 语言可跟随系统（默认英文，另支持简体中文与繁体中文）；主题可选择跟随系统、浅色或深色；提供使用引导、诊断（运行日志）与**Agent 外部接口**；**关于**：项目主页（GitHub 仓库）与「检查更新」（联网对比 GitHub Releases，发现新版本后可在应用内直接下载安装或打开发布页，支持 GitHub 直连并可在失败时回退至国内镜像） |
| **同步期间保持运行** | 前台服务、WakeLock、Wi-Fi 锁与主设备屏幕常亮，切换至后台或息屏均不中断安装 |

### 1.3 工作方式

1. 目标设备应预先启用 ADB：执行 `adb tcpip 5555`，或在 Android 11 及更高版本上开启无线调试并已在 AppSync 中完成配对；
2. 在主设备上勾选应用并选择目标设备，AppSync 使用内置 dadb（纯 Kotlin 实现，无需 adb 二进制文件）推送 APK 并安装：
   - 单个 APK：`cmd package install -S <大小> -r`；
   - split APK：`install-create` → `install-write` → `install-commit`，并读取实际错误信息文本，归类为中文失败原因；
3. 安装结果写入「历史」；出现签名冲突时可选择「卸载并重新安装」（**将清空目标设备上该应用的数据**），对话框中设有警告，**30 秒内未确认则默认跳过重新安装**（不改动目标设备上的原有应用，也不影响其他设备的同步）；
4. 对比页支持反向拉回：本机通过目标设备的 `pm path` 获取 APK 路径并拉取 APK。在「设置 → 拉回静默安装」中用系统无线调试配对码将本机与自身配对一次后，拉回经本机 ADB 静默安装；未配对或本机 ADB 不可达时回退至系统 `PackageInstaller`，由系统对话框确认安装。拉回签名冲突可选择卸载本机版本后安装拉回版本（将清空本机数据）或保留本机版本，批量拉回中单个冲突不中断其余应用。

> `-r` 仅支持覆盖安装，**不支持降级安装**（`INSTALL_FAILED_VERSION_DOWNGRADE`）；如需降级，必须先卸载目标设备上的应用再重新安装，原有数据将被清空。

### 1.4 ADB 密钥与安全

- 首次启动时在设备本地随机生成 RSA 2048 密钥对（`filesDir/adbkey/`），并据此生成自签名 X.509 证书，用于无线调试配对；APK 内不包含任何密钥。
- v1.6.3 及更早版本曾将固定私钥打包至 `assets/adbkey/` 并公开，v1.7.0 起将自动作废旧密钥并重新生成，目标设备需重新进行二维码配对或重新确认「允许 USB 调试」。
- ADB `tcpip` 采用局域网明文 TCP，仅应在可信 Wi-Fi 网络下使用。

### 1.5 重新连接条件

- 目标设备重启后，`adbd` 不再监听 TCP 端口：Android 11 及更高版本需重新开启无线调试并扫码连接；Android 10 及更早版本需重新执行 `adb tcpip 5555`。
- Android 11 及更高版本的无线调试连接端口为随机高位端口，重新开启后端口将发生变化，可通过「扫描」或「二维码配对」重新发现端口。

### 1.6 构建

- GitHub Actions（`.github/workflows/build.yml`）先运行单元测试，再构建 Release 安装包，产物附带 `SHA256SUMS.txt`。
- 本地构建：`./gradlew assembleDebug`（Windows：`gradlew.bat assembleDebug`）；运行测试：`./gradlew testDebugUnitTest`。
- Release 构建需要设置环境变量 `KEYSTORE_FILE`、`KEYSTORE_PASSWORD`、`KEY_ALIAS`、`KEY_PASSWORD`；未设置时直接报告错误，不回退至 Debug 签名。
- minSdk 26、targetSdk 35、JVM 17；Release 构建启用 R8 与资源压缩（约 10 MB）。
- 所需权限：相机（扫描配对二维码）、通知（Android 13 及更高版本）、前台服务（dataSync）、WakeLock、网络（仅局域网）；本应用不申请定位权限。

---

## 2. Agent 外部接口（设备端后台服务）

主设备（已安装 AppSync 的设备）上运行**局域网 HTTP 服务**，将 AppSync 自身的同步能力提供给外部 AI Agent 调用。用户向 Agent 提出「**同步手机的应用**」时，Agent 可直接调用本接口完成同步，无需人工操作界面。

### 2.1 启用与鉴权

1. 打开 AppSync，进入**设置 → Agent 外部接口**，启用开关。
2. 记录页面显示的**访问地址**（如 `http://192.168.43.10:1145`）与 **Bearer Token**；Token 支持一键复制与重置，重置后旧 Token 立即失效。
3. 服务以 Android 前台服务形式常驻运行，通知栏显示「Agent 接口运行中」；停用开关后服务随即停止。
4. 鉴权规则：
   - **全部调用均必须携带鉴权信息，包括本机回环调用**（`127.0.0.1`、`::1`）：请求头为 `Authorization: Bearer <token>`。不接受通过 URL 参数 `?token=` 传递 Token，以避免 Token 进入日志或历史记录。
   - 手机本地 CLI 的 Token 保存方式：在设置页复制后执行 `printf '%s' '<token>' > ~/.appsync_token && chmod 600 ~/.appsync_token`，或执行 `export APPSYNC_TOKEN=<token>`。
   - 鉴权失败时按来源 IP 地址限制请求速率（1 分钟内失败超过 10 次返回 `429`）；请求行、请求头与请求体均设有大小上限。
5. 默认端口为 `1145`，可在设置页修改（1024–65535）。**服务仅在同一 Wi-Fi 或热点局域网内提供**，不应暴露至公网。

> 安全提示：该接口等同于本机 AppSync 的操作权限，Token 仅应保存在本机，不得对外披露；仅应在可信 Wi-Fi 网络下启用，使用完毕后应停用开关。

### 2.2 Agent 接入说明

将以下说明提供给 Agent（如 Claude、Cursor 或自定义 Agent），Agent 可据此使用 `curl` 调用接口：

```
AppSync 在本机局域网提供 HTTP 接口：
- 地址：http://<设置页显示的本机 IP 地址>:1145
- 鉴权：全部请求均须添加请求头 Authorization: Bearer <设置页显示的 Token>
- 当用户提出「同步手机的应用」时：先通过 GET /status 与 GET /devices 确认设备与应用，
  然后调用 POST /command，请求体为 {"action":"sync_apps","confirmAll":true}（全量同步须显式确认；也可通过 packages、deviceIds 指定范围），
  返回 JSON 中的 success / total / records 即为结果。
```

### 2.3 接口一览（与 CLI 一一对应）

| 方法 | 路径 | 说明 | 对应 CLI |
|---|---|---|---|
| `GET` | `/` 或 `/status` | 服务信息：版本、端口、设备数量、应用数量、是否正在同步、本机 IP 地址 | `appsync status` |
| `GET` | `/health` | 健康检查 | `appsync health` |
| `GET` | `/scan` | 扫描局域网并逐台验证 ADB 可用性，`?ports=5555,5000-5010` | `appsync scan [端口列表]` |
| `POST` | `/connect` | 测试连接，请求体为 `{"host":"...","port":5555}` | `appsync connect <IP 地址> [端口]` |
| `GET` | `/devices` | 已添加设备列表（含 `id`） | `appsync devices` |
| `POST` | `/devices` | 添加设备 `{"name":"...","host":"192.168.43.1","port":5555}`；或通过 `action=update`、`delete` 修改或删除设备 | `appsync devices add/update/enable/disable/delete` |
| `PUT` | `/devices` | 按 `id` 修改设备（name、host、port、enabled） | `appsync devices update` |
| `DELETE` | `/devices?id=...` | 按 `id` 删除设备 | `appsync devices delete` |
| `GET` | `/apps` | 本机应用列表，`?filter=third_party\|system\|all` | `appsync apps [filter]` |
| `GET` | `/pending` | 待同步收件箱：对比全部已启用设备，汇总待更新应用与目标设备（忽略名单中的应用除外） | `appsync pending` |
| `POST` | `/sync` | **推送应用**，请求体见第 2.4 节 | `appsync sync [k=v ...]` |
| `POST` | `/command` | 语义命令入口 `{"action":"sync_apps"}`（另支持 `scan`、`stop`） | `appsync command <action>` |
| `POST` | `/stop` | 请求停止当前同步（中断当前传输，已完成记录保留） | `appsync stop` |
| `GET` | `/logs` | 运行日志，`?limit=100` | `appsync logs [条数]` |
| `DELETE` | `/logs` | 清空运行日志 | `appsync logs clear` |
| `GET` | `/history` | 同步历史，`?limit=100` | `appsync history [条数]` |
| `DELETE` | `/history` | 清空同步历史 | `appsync history clear` |
| `GET` | `/settings` | 当前设置：主题、端口、服务开关、本机 IP 地址与运行状态（**不返回 Token**） | `appsync settings` |
| `POST` | `/settings` | 修改设置，请求体见第 2.4 节 | `appsync settings set <k=v>` |
| `POST` | `/service` | 服务自身控制 `{"action":"restart"\|"stop"}` | `appsync service restart/stop` |

### 2.4 请求参数

**`POST /sync` 与 `POST /command`**

```json
{
  "packages": ["com.example.app1", "com.example.app2"],
  "deviceIds": ["设备ID1"],
  "filter": "third_party"
}
```

- `packages`：待推送应用的包名数组；**省略或为空数组时表示全部第三方应用，此时必须同时传入 `"confirmAll": true`，否则返回 400**。
- `confirmAll`：全量同步的显式确认，用于防止误触发。
- `deviceIds`：目标设备 ID 数组（可通过 `GET /devices` 获取）；**省略或为空数组时表示全部已启用设备**。
- `filter`：`third_party`（默认）或 `all`（含系统应用）。
- 返回：`{"ok":true,"success":12,"total":13,"stopped":false,"records":[...]}`。

`POST /command` 支持 `action`：`sync_apps`（等同 `/sync`，也接受 `send_apps`、`同步应用`、`同步手机的应用`）、`scan`、`stop`。

**`POST /settings`**（各字段可单独或组合传入；修改 `port` 或 `rotateToken` 后服务将自动重启）

| 字段 | 取值 | 说明 |
|---|---|---|
| `theme` | `SYSTEM` / `LIGHT` / `DARK` | 应用主题 |
| `ignoredApps` | 数组 | 全局忽略名单（包名数组）；可通过 POST 整体替换，或通过 `ignore`、`unignore` 逐项添加或移除；全量同步时自动跳过 |
| `language` | `SYSTEM` / `ZH_CN` / `ZH_TW` / `EN` | 应用内语言（界面、通知与接口 message 均随之切换，设置页亦可修改） |
| `port` | `1024`–`65535` | 后台服务端口，修改后服务自动重启 |
| `agentEnabled` | `true` / `false` | 启用或停用后台服务 |
| `rotateToken` | `true` | 重置 Bearer Token，旧 Token 立即失效，服务随后重启 |

返回 `{"ok":true,"changed":[...],"theme":...,"language":...,"agentPort":...,"agentEnabled":...,"restarting":true?}`。

### 2.5 curl 示例

```bash
TOKEN="<设置页显示的Token>"
HOST="http://<设置页显示的本机IP>:1145"
AUTH="Authorization: Bearer $TOKEN"

# 1. 查看状态
curl -H "$AUTH" "$HOST/status"

# 2. 扫描并验证可用设备
curl -H "$AUTH" "$HOST/scan?ports=5555"

# 3. 查看已添加设备与本机应用
curl -H "$AUTH" "$HOST/devices"
curl -H "$AUTH" "$HOST/apps"

# 4. 全量同步全部应用（Agent 常用）
curl -H "$AUTH" -H "Content-Type: application/json" \
  -X POST "$HOST/command" -d '{"action":"sync_apps","confirmAll":true}'

# 5. 仅推送指定应用至指定设备
curl -H "$AUTH" -H "Content-Type: application/json" \
  -X POST "$HOST/sync" \
  -d '{"packages":["com.example.app1"],"deviceIds":["设备ID1"]}'

# 6. 查看运行日志与停止同步
curl -H "$AUTH" "$HOST/logs?limit=50"
curl -H "$AUTH" -X POST "$HOST/stop"

# 7. 查看与修改设置（主题、端口、服务开关与 Token 重置）
curl -H "$AUTH" "$HOST/settings"
curl -H "$AUTH" -H "Content-Type: application/json" -X POST "$HOST/settings" \
  -d '{"theme":"DARK","agentEnabled":true}'
curl -H "$AUTH" -H "Content-Type: application/json" -X POST "$HOST/settings" \
  -d '{"port":1146,"rotateToken":true}'

# 8. 服务控制、清空日志与历史、修改与删除设备
curl -H "$AUTH" -H "Content-Type: application/json" -X POST "$HOST/service" -d '{"action":"restart"}'
curl -H "$AUTH" -X DELETE "$HOST/logs"
curl -H "$AUTH" -X DELETE "$HOST/history"
curl -H "$AUTH" -H "Content-Type: application/json" -X POST "$HOST/devices" \
  -d '{"action":"update","id":"设备ID","name":"新名称","enabled":false}'
curl -H "$AUTH" -X DELETE "$HOST/devices?id=设备ID"
```

> 在手机本地执行时，可使用 `appsync <命令>` 代替上述 `curl` 调用，同样需要 Token（保存方式见上文）；详见 `CLI.md`。

### 2.6 实现说明

- 基于纯 JDK `ServerSocket` 实现，无第三方 HTTP 库依赖；`AgentApiService`（前台服务，保持运行）负责运行 `AgentHttpServer`。
- 同步任务与 UI 共用全局锁（SyncCoordinator）：已有同步任务运行时返回 `409 Conflict`；任一入口发起的停止请求均会中断当前传输。同步前自动执行预检（版本相同或目标设备版本更高时跳过，并检查 ABI、剩余空间与签名），多台设备并发 2 路推送，通知栏显示字节级进度。
- 同步过程复用 `SyncEngine`、`DeviceStore`、`AppScanner2` 与 `AdbClient`，与 UI 完全解耦，同步结果同样写入历史与运行日志。
- 相关开源项目参考：`Cazriel/mcp-server`（Android 端本地 MCP HTTP 服务）、`termux-mcp`、`agent-droid-bridge`；本项目采用轻量化的自定义 REST 风格接口，仅用于提供 AppSync 自身能力。

### 2.7 文档与命令行同步规范

> **约定：新增或修改任何功能、设置项或接口时，必须同步更新对应文档与命令行工具，不得出现代码已更新而文档未同步的情况。**

每次更新至少应核对并同步以下内容：

| 改动内容 | 必须同步 |
|---|---|
| 新增或修改**设置项**（含主题、端口、服务开关等） | `cli/appsync` 的 `settings` 子命令、`CLI.md` 设置表、`AGENT_API.md` 的 `POST /settings` 字段表与应用内设置页 |
| 新增或修改 **HTTP 接口** | `AGENT_API.md` 第 2.3 节接口一览表、第 2.4 节参数与第 2.5 节 curl 示例 |
| 新增或修改 **CLI 命令** | `cli/appsync` 的 `usage()`、实现分支，以及 `CLI.md` 命令速查与意图映射 |
| 新增或修改**用户可见功能** | `README.md`（中文与英文功能一览及工作方式）、`AGENT_API.md` 第 1.2 节与应用内 `HelpScreen.kt` |
| 版本号或构建变更 | `app/build.gradle.kts` 与 `README.md` 构建说明 |

校验标准：文档中列出的每个设置项与命令，均能在 `cli/appsync` 中找到对应实现；`cli/appsync` 中的每个命令，均能在 `CLI.md` 与 `AGENT_API.md` 中查到说明。

---

## 3. 手机本地 CLI（`cli/appsync`）

如 Agent 运行于**手机本地终端**（如 Termux），可直接使用 `appsync` 命令，无需自行构造 HTTP 请求：

```sh
pkg install -y curl
cp cli/appsync "$PREFIX/bin/" && chmod +x "$PREFIX/bin/appsync"
appsync sync --yes    # 同步全部应用（全量同步须显式确认）
appsync settings set theme=DARK
appsync scan          # 扫描并验证可用设备
```

本机回环调用同样需要 Token（`~/.appsync_token` 或 `APPSYNC_TOKEN`）。命令覆盖扫描、连接、设备添加与修改及删除、同步、停止、设置、日志、历史与服务控制等全部操作，并返回 JSON。完整命令表与「意图 → 命令」映射见 **`CLI.md`**。

---

## 4. 文档索引

| 文件 | 内容 |
|---|---|
| `README.md` | 项目简介、功能、构建、目录结构（中英双语） |
| `AGENT_API.md` | 本文档：功能汇总与 Agent 外部接口完整说明 |
| `CLI.md` | 手机本地 `appsync` CLI 说明，供外部 Agent 调用命令 |
| `cli/appsync` | CLI 脚本（基于 POSIX sh 与 curl，无第三方依赖） |
| 应用内「使用引导」 | 面向用户的操作说明（HelpScreen） |
| `app/src/main/java/com/lh/appsync/` | 全部源码；关键文件见 README 目录结构 |

> 注：接口返回的 `message` 文案随设备系统语言切换（英文、简体中文或繁体中文），JSON 字段名与 action 值不变。
