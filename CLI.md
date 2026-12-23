# AppSync CLI：外部 Agent 调用说明

> 本文档供**外部 Agent**阅读：按照下述方式，在手机本地通过命令行调用 AppSync 的全部能力，包括同步应用、扫描与连接设备、管理设备、修改设置，以及查看日志与历史等。
>
> **同步约定**：AppSync 每新增或修改一个设置项或功能，均会同步新增对应的 `appsync` 子命令并更新本文档；命令与本文档保持一一对应（详见 `AGENT_API.md` 第 2.7 节）。

## 1. 概述

`appsync` 是运行于**手机本地终端**（如 Termux）的命令行工具，通过 `127.0.0.1:1145` 调用 AppSync 的后台服务。全部命令均返回 JSON，便于 Agent 解析。

- **本机回环调用同样需要 Token**：在 AppSync 设置页复制 Token 后保存一次：`printf '%s' '<token>' > ~/.appsync_token && chmod 600 ~/.appsync_token`（或 `export APPSYNC_TOKEN=<token>`）。Token 仅保存在本机，不得写入仓库或脚本。
- **前置条件**：AppSync 设置页中的「Agent 外部接口」已启用（默认端口 1145）。如已修改端口，可使用 `APPSYNC_PORT=新端口 appsync ...` 或 `export APPSYNC_PORT=新端口`。

## 2. 安装

在 Termux 中：

```sh
pkg install -y curl
cp cli/appsync "$PREFIX/bin/appsync"
chmod +x "$PREFIX/bin/appsync"
appsync help
```

安装后，可在任意目录执行 `appsync <命令>`。

## 3. Agent 调用约定

- 返回 JSON 中的 `message` 文案随设备系统语言切换（英文、简体中文或繁体中文），字段名不变；解析时应以字段为准，不应匹配文案。

- 命令格式为 `appsync <命令> [参数]`，标准输出（stdout）输出一行 JSON（`"ok":true` 表示成功）。
- 环境变量：`APPSYNC_HOST`（默认 `127.0.0.1`）、`APPSYNC_PORT`（默认 `1145`）、`APPSYNC_TOKEN` 或 `APPSYNC_TOKEN_FILE`（默认读取 `~/.appsync_token`，为必填项）。
- 若输出包含 `"错误：无法连接 AppSync 服务"`，表明服务未启用或端口配置不一致。
- 同步类命令耗时可能较长（需逐台设备安装），脚本超时已延长至 600 秒。

## 4. 命令速查

### 4.1 状态与帮助
| 命令 | 作用 |
|---|---|
| `appsync status` | 服务状态、设备数量、应用数量与本机 IP 地址 |
| `appsync health` | 健康检查 |
| `appsync help` | 完整帮助 |

### 4.2 扫描与连接
| 命令 | 作用 |
|---|---|
| `appsync scan [端口列表]` | 扫描局域网并逐台验证 ADB 可用性；默认端口为 `5555`，也可指定 `5555,5000-5010` |
| `appsync connect <IP 地址> [端口]` | 测试与目标设备的 ADB 连接 |

### 4.3 设备管理
| 命令 | 作用 |
|---|---|
| `appsync devices` | 列出已添加设备（含 `id`） |
| `appsync devices add <IP 地址> [端口] [名称]` | 添加设备 |
| `appsync devices update <ID> [name=.. host=.. port=.. enabled=true\|false]` | 修改设备 |
| `appsync devices enable <ID>` / `appsync devices disable <ID>` | 启用或停用设备 |
| `appsync devices delete <ID>` | 删除设备 |

### 4.4 应用与同步
| 命令 | 作用 |
|---|---|
| `appsync apps [third_party\|system\|all]` | 列出本机应用（含 `packageName`） |
| `appsync pending` | 待同步收件箱：对比已启用设备，仅列出待更新应用与目标设备 |
| `appsync sync --dry-run` | 预览同步（仅输出将调用的接口，不实际执行） |
| `appsync sync --yes` | 将全部第三方应用同步至全部已启用设备（全量同步须显式确认，也可使用 `confirmAll=true`） |
| `appsync sync packages=a.b,c.d deviceIds=ID1,ID2` | 仅推送指定应用至指定设备 |
| `appsync sync filter=all` | 同步范围包含系统应用 |
| `appsync command sync_apps confirmAll=true` | 语义命令入口，全量同步须显式确认 |
| `appsync stop` | 请求停止当前同步 |

### 4.5 日志与历史
| 命令 | 作用 |
|---|---|
| `appsync logs [条数]` | 查看运行日志（默认 100） |
| `appsync logs clear` | 清空日志 |
| `appsync history [条数]` | 查看同步历史（默认 100） |
| `appsync history clear` | 清空历史 |

### 4.6 设置与服务
| 命令 | 作用 |
|---|---|
| `appsync settings` | 查看当前设置（主题、端口、服务开关与本机 IP 地址；不返回 Token） |
| `appsync settings set theme=SYSTEM\|LIGHT\|DARK` | 修改主题 |
| `appsync settings set ignore=<包名>` / `unignore=<包名>` | 加入或移出全局忽略名单（全选与一键同步时自动跳过） |
| `appsync settings set language=SYSTEM\|ZH_CN\|ZH_TW\|EN` | 修改应用内语言 |
| `appsync settings set port=1146` | 修改服务端口（服务自动重启） |
| `appsync settings set agentEnabled=true\|false` | 启用或停用后台服务 |
| `appsync settings set rotateToken=true` | 重置鉴权 Token（服务自动重启） |
| `appsync service restart` / `appsync service stop` | 重启或停止后台服务 |

## 5. 用户意图与命令映射

| 用户意图 | 执行命令 |
|---|---|
| 「将手机中的应用同步至其他设备」 | 先执行 `appsync pending` 查看待同步项，可执行 `appsync sync --dry-run` 预览，确认后执行 `appsync sync --yes` |
| 「哪些设备当前可用？」 | `appsync scan` |
| 「将目标设备添加至设备列表」 | `appsync devices add <目标设备 IP 地址>` |
| 「仅同步指定的一个应用」 | `appsync sync packages=<包名>` |
| 「切换至深色模式」 | `appsync settings set theme=DARK` |
| 「修改服务端口」 | `appsync settings set port=1146` |
| 「启用或停用后台接口」 | `appsync settings set agentEnabled=true` / `appsync settings set agentEnabled=false` |
| 「重置访问 Token」 | `appsync settings set rotateToken=true` |
| 「同步失败时应如何排查原因？」 | `appsync logs 50` / `appsync history 50` |
| 「清空日志或历史记录」 | `appsync logs clear` / `appsync history clear` |
| 「停止当前同步」 | `appsync stop` |

## 6. HTTP 接口说明

CLI 是 HTTP 接口的封装；如 Agent 不通过 shell 调用，也可直接访问本机 `http://127.0.0.1:1145`：

- `GET /status` `/health` `/settings` `/devices` `/apps` `/scan` `/logs` `/history`
- `POST /devices`（添加设备，或通过 `action=update|delete` 修改或删除设备）、`POST /connect`、`POST /sync`、`POST /command`、`POST /stop`、`POST /settings`、`POST /service`
- `DELETE /logs` `DELETE /history` `DELETE /devices?id=...`

完整字段说明与 Bearer Token 鉴权要求（本机回环调用同样适用）见 `AGENT_API.md`。
