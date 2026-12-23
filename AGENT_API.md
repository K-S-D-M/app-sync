# AppSync 说明文档 & Agent 外部接口

> 本文档汇总 **应用同步 / AppSync** 的全部功能、使用方法，以及供外部 AI Agent 调用的 HTTP 接口。
> 面向个人单车辆之外的小场景：局域网内多台安卓手机之间同步已安装应用，不需要 root、不需要账号、不走公网。

---

## 1. 项目总览

### 1.1 这是什么

手机上装了同几款 App，主设备更新后另外几台还得逐台手动更新。AppSync 解决的是「**主设备更新了应用，打开 App 勾选要同步的应用，一键推送到其它设备**」，也能对比差异把对方更新的应用反向拉回本机。

局域网直连、应用本体留在自己手里、不走云、不信任第三方。

### 1.2 功能一览

| 模块 | 能力 |
|---|---|
| **应用页** | 列出已安装应用（第三方 / 系统 / 全部），带版本号与体积；搜索、全选；选「发送到」哪几台设备后一键推送，同步中可停止 |
| **设备页** | 手动添加 IP:端口；扫描同 WiFi 网段开着 ADB 端口的设备并逐个验证 ADB 可用性（✓ 可用显示销售名/Android 版本，可一键添加全部可用设备）；Android 11+ 扫码配对；改名/改 IP/改端口；测试连接；网络状态卡片显示本机 IP 与网关（热点主机 IP），一键「把网关添加为设备」+「对方 IP 怎么查？」引导；虚拟网卡（VPN/代理 TUN）识别与绕过 |
| **对比页** | 读取对方第三方应用版本逐项对比（本机更新 / 仅本机 / 对方更新 / 仅对方）；搜索框按应用名或包名过滤；一键勾选分类且已勾选项置顶；可推送、可反向拉回（对方 `pm path` → 拉 APK → 系统安装器确认） |
| **历史页** | 每次推送/拉回的结果与中文失败原因，最多 500 条 |
| **运行日志**（设置→诊断，或顶栏日志图标） | 记录连接、扫描、安装、签名冲突/超时跳过等事件，按级别筛选、清空、分享导出文本，最多 500 条并落盘 |
| **设置** | 语言跟随系统（英文默认 / 简体中文 / 繁体中文）、主题（跟随系统/浅色/深色）、使用引导、诊断（运行日志）、**Agent 外部接口**；**关于**：项目主页（GitHub 仓库）与「检查更新」（联网对比 GitHub Releases，发现新版本可在 App 内直接下载安装或打开发布页，支持 GitHub 直连 + 国内镜像回退） |
| **同步保活** | 前台服务 + WakeLock + WiFi 锁 + 主设备屏幕常亮，切后台/息屏不打断安装 |

### 1.3 工作方式

1. 目标设备提前开好 ADB：`adb tcpip 5555`，或 Android 11+ 无线调试且已在本 App 配对；
2. 主设备勾选应用、选目标设备，App 用内置 dadb（纯 Kotlin，无需 adb 二进制）推 APK 并安装：
   - 单 APK：`cmd package install -S <大小> -r`；
   - split APK：`install-create` → `install-write` → `install-commit`，读取真实报错文本归类中文失败原因；
3. 结果写入「历史」；签名冲突时可「卸载对方并重装」（**会清空对方该应用数据**），弹窗带警告且 **30 秒内未点确定则默认跳过重装**（不改动对方旧包，不卡住其它设备）；
4. 对比页可反向拉取：本机向对方 `pm path` → 拉 APK → 提交系统 `PackageInstaller` 弹窗安装。

> `-r` 只能覆盖安装，**不能降级**（`INSTALL_FAILED_VERSION_DOWNGRADE`）；降级需先卸载对方应用再装，数据会清空。

### 1.4 ADB 密钥与安全

- 首次启动在手机本地随机生成 RSA 2048 密钥对（`filesDir/adbkey/`），现场签自签 X.509 证书用于无线调试配对；APK 内不含任何密钥。
- ≤ v1.6.3 曾把固定私钥打包进 `assets/adbkey/` 并公开，v1.7.0 起自动作废旧密钥并重新生成，目标手机需重新扫码配对或重新点「允许 USB 调试」。
- ADB `tcpip` 是局域网明文 TCP，只应在可信 WiFi 下使用。

### 1.5 何时需要重新连接

