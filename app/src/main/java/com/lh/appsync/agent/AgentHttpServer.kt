package com.lh.appsync.agent

import com.lh.appsync.BuildConfig
import com.lh.appsync.R
import com.lh.appsync.adb.AdbClient
import com.lh.appsync.adb.AdbKeyAssets
import com.lh.appsync.adb.LanScanner
import com.lh.appsync.data.AppLanguage
import com.lh.appsync.data.AppLogger
import com.lh.appsync.data.AppScanner2
import com.lh.appsync.data.DeviceStore
import com.lh.appsync.data.L10n
import com.lh.appsync.data.TargetDevice
import com.lh.appsync.sync.PortParser
import com.lh.appsync.sync.SyncCoordinator
import com.lh.appsync.sync.SyncEngine
import com.lh.appsync.sync.SyncService
import com.lh.appsync.ui.AppFilter
import com.lh.appsync.ui.ThemeMode
import java.io.BufferedInputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * 轻量 HTTP 服务器（纯 JDK ServerSocket，无第三方依赖），供外部 Agent 通过局域网调用 app-sync 能力。
 * - Bearer token 鉴权（设置页可查看/重置；回环地址亦不免除 token 校验，不接受 URL 参数 token）
 * - 同步任务与 UI 共用 SyncCoordinator 全局锁，避免并发推送互相干扰
 * - 所有处理均在 IO 协程中执行，短连接逐个响应
 */
