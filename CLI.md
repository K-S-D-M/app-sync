# AppSync CLI — 外部 Agent 调用说明

> 本文件供**外部 Agent**阅读：按下面的方式，在手机本地通过命令行调用 AppSync 的全部能力（同步应用、扫描连接设备、管理设备、更改设置、查看日志/历史等）。
>
> **同步约定**：App 每新增 / 修改一个设置项或功能，都会同步新增对应的 `appsync` 子命令并更新本文件；命令与本文件保持一一对应（详见 `AGENT_API.md` §2.7）。

## 1. 这是什么

`appsync` 是一个运行在**手机本地终端**（Termux 等）的命令行工具，通过 `127.0.0.1:1145` 调用 AppSync App 的后台服务。所有命令返回 JSON，便于 Agent 解析。

- **回环也需要 token**：在 App 设置页复制 token 后保存一次：`printf '%s' '<token>' > ~/.appsync_token && chmod 600 ~/.appsync_token`（或 `export APPSYNC_TOKEN=<token>`）。token 只存本机，不要写进仓库或脚本。
- **前置条件**：App 设置页 →「Agent 外部接口」已开启（默认端口 1145）。若改过端口，用 `APPSYNC_PORT=新端口 appsync ...` 或 `export APPSYNC_PORT=新端口`。

## 2. 安装

在 Termux 中：

```sh
pkg install -y curl
cp cli/appsync "$PREFIX/bin/appsync"
chmod +x "$PREFIX/bin/appsync"
appsync help
```

之后任意目录直接敲 `appsync <命令>`。

## 3. Agent 调用约定

- 返回 JSON 的 `message` 文案跟随手机系统语言（英文 / 简体中文 / 繁体中文），字段名不变，解析请以字段为准、不要匹配文案。

- 每条命令形如 `appsync <命令> [参数]`，stdout 输出一行 JSON（`"ok":true` 表示成功）。
- 环境变量：`APPSYNC_HOST`（默认 `127.0.0.1`）、`APPSYNC_PORT`（默认 `1145`）、`APPSYNC_TOKEN` / `APPSYNC_TOKEN_FILE`（默认读 `~/.appsync_token`，必需）。
- 若输出含 `"错误：连不上 AppSync 服务"`，说明服务未开启或端口不符。
- 同步类命令耗时可能较长（逐台安装），脚本已把超时放宽到 600 秒。

## 4. 命令速查（Agent 可直接照抄）

### 状态与帮助
| 命令 | 作用 |
|---|---|
| `appsync status` | 服务状态、设备数、应用数、本机 IP |
| `appsync health` | 健康检查 |
| `appsync help` | 完整帮助 |

### 扫描与连接
| 命令 | 作用 |
|---|---|
| `appsync scan [端口串]` | 扫描局域网并逐个验证 ADB 可用性；默认 `5555`，可 `5555,5000-5010` |
| `appsync connect <IP> [端口]` | 测试与目标设备 ADB 连接 |

### 设备管理
| 命令 | 作用 |
|---|---|
| `appsync devices` | 列出已添加设备（含 `id`） |
| `appsync devices add <IP> [端口] [名称]` | 添加设备 |
| `appsync devices update <ID> [name=.. host=.. port=.. enabled=true\|false]` | 修改设备 |
| `appsync devices enable <ID>` / `appsync devices disable <ID>` | 启用 / 停用设备 |
| `appsync devices delete <ID>` | 删除设备 |

### 应用与同步
| 命令 | 作用 |
|---|---|
| `appsync apps [third_party\|system\|all]` | 列出本机应用（含 `packageName`） |
| `appsync pending` | 待同步收件箱：对比已启用设备，只列需更新的应用与目标设备 |
| `appsync sync --dry-run` | 预演同步（只打印将调用的接口，不实际发送） |
| `appsync sync --yes` | 同步全部第三方应用到全部已启用设备（全量须显式确认，`confirmAll=true` 亦可） |
| `appsync sync packages=a.b,c.d deviceIds=ID1,ID2` | 只推送指定应用到指定设备 |
| `appsync sync filter=all` | 含系统应用一起同步 |
| `appsync command sync_apps confirmAll=true` | 语义命令，全量同步须显式确认 |
| `appsync stop` | 请求停止当前同步 |

### 日志与历史
| 命令 | 作用 |
|---|---|
| `appsync logs [条数]` | 查看运行日志（默认 100） |
| `appsync logs clear` | 清空日志 |
| `appsync history [条数]` | 查看同步历史（默认 100） |
| `appsync history clear` | 清空历史 |

### 设置与服务
| 命令 | 作用 |
|---|---|
| `appsync settings` | 查看当前设置（主题、端口、服务开关、本机 IP；不返回 token） |
| `appsync settings set theme=SYSTEM\|LIGHT\|DARK` | 更改主题 |
| `appsync settings set ignore=<包名>` / `unignore=<包名>` | 加入/移出全局忽略名单（全选与一键同步自动跳过） |
| `appsync settings set language=SYSTEM\|ZH_CN\|ZH_TW\|EN` | 更改应用内语言 |
| `appsync settings set port=1146` | 更改服务端口（自动重启服务） |
| `appsync settings set agentEnabled=true\|false` | 开启 / 关闭后台服务 |
| `appsync settings set rotateToken=true` | 重置鉴权 token（自动重启服务） |
| `appsync service restart` / `appsync service stop` | 重启 / 停止后台服务 |

## 5. 典型 Agent 意图 → 命令映射

| 用户/Agent 意图 | 执行命令 |
|---|---|
| 「把手机应用同步到其它设备」 | `appsync pending` | 待同步收件箱：对比已启用设备，只列需更新的应用与目标设备 |
| `appsync sync --dry-run` | 预演同步（只打印将调用的接口，不实际发送） |
| `appsync sync --yes` |
| 「看看哪些设备能用」 | `appsync scan` |
| 「把对方手机加进来」 | `appsync devices add <对方IP>` |
| 「只发某一个应用」 | `appsync sync packages=<包名>` |
| 「改成深色模式」 | `appsync settings set theme=DARK` |
| 「改一下服务端口」 | `appsync settings set port=1146` |
| 「关闭 / 开启后台接口」 | `appsync settings set agentEnabled=false` / `true` |
| 「重置访问 token」 | `appsync settings set rotateToken=true` |
| 「同步失败了，查下原因」 | `appsync logs 50` / `appsync history 50` |
| 「清空日志 / 历史」 | `appsync logs clear` / `appsync history clear` |
| 「停止同步」 | `appsync stop` |

## 6. 底层 HTTP 接口（进阶）

CLI 是 HTTP 接口的封装；如 Agent 不走 shell，也可直接调用本机 `http://127.0.0.1:1145`：

- `GET /status` `/health` `/settings` `/devices` `/apps` `/scan` `/logs` `/history`
- `POST /devices`（新增，或 `action=update|delete` 改删）、`POST /connect` `POST /sync` `POST /command` `POST /stop` `POST /settings` `POST /service`
- `DELETE /logs` `DELETE /history` `DELETE /devices?id=...`

完整字段与 Bearer token 鉴权（回环同样需要）见 `AGENT_API.md`。