- 目标重启后 `adbd` 不再监听 TCP：Android 11+ 重开无线调试并扫码；Android 10 及更早重新执行 `adb tcpip 5555`。
- Android 11+ 无线调试连接端口为随机高位端口，重开后会变，用「扫描」或「扫码配对」重新发现即可。

### 1.6 构建

- GitHub Actions（`.github/workflows/build.yml`）先跑单元测试，再打 release 包，产物附 `SHA256SUMS.txt`。
- 本地：`./gradlew assembleDebug`（Windows `gradlew.bat assembleDebug`）；测试 `./gradlew testDebugUnitTest`。
- release 需环境变量 `KEYSTORE_FILE`、`KEYSTORE_PASSWORD`、`KEY_ALIAS`、`KEY_PASSWORD`，缺省直接报错不回退 debug 签名。
- minSdk 26 / targetSdk 35 / JVM 17；release 开启 R8 + 资源压缩（约 10 MB）。
- 权限：相机（扫配对码）、通知（Android 13+）、前台服务 dataSync、WakeLock、网络（仅局域网）；不申请定位权限。

---

## 2. Agent 外部接口（手机端后台服务）

在主设备（装了 AppSync 的手机）上运行一个**局域网 HTTP 服务**，把 AppSync 自身的同步能力暴露给外部 AI Agent。这样当你对 Agent 说「**同步手机的应用**」时，Agent 直接调用本接口即可完成，无需人工点 UI。

### 2.1 开启与鉴权

1. 打开 AppSync → **设置 → Agent 外部接口**，打开开关。
2. 记下显示的**访问地址**（如 `http://192.168.43.10:1145`）和 **Bearer Token**；Token 可一键复制或重置（重置后旧 Token 立即失效）。
3. 服务以 Android 前台服务常驻，通知栏显示「Agent 接口运行中」；关闭开关即停止服务。
4. 鉴权规则：
   - **所有调用都必须带鉴权，包括本机回环**（`127.0.0.1` / `::1`）：请求头 `Authorization: Bearer <token>`。不再接受 URL 参数 `?token=`（会进日志/历史）。
   - 手机本地 CLI 的 token 保存：设置页复制后 `printf '%s' '<token>' > ~/.appsync_token && chmod 600 ~/.appsync_token`，或 `export APPSYNC_TOKEN=<token>`。
   - 鉴权失败按来源 IP 限速（1 分钟内失败超过 10 次返回 `429`）；请求行/请求头/请求体都有大小上限。
5. 端口默认 `1145`，可在设置页修改（1024–65535）。**仅监听同一 WiFi / 热点局域网**，不放公网。

> 安全提示：该接口等同于「本机 AppSync 的操作权」，Token 只保存在本机，不要外泄；只在可信 WiFi 下开启，用毕可关闭开关。

### 2.2 让 Agent 接入（最简）

把下面这段交给你的 Agent（如 Claude / Cursor / 自定义 Agent），它会用 `curl` 调用：

```
AppSync 在本机局域网提供 HTTP 接口：
- 地址：http://<设置页显示的本机IP>:1145
- 鉴权：所有请求加请求头 Authorization: Bearer <设置页显示的Token>
- 当用户说「同步手机的应用」时：先 GET /status 与 GET /devices 确认设备和应用，
  然后 POST /command，body 为 {"action":"sync_apps","confirmAll":true}（全量须显式确认；也可带 packages / deviceIds 指定范围），
  返回 JSON 中的 success / total / records 即为结果。
```

### 2.3 接口一览（与 CLI 一一对应）