class AgentHttpServer(
    private val app: android.app.Application,
    private val port: Int,
    private val token: String
) {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var server: ServerSocket? = null
    private val running = AtomicBoolean(false)

    private val store = DeviceStore(app)
    private val scanner = AppScanner2(app)
    private val engine = SyncEngine(app)
    private val adb = AdbClient(AdbKeyAssets.keyPairOrNull(app))
    private val authLimiter = AuthRateLimiter()

    fun start(onError: (String) -> Unit) {
        if (!running.compareAndSet(false, true)) return
        scope.launch {
            try {
                val ss = ServerSocket()
                // 启用地址复用，避免重启时因 TIME_WAIT 导致绑定失败
                ss.reuseAddress = true
                ss.bind(java.net.InetSocketAddress(InetAddress.getByName("0.0.0.0"), port))
                server = ss
                AppLogger.i("AgentApi", "HTTP 服务已启动，监听 0.0.0.0:$port")
                while (running.get()) {
                    try {
                        val client = ss.accept()
                        scope.launch { handleClient(client) }
                    } catch (e: SocketException) {
                        if (running.get()) AppLogger.w("AgentApi", "接受连接异常：${e.message}")
                        break
                    }
                }
            } catch (e: Exception) {
                running.set(false)
                val msg = "HTTP 服务启动失败（端口 $port）：${e.message}"
                AppLogger.e("AgentApi", msg)
                onError(msg)
            }
        }
    }

    fun stop() {
        running.set(false)
        runCatching { server?.close() }
        server = null
        scope.cancel()
        AppLogger.i("AgentApi", "HTTP 服务已停止")
    }

    private suspend fun handleClient(client: java.net.Socket) {
        val sock = client
        try {
            sock.soTimeout = 120_000
            val remoteIp = sock.inetAddress?.hostAddress ?: "unknown"
            val req = try {
                HttpRequest.read(BufferedInputStream(sock.getInputStream())) ?: return
            } catch (e: HttpRequest.HttpError) {
                writeResponse(sock, e.code, JSONObject().put("ok", false).put("error", e.message ?: "bad request"))
                return
            }
            // 鉴权：所有来源（包括本设备回环地址）均须携带 Authorization: Bearer <token>，
            // 不再接受 ?token=（会进日志/历史）。失败按 IP 限速。
            if (authLimiter.isLimited(remoteIp)) {
                AppLogger.w("AgentApi", "鉴权失败限速：$remoteIp ${req.method} ${req.path}")
                writeResponse(sock, 429, JSONObject().put("ok", false).put("error", "too many auth failures, retry later"))
                return
            }
            if (!HttpRequest.isAuthorized(req.headers, token)) {
                val limited = authLimiter.recordFailure(remoteIp)
                AppLogger.w("AgentApi", "鉴权失败：$remoteIp ${req.method} ${req.path}" + if (limited) "（已触发限速）" else "")
                writeResponse(
                    sock,
                    if (limited) 429 else 401,
                    JSONObject().put("ok", false).put("error", L10n.get(R.string.agent_unauthorized))
                )
                return
            }
            authLimiter.recordSuccess(remoteIp)
            val jsonBody = runCatching { if (req.body.isBlank()) JSONObject() else JSONObject(req.body) }.getOrNull()
                ?: JSONObject()
            val (code, result) = dispatch(req.method, req.path, req.query, jsonBody)
            writeResponse(sock, code, result)
        } catch (e: Exception) {
            AppLogger.w("AgentApi", "请求处理异常：${e.message}")
            try {
                writeResponse(sock, 500, JSONObject().put("ok", false).put("error", e.message ?: "internal error"))
            } catch (_: Exception) {
            }
        } finally {
            try {
                sock.close()
            } catch (_: Exception) {
            }
        }
    }

    private suspend fun dispatch(
        method: String,
        path: String,
        query: Map<String, String>,
        body: JSONObject
    ): Pair<Int, JSONObject> {
        val p = path.trimEnd('/').ifEmpty { "/" }
        return try {
            when {
                p == "/" && method == "GET" -> 200 to info()
                p == "/status" && method == "GET" -> 200 to info()
                p == "/health" && method == "GET" -> 200 to JSONObject().put("ok", true).put("service", "appsync-agent-api")

                p == "/devices" && method == "GET" -> 200 to JSONObject()
                    .put("ok", true).put("devices", deviceArray(store.loadDevices()))

                p == "/devices" &&
                    method == "POST" &&
                    body.optString("action", "").lowercase() !in setOf("delete", "update") -> {
                    val host = body.optString("host", "").trim()
                    val port = body.optInt("port", 5555)
                    val name = body.optString("name", "").trim().ifBlank { L10n.get(R.string.sync_device_name, host) }
                    if (host.isBlank()) {
                        400 to JSONObject().put("ok", false).put("error", L10n.get(R.string.agent_host_required))
                    } else {
                        val list = store.loadDevices().toMutableList()
                        val exists = list.any { it.host == host && it.port == port }
                        if (!exists) {
                            list.add(TargetDevice(java.util.UUID.randomUUID().toString(), name, host, port))
                            store.saveDevices(list)
                        }
                        AppLogger.i("AgentApi", "已添加设备 $name $host:$port（${if (exists) "已存在" else "新增"}）")
                        200 to JSONObject().put("ok", true).put("added", !exists).put("devices", deviceArray(list))
                    }
                }

                p == "/apps" && method == "GET" -> {
                    val filter = when (query["filter"]?.lowercase()) {
                        "system" -> AppFilter.SYSTEM
                        "all" -> AppFilter.ALL
                        else -> AppFilter.THIRD_PARTY
                    }
                    val apps = scanner.scan(filter)
                    200 to JSONObject().put("ok", true).put(
                        "apps",
                        JSONArray().apply {
                            apps.forEach { a ->
                                put(
                                    JSONObject()
                                        .put("packageName", a.packageName)
                                        .put("label", a.label)
                                        .put("versionName", a.versionName)
                                        .put("versionCode", a.versionCode)
                                        .put("isSystem", a.isSystem)
                                )
                            }
                        }
                    )
                }

                p == "/scan" && method == "GET" -> {
                    val ports = PortParser.parse(query["ports"] ?: "5555").ifEmpty { listOf(5555) }
                    val found = LanScanner.scan(app, ports)
                    val results = JSONArray()
                    var okCount = 0
                    found.filterNot { it.isSelf }.forEach { f ->
                        val info = try {
                            adb.connect(f.ip, f.port)
                        } catch (_: Exception) {
                            null
                        }
                        if (info != null) okCount++
                        results.put(
                            JSONObject()
                                .put("ip", f.ip)
                                .put("port", f.port)
                                .put("adbOk", info != null)
                                .put("name", info?.marketName?.ifBlank { info.model } ?: "")
                                .put("model", info?.model ?: "")
                                .put("androidVersion", info?.androidVersion ?: "")
                                .put("isGateway", f.isGateway)
                        )
                    }
                    AppLogger.i("AgentApi", "扫描完成：候选设备 ${found.size} 台，ADB 连接可用 $okCount 台")
                    200 to JSONObject().put("ok", true).put("devices", results)
                }

                p == "/connect" && method == "POST" -> {
                    val host = body.optString("host", "").trim()
                    val port = body.optInt("port", 5555)
                    if (host.isBlank()) {
                        400 to JSONObject().put("ok", false).put("error", L10n.get(R.string.agent_host_required))
                    } else {
                        val info = try {
                            adb.connect(host, port)
                        } catch (_: Exception) {
                            null
                        }
                        AppLogger.log(
                            if (info != null) AppLogger.Level.I else AppLogger.Level.W,
                            "AgentApi",
                            "测试连接 $host:$port → ${if (info != null) "成功 ${info.marketName.ifBlank { info.model }}" else "失败"}"
                        )
                        if (info == null) {
                            200 to JSONObject().put("ok", false).put("error", L10n.get(R.string.agent_adb_connect_failed))
                        } else {
                            200 to JSONObject().put("ok", true).put("name", info.marketName)
                                .put("model", info.model).put("androidVersion", info.androidVersion)
                        }
                    }
                }

                // 待同步：对比全部已启用设备，汇总本设备版本较新或目标设备未安装的应用（忽略名单中的应用除外）
                p == "/pending" && method == "GET" -> {
                    val devices = store.loadDevices().filter { it.enabled }
                    val local = scanner.scan(AppFilter.THIRD_PARTY)
                    val excluded = store.loadExcluded()
                    val remotes = devices.map { d ->
                        d to runCatching { adb.remotePackages(d.host, d.port) }.getOrNull()
                    }
                    val items = JSONArray()
                    local.filter { it.packageName !in excluded }.forEach { app ->
                        val targets = JSONArray()
                        remotes.forEach { (d, remote) ->
                            if (remote != null) {
                                val rv = remote[app.packageName]
                                if (rv == null || rv < app.versionCode) {
                                    targets.put(
                                        JSONObject()
                                            .put("deviceId", d.id).put("deviceName", d.name)
                                            .put("remoteVersionCode", rv ?: -1L)
                                    )
                                }
                            }
                        }
                        if (targets.length() > 0) {
                            items.put(
                                JSONObject()
                                    .put("packageName", app.packageName).put("label", app.label)
                                    .put("versionName", app.versionName).put("versionCode", app.versionCode)
                                    .put("totalBytes", app.totalBytes).put("targets", targets)
                            )
                        }
                    }
                    200 to JSONObject().put("ok", true).put("pending", items)
                        .put("unreachableDevices", remotes.count { it.second == null })
                }

                // 核心功能：同步并推送应用。支持 packages（包名数组，省略时为全部第三方应用）与 deviceIds（设备 ID 数组，省略时为全部已启用设备）
                p == "/sync" && method == "POST" -> doSync(body)

                // 语义化命令入口，便于 Agent 按自然语言意图调用：{"action":"sync_apps"}
                p == "/command" && method == "POST" -> {
                    when (body.optString("action", "").lowercase()) {
                        "sync_apps", "send_apps", "同步应用", "同步手机的应用" -> doSync(body)
                        "scan" -> dispatch("GET", "/scan", query, body)
                        "stop" -> dispatch("POST", "/stop", query, body)
                        else -> 400 to JSONObject().put("ok", false)
                            .put("error", L10n.get(R.string.agent_unknown_action))
                    }
                }

                p == "/stop" && method == "POST" -> {
                    engine.requestStop()
                    AppLogger.i("AgentApi", "收到停止同步请求")
                    200 to JSONObject().put("ok", true).put("message", L10n.get(R.string.agent_stop_requested))
                }

                p == "/logs" && method == "GET" -> {
                    val limit = query["limit"]?.toIntOrNull()?.coerceIn(1, 500) ?: 100
                    val logs = AppLogger.snapshot().take(limit)
                    200 to JSONObject().put("ok", true).put(
                        "logs",
                        JSONArray().apply {
                            logs.forEach { e ->
                                put(
                                    JSONObject()
                                        .put("time", e.time)
                                        .put("level", e.level.name)
                                        .put("tag", e.tag)
                                        .put("message", e.message)
                                )
                            }
                        }
                    )
                }

                p == "/history" && method == "GET" -> {
                    val limit = query["limit"]?.toIntOrNull()?.coerceIn(1, 500) ?: 100
                    val hist = store.loadHistory().take(limit)
                    200 to JSONObject().put("ok", true).put(
                        "history",
                        JSONArray().apply {
                            hist.forEach { r ->
                                put(
                                    JSONObject()
                                        .put("timestamp", r.timestamp)
                                        .put("appLabel", r.appLabel)
                                        .put("packageName", r.packageName)
                                        .put("deviceName", r.deviceName)
                                        .put("success", r.success)
                                        .put("message", r.message)
                                )
                            }
                        }
                    )
                }

                // ---- 设置与配置管理（CLI 覆盖全部操作）----
                p == "/settings" && method == "GET" -> 200 to JSONObject()
                    .put("ok", true)
                    .put("theme", store.loadThemeMode().name)
                    .put("language", store.loadLanguage().name)
                    .put("ignoredApps", JSONArray(store.loadExcluded().sorted()))
                    .put("agentEnabled", AgentApiConfig.enabled(app))
                    .put("agentPort", AgentApiConfig.port(app))
                    .put("localIp", AgentApiConfig.localIp(app) ?: "")
                    .put("serviceRunning", AgentApiService.running)

                p == "/settings" && method == "POST" -> {
                    val changes = mutableListOf<String>()
                    var needRestart = false
                    var err: String? = null
                    val theme = body.optString("theme", "").trim().uppercase()
                    if (theme.isNotEmpty()) {
                        val mode = runCatching { ThemeMode.valueOf(theme) }.getOrNull()
                        if (mode == null) {
                            err = L10n.get(R.string.agent_theme_invalid)
                        } else {
                            store.saveThemeMode(mode)
                            changes.add("theme=$theme")
                        }
                    }
                    val language = body.optString("language", "").trim().uppercase()
                    if (err == null && language.isNotEmpty()) {
                        val lang = AppLanguage.entries.firstOrNull { it.name == language }
                        if (lang == null) {
                            err = L10n.get(R.string.agent_language_invalid)
                        } else {
                            store.saveLanguage(lang)
                            changes.add("language=$language")
                        }
                    }
                    // 全局忽略名单：ignoredApps 数组用于整体替换，ignore/unignore 用于处理单个包名
                    if (err == null && body.has("ignoredApps")) {
                        val arr = body.optJSONArray("ignoredApps")
                        if (arr == null) {
                            err = "ignoredApps must be an array"
                        } else {
                            val pkgs = (0 until arr.length()).mapNotNull { arr.optString(it).trim().ifBlank { null } }.toSet()
                            store.saveExcluded(pkgs)
                            changes.add("ignoredApps=${pkgs.size}")
                        }
                    }
                    val ignorePkg = body.optString("ignore", "").trim()
                    if (err == null && ignorePkg.isNotEmpty()) {
                        store.saveExcluded(store.loadExcluded() + ignorePkg)
                        changes.add("ignore=$ignorePkg")
                    }
                    val unignorePkg = body.optString("unignore", "").trim()
                    if (err == null && unignorePkg.isNotEmpty()) {
                        store.saveExcluded(store.loadExcluded() - unignorePkg)
                        changes.add("unignore=$unignorePkg")
                    }
                    val portOpt = body.optString("port", "").trim()
                    if (err == null && portOpt.isNotEmpty()) {
                        val np = portOpt.toIntOrNull()
                        if (np == null || np !in 1024..65535) {
                            err = L10n.get(R.string.agent_port_invalid_detail)
                        } else if (np != AgentApiConfig.port(app)) {
                            AgentApiConfig.setPort(app, np)
                            needRestart = true
                            changes.add("port=$np")
                        }
                    }
                    val enableOpt = body.optString("agentEnabled", "").trim().lowercase()
                    if (err == null) {
                        when (enableOpt) {
                            "true", "1", "on" -> {
                                AgentApiConfig.setEnabled(app, true)
                                AgentApiService.start(app)
                                changes.add("agentEnabled=true")
                            }
                            "false", "0", "off" -> {
                                AgentApiConfig.setEnabled(app, false)
                                AgentApiService.stop(app)
                                changes.add("agentEnabled=false")
                            }
                        }
                    }
                    if (err == null && body.optBoolean("rotateToken", false)) {
                        AgentApiConfig.rotateToken(app)
                        changes.add("token=rotated")
                        needRestart = true
                    }
                    if (err != null) {
                        400 to JSONObject().put("ok", false).put("error", err)
                    } else {
                        AppLogger.i("AgentApi", "设置变更：${changes.joinToString(", ").ifEmpty { "无" }}")
                        val res = JSONObject().put("ok", true)
                            .put("changed", changes)
                            .put("theme", store.loadThemeMode().name)
                            .put("language", store.loadLanguage().name)
                            .put("ignoredApps", JSONArray(store.loadExcluded().sorted()))
                            .put("agentPort", AgentApiConfig.port(app))
                            .put("agentEnabled", AgentApiConfig.enabled(app))
                        if (needRestart) {
                            AgentApiService.restart(app)
                            res.put("restarting", true)
                        }
                        200 to res
                    }
                }

                // 删除设备：DELETE /devices?id=xxx 或 POST /devices {"action":"delete","id":"xxx"}
                (p == "/devices" && method == "DELETE") ||
                    (p == "/devices" && method == "POST" && body.optString("action", "").lowercase() == "delete") -> {
                    val id = body.optString("id", "").ifBlank { query["id"] ?: "" }
                    val list = store.loadDevices().toMutableList()
                    val before = list.size
                    list.removeAll { it.id == id }
                    if (list.size == before) {
                        404 to JSONObject().put("ok", false).put("error", L10n.get(R.string.agent_device_not_found, id))
                    } else {
                        store.saveDevices(list)
                        AppLogger.i("AgentApi", "已删除设备 $id")
                        200 to JSONObject().put("ok", true).put("devices", deviceArray(list))
                    }
                }

                // 更新设备：PUT /devices 或 POST /devices {"action":"update", ...}（按 id 修改 name/host/port/enabled）
                (p == "/devices" && method == "PUT") ||
                    (p == "/devices" && method == "POST" && body.optString("action", "").lowercase() == "update") -> {
                    val id = body.optString("id", "")
                    val list = store.loadDevices().toMutableList()
                    val idx = list.indexOfFirst { it.id == id }
                    if (idx < 0) {
                        404 to JSONObject().put("ok", false).put("error", L10n.get(R.string.agent_device_not_found, id))
                    } else {
                        val old = list[idx]
                        val updated = old.copy(
                            name = body.optString("name", old.name).ifBlank { old.name },
                            host = body.optString("host", old.host).ifBlank { old.host },
                            port = body.optInt("port", old.port).takeIf { it in 1..65535 } ?: old.port,
                            enabled = if (body.has("enabled")) body.optBoolean("enabled") else old.enabled
                        )
                        list[idx] = updated
                        store.saveDevices(list)
                        AppLogger.i("AgentApi", "已更新设备 ${updated.name} ${updated.host}:${updated.port} enabled=${updated.enabled}")
                        200 to JSONObject().put("ok", true).put(
                            "device",
                            JSONObject()
                                .put("id", updated.id).put("name", updated.name).put("host", updated.host)
                                .put("port", updated.port).put("enabled", updated.enabled)
                        )
                    }
                }

                // 清空日志与历史记录
                p == "/logs" && method == "DELETE" -> {
                    AppLogger.clear()
                    200 to JSONObject().put("ok", true).put("message", L10n.get(R.string.agent_logs_cleared))
                }
                p == "/history" && method == "DELETE" -> {
                    store.clearHistory()
                    AppLogger.i("AgentApi", "清空同步历史")
                    200 to JSONObject().put("ok", true).put("message", L10n.get(R.string.agent_history_cleared))
                }

                // 服务自身控制接口（CLI）：{"action":"stop"|"restart"}
                p == "/service" && method == "POST" -> when (body.optString("action", "").lowercase()) {
                    "stop" -> {
                        AgentApiConfig.setEnabled(app, false)
                        AppLogger.i("AgentApi", "CLI 请求停止服务")
                        Thread {
                            try {
                                Thread.sleep(200)
                            } catch (_: InterruptedException) {}
                            AgentApiService.stop(app)
                        }.start()
                        200 to JSONObject().put("ok", true).put("message", L10n.get(R.string.agent_service_will_stop))
                    }
                    "restart" -> {
                        AgentApiService.restart(app)
                        200 to JSONObject().put("ok", true).put("message", L10n.get(R.string.agent_service_will_restart))
                    }
                    else -> 400 to JSONObject().put("ok", false).put("error", L10n.get(R.string.agent_service_action_invalid))
                }

                else -> 404 to JSONObject().put("ok", false).put("error", "not found: $method $p")
            }
        } catch (e: Exception) {
            AppLogger.e("AgentApi", "接口异常 $method $p：${e.message}")
            500 to JSONObject().put("ok", false).put("error", e.message ?: "internal error")
        }
    }

    private suspend fun doSync(body: JSONObject): Pair<Int, JSONObject> {
        // 全量同步须显式确认：未传入 packages 且 confirmAll 不为 true 时直接拒绝，以防误触发全部应用的推送
        val pkgsPre = body.optJSONArray("packages")
        if ((pkgsPre == null || pkgsPre.length() == 0) && !body.optBoolean("confirmAll", false)) {
            return 400 to JSONObject().put("ok", false)
                .put("error", L10n.get(R.string.agent_confirm_all_required))
        }
        if (SyncCoordinator.isRunning()) {
            return 409 to JSONObject().put("ok", false).put("error", L10n.get(R.string.sync_sync_already_running))
        }
        try {
            val allDevices = store.loadDevices().filter { it.enabled }
            val devIds = body.optJSONArray("deviceIds")?.let { arr ->
                (0 until arr.length()).map { arr.optString(it) }.toSet()
            }
            val devices = if (devIds.isNullOrEmpty()) allDevices else allDevices.filter { it.id in devIds }
            if (devices.isEmpty()) return 400 to JSONObject().put("ok", false).put("error", L10n.get(R.string.agent_no_target_devices))

            val allApps = scanner.scan(AppFilter.THIRD_PARTY)
            val pkgs = body.optJSONArray("packages")?.let { arr ->
                (0 until arr.length()).map { arr.optString(it) }.toSet()
            }
            val ignored = store.loadExcluded()
            val targets = if (pkgs.isNullOrEmpty()) allApps.filter { it.packageName !in ignored } else allApps.filter { it.packageName in pkgs }
            if (targets.isEmpty()) return 400 to JSONObject().put("ok", false).put("error", L10n.get(R.string.agent_no_apps_to_push))

            AppLogger.i("AgentApi", "经外部接口触发同步：${targets.size} 个应用 → ${devices.size} 台设备")
            SyncService.start(app, L10n.get(R.string.agent_sync_triggered, targets.size))
            val records = engine.sync(targets, devices, onProgress = { p: SyncEngine.Progress ->
                SyncService.update(app, L10n.get(R.string.sync_progress_notification, p.currentApp, p.currentDevice, p.appIndex + 1, p.appTotal, p.bytes?.let { " · ${it.describe()}" } ?: ""))
            })
            store.appendHistory(records)
            val ok = records.count { it.success }
            val details = JSONArray().apply {
                records.forEach { r ->
                    put(
                        JSONObject()
                            .put("appLabel", r.appLabel)
                            .put("packageName", r.packageName)
                            .put("deviceName", r.deviceName)
                            .put("success", r.success)
                            .put("message", r.message)
                    )
                }
            }
            AppLogger.i("AgentApi", "外部接口同步已结束：成功 $ok / ${records.size}")
            return 200 to JSONObject()
                .put("ok", true)
                .put("success", ok)
                .put("total", records.size)
                .put("stopped", engine.isStopRequested())
                .put("records", details)
        } catch (e: IllegalStateException) {
            return 409 to JSONObject().put("ok", false).put("error", e.message ?: L10n.get(R.string.sync_sync_already_running_fallback))
        } finally {
            SyncService.stop(app)
        }
    }

    private suspend fun info(): JSONObject = JSONObject()
        .put("ok", true)
        .put("service", "AppSync Agent API")
        .put("version", BuildConfig.VERSION_NAME)
        .put("port", port)
        .put("devices", store.loadDevices().size)
        .put("apps", scanner.scan(AppFilter.THIRD_PARTY).size)
        .put("syncing", SyncCoordinator.isRunning())
        .put("localIp", AgentApiConfig.localIp(app))

    private suspend fun deviceArray(devices: List<TargetDevice>): JSONArray = JSONArray().apply {
        devices.forEach { d ->
            put(
                JSONObject()
                    .put("id", d.id)
                    .put("name", d.name)
                    .put("host", d.host)
                    .put("port", d.port)
                    .put("model", d.model)
                    .put("marketName", d.marketName)
                    .put("androidVersion", d.androidVersion)
                    .put("enabled", d.enabled)
                    .put("lastConnected", d.lastConnected)
            )
        }
    }

    /** 写 HTTP JSON 响应 */
    private fun writeResponse(sock: java.net.Socket, code: Int, json: JSONObject) {
        val reason = when (code) {
            200 -> "OK"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            404 -> "Not Found"
            409 -> "Conflict"
            413 -> "Payload Too Large"
            414 -> "URI Too Long"
            429 -> "Too Many Requests"
            431 -> "Request Header Fields Too Large"
            else -> "Internal Server Error"
        }
        val payload = json.toString().toByteArray(StandardCharsets.UTF_8)
        val out: OutputStream = sock.getOutputStream()
        val header = "HTTP/1.1 $code $reason\r\n" +
            "Content-Type: application/json; charset=utf-8\r\n" +
            "Content-Length: ${payload.size}\r\n" +
            "Cache-Control: no-store\r\n" +
            "Connection: close\r\n\r\n"
        out.write(header.toByteArray(StandardCharsets.US_ASCII))
        out.write(payload)
        out.flush()
    }
}