| 方法 | 路径 | 说明 | 对应 CLI |
|---|---|---|---|
| `GET` | `/` 或 `/status` | 服务信息：版本、端口、设备数、应用数、是否同步中、本机 IP | `appsync status` |
| `GET` | `/health` | 健康检查 | `appsync health` |
| `GET` | `/scan` | 扫描局域网并逐个验证 ADB 可用性，`?ports=5555,5000-5010` | `appsync scan [端口串]` |
| `POST` | `/connect` | 测试连接，body `{"host":"...","port":5555}` | `appsync connect <IP> [端口]` |
| `GET` | `/devices` | 已添加设备列表（含 `id`） | `appsync devices` |
| `POST` | `/devices` | 添加设备 `{"name":"...","host":"192.168.43.1","port":5555}`；或 `action=update` / `delete` 改删 | `appsync devices add/update/enable/disable/delete` |
| `PUT` | `/devices` | 按 `id` 改设备（name/host/port/enabled） | `appsync devices update` |
| `DELETE` | `/devices?id=...` | 按 `id` 删设备 | `appsync devices delete` |
| `GET` | `/apps` | 本机应用列表，`?filter=third_party\|system\|all` | `appsync apps [filter]` |
| `GET` | `/pending` | 待同步收件箱：对比全部已启用设备，汇总需更新应用与目标设备（排除名单除外） | `appsync pending` |
| `POST` | `/sync` | **核心：推送应用**，body 见下 | `appsync sync [k=v ...]` |
| `POST` | `/command` | 语义化命令入口 `{"action":"sync_apps"}`（也支持 `scan` / `stop`） | `appsync command <action>` |
| `POST` | `/stop` | 请求停止当前同步（中断当前传输，已完成记录保留） | `appsync stop` |
| `GET` | `/logs` | 运行日志，`?limit=100` | `appsync logs [条数]` |
| `DELETE` | `/logs` | 清空运行日志 | `appsync logs clear` |
| `GET` | `/history` | 同步历史，`?limit=100` | `appsync history [条数]` |
| `DELETE` | `/history` | 清空同步历史 | `appsync history clear` |
| `GET` | `/settings` | 当前设置：主题、端口、服务开关、本机 IP、运行状态（**不返回 token**） | `appsync settings` |
| `POST` | `/settings` | 修改设置，body 见下 | `appsync settings set <k=v>` |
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

- `packages`：要推送的包名数组；**省略或空数组 = 全部第三方应用，此时必须同时传 `"confirmAll": true`，否则返回 400**。
- `confirmAll`：全量同步显式确认，防误触发。
- `deviceIds`：目标设备 ID 数组（可从 `GET /devices` 获取）；**省略或空数组 = 全部已启用设备**。
- `filter`：`third_party`（默认）或 `all`（含系统应用）。
- 返回：`{"ok":true,"success":12,"total":13,"stopped":false,"records":[...]}`。

`POST /command` 支持 `action`：`sync_apps`（等同 `/sync`，也接受 `send_apps`、`同步应用`、`同步手机的应用`）、`scan`、`stop`。

**`POST /settings`**（每项可单独或组合传；改 `port` / `rotateToken` 会自动重启服务）

| 字段 | 取值 | 说明 |
|---|---|---|
| `theme` | `SYSTEM` / `LIGHT` / `DARK` | 应用主题 |
| `ignoredApps` | 数组 | 全局忽略名单（包名数组）；POST 可整体替换，或用 `ignore`/`unignore` 单个增删；全量同步自动跳过 |
| `language` | `SYSTEM` / `ZH_CN` / `ZH_TW` / `EN` | 应用内语言（界面/通知/接口 message；设置页也可切换） |
| `port` | `1024`–`65535` | 后台服务端口，改动后自动重启 |
| `agentEnabled` | `true` / `false` | 开启 / 关闭后台服务 |
| `rotateToken` | `true` | 重置 Bearer Token，旧 Token 立即失效并重启服务 |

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

# 4. 一句话同步全部应用（Agent 最常用）
curl -H "$AUTH" -H "Content-Type: application/json" \
  -X POST "$HOST/command" -d '{"action":"sync_apps","confirmAll":true}'

# 5. 只推送指定应用到指定设备
curl -H "$AUTH" -H "Content-Type: application/json" \
  -X POST "$HOST/sync" \
  -d '{"packages":["com.example.app1"],"deviceIds":["设备ID1"]}'

# 6. 查看运行日志 / 停止同步
curl -H "$AUTH" "$HOST/logs?limit=50"
curl -H "$AUTH" -X POST "$HOST/stop"

# 7. 查看与修改设置（主题 / 端口 / 服务开关 / 重置 token）
curl -H "$AUTH" "$HOST/settings"
curl -H "$AUTH" -H "Content-Type: application/json" -X POST "$HOST/settings" \
  -d '{"theme":"DARK","agentEnabled":true}'
curl -H "$AUTH" -H "Content-Type: application/json" -X POST "$HOST/settings" \
  -d '{"port":1146,"rotateToken":true}'

# 8. 服务控制 / 清空日志与历史 / 设备改删
curl -H "$AUTH" -H "Content-Type: application/json" -X POST "$HOST/service" -d '{"action":"restart"}'
curl -H "$AUTH" -X DELETE "$HOST/logs"
curl -H "$AUTH" -X DELETE "$HOST/history"
curl -H "$AUTH" -H "Content-Type: application/json" -X POST "$HOST/devices" \
  -d '{"action":"update","id":"设备ID","name":"新名称","enabled":false}'
curl -H "$AUTH" -X DELETE "$HOST/devices?id=设备ID"
```

> 手机本地执行时可用 `appsync <命令>` 代替以上 `curl`，同样需要 token（见上文保存方式）；见 `CLI.md`。

### 2.6 实现说明

- 纯 JDK `ServerSocket` 实现，无第三方 HTTP 库依赖；`AgentApiService`（前台服务保活）承载 `AgentHttpServer`。
- 同步任务与 UI 共用全局锁（SyncCoordinator）：已有同步在进行时返回 `409 Conflict`；任一入口的停止都会中断当前传输。同步前自动预检（同版/更高跳过、ABI/空间/签名检查），多设备并发 2 路，通知栏显示字节级进度。
- 同步过程复用 `SyncEngine` / `DeviceStore` / `AppScanner2` / `AdbClient`，与 UI 完全解耦，同步结果同样写入历史与运行日志。
- 参考的类似开源项目：`Cazriel/mcp-server`（Android 端本地 MCP HTTP 服务）、`termux-mcp`、`agent-droid-bridge`；本实现选择更轻量的自定义 REST 风格，专供 AppSync 自身能力。

### 2.7 更新同步规范（每次改动必做）

> **约定：任何功能、设置项、接口的新增或修改，都必须同步更新对应文档与命令行，不允许代码先行、文档滞后。**

一次更新至少检查并同步以下清单：

| 改动内容 | 必须同步 |
|---|---|
| 新增 / 修改**设置项**（含主题、端口、服务开关等） | `cli/appsync` 的 `settings` 子命令 + `CLI.md` 设置表 + `AGENT_API.md` `POST /settings` 字段表 + 应用内设置页 |
| 新增 / 修改 **HTTP 接口** | `AGENT_API.md` §2.3 接口一览表 + §2.4 参数 + §2.5 curl 示例 |
| 新增 / 修改 **CLI 命令** | `cli/appsync` 的 `usage()` + 实现分支 + `CLI.md` 命令速查与意图映射 |
| 新增 / 修改**用户可见功能** | `README.md`（中英功能一览/工作方式）+ `AGENT_API.md` §1.2 + 应用内 `HelpScreen.kt` |
| 版本号 / 构建变更 | `app/build.gradle.kts` + `README.md` 构建说明 |

校验标准：文档中列出的每个设置项/命令，都能在 `cli/appsync` 中找到对应实现；`cli/appsync` 中每个命令，都能在 `CLI.md` 与 `AGENT_API.md` 中查到说明。

---

## 3. 手机本地 CLI（`cli/appsync`）

如果 Agent 在**手机本地终端**（Termux 等）运行，可直接使用 `appsync` 命令，无需自己拼 HTTP 请求：

```sh
pkg install -y curl
cp cli/appsync "$PREFIX/bin/" && chmod +x "$PREFIX/bin/appsync"
appsync sync --yes    # 同步全部应用（全量须显式确认）
appsync settings set theme=DARK
appsync scan          # 扫描并验证可用设备
```

本机回环同样需要 token（`~/.appsync_token` 或 `APPSYNC_TOKEN`），命令覆盖扫描/连接/设备增删改/同步/停止/设置/日志/历史/服务控制全部操作，返回 JSON。完整命令表与「意图 → 命令」映射见 **`CLI.md`**。

---

## 4. 文档索引

| 文件 | 内容 |
|---|---|
| `README.md` | 项目简介、功能、构建、目录结构（中英双语） |
| `AGENT_API.md` | 本文档：功能汇总 + Agent 外部接口完整说明 |
| `CLI.md` | 手机本地 `appsync` CLI 说明，供外部 Agent 直接调用命令 |
| `cli/appsync` | CLI 脚本本体（POSIX sh + curl，零依赖） |
| 应用内「使用引导」 | 面向普通用户的图文操作说明（HelpScreen） |
| `app/src/main/java/com/lh/appsync/` | 全部源码，关键文件见 README 目录结构 |

> 注：接口返回的 `message` 文案跟随手机系统语言（英文 / 简体中文 / 繁体中文），JSON 字段名与 action 值不变。
