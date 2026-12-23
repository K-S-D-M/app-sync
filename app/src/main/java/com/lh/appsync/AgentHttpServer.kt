package com.lh.appsync

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 轻量 HTTP 服务器（纯 JDK ServerSocket，无第三方依赖），供外部 Agent 通过局域网调用 app-sync 能力。
 * - Bearer token 鉴权（设置页可查看/重置）
 * - 同步任务串行 + 互斥，避免并发推送互相干扰
 * - 所有处理都在 IO 协程，短连接逐个响应
 */
class AgentHttpServer(
    private val app: android.app.Application,
    private val port: Int,
    private val token: String,
) {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var server: ServerSocket? = null
    private val running = AtomicBoolean(false)

    private val store = DeviceStore(app)
    private val scanner = AppScanner2(app)
    private val engine = SyncEngine(app)
    private val adb = AdbClient(AdbKeyAssets.keyPair(app))
    private val syncLock = Any()
    private var syncing = false

    fun start(onError: (String) -> Unit) {
        if (!running.compareAndSet(false, true)) return
        scope.launch {
            try {
                val ss = ServerSocket()
                // 复用地址，避免重启时 TIME_WAIT 导致绑定失败
                ss.reuseAddress = true
                ss.bind(java.net.InetSocketAddress(InetAddress.getByName("0.0.0.0"), port))
                server = ss
                AppLogger.i("AgentApi", "HTTP 服务已启动，监听 0.0.0.0:$port")
                while (running.get()) {
                    try {
                        val client = ss.accept()
                        scope.launch { handleClient(client) }
                    } catch (e: SocketException) {
                        if (running.get()) AppLogger.w("AgentApi", "accept 异常：${e.message}")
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
            val reader = BufferedReader(InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8))
            val requestLine = reader.readLine() ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) {
                writeResponse(sock, 400, JSONObject().put("ok", false).put("error", "bad request"))
                return
            }
            val method = parts[0].uppercase()
            val rawTarget = parts[1]
            val qIdx = rawTarget.indexOf('?')
            val path = if (qIdx >= 0) rawTarget.substring(0, qIdx) else rawTarget
            val query = if (qIdx >= 0) parseQuery(rawTarget.substring(qIdx + 1)) else emptyMap()

            val headers = HashMap<String, String>()
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                val c = line.indexOf(':')
                if (c > 0) headers[line.substring(0, c).trim().lowercase()] = line.substring(c + 1).trim()
            }
            val bodyLen = headers["content-length"]?.toIntOrNull() ?: 0
            val body = if (bodyLen > 0 && bodyLen <= 4 * 1024 * 1024) {
                val buf = CharArray(bodyLen)
                var read = 0
                while (read < bodyLen) {
                    val n = reader.read(buf, read, bodyLen - read)
                    if (n < 0) break
                    read += n
                }
                String(buf, 0, read)
            } else ""

            // 鉴权：本机回环（手机本地 CLI）免 token；局域网调用需 Authorization: Bearer <token> 或 ?token=<token>
            val isLoopback = sock.inetAddress?.isLoopbackAddress == true
            val auth = headers["authorization"] ?: ""
            val bearer = auth.removePrefix("Bearer ").removePrefix("bearer ").trim()
            val tokenOk = isLoopback || bearer == token || query["token"] == token
            if (!tokenOk) {
                AppLogger.w("AgentApi", "鉴权失败：$method $path")
                writeResponse(sock, 401, JSONObject().put("ok", false).put("error", "unauthorized: 需要 Bearer token"))
                return
            }

            val jsonBody = runCatching { if (body.isBlank()) JSONObject() else JSONObject(body) }.getOrNull()
                ?: JSONObject()
            val (code, result) = dispatch(method, path, query, jsonBody)
            writeResponse(sock, code, result)
        } catch (e: Exception) {
            AppLogger.w("AgentApi", "请求处理异常：${e.message}")
            try {
                writeResponse(sock, 500, JSONObject().put("ok", false).put("error", e.message ?: "internal error"))
            } catch (_: Exception) {
            }
        } finally {
            try { sock.close() } catch (_: Exception) {
            }
        }
    }

    private suspend fun dispatch(
        method: String,
        path: String,
        query: Map<String, String>,
        body: JSONObject,
    ): Pair<Int, JSONObject> {
        val p = path.trimEnd('/').ifEmpty { "/" }
        return try {
            when {
                p == "/" && method == "GET" -> 200 to info()
                p == "/status" && method == "GET" -> 200 to info()
                p == "/health" && method == "GET" -> 200 to JSONObject().put("ok", true).put("service", "appsync-agent-api")

                p == "/devices" && method == "GET" -> 200 to JSONObject()
                    .put("ok", true).put("devices", deviceArray(store.loadDevices()))

                p == "/devices" && method == "POST" &&
                    body.optString("action", "").lowercase() !in setOf("delete", "update") -> {
                    val host = body.optString("host", "").trim()
                    val port = body.optInt("port", 5555)
                    val name = body.optString("name", "").trim().ifBlank { "设备 $host" }
                    if (host.isBlank()) 400 to JSONObject().put("ok", false).put("error", "host 不能为空")
                    else {
                        val list = store.loadDevices().toMutableList()
                        val exists = list.any { it.host == host && it.port == port }
                        if (!exists) {
                            list.add(TargetDevice(java.util.UUID.randomUUID().toString(), name, host, port))
                            store.saveDevices(list)
                        }
                        AppLogger.i("AgentApi", "添加设备 $name $host:$port（${if (exists) "已存在" else "新增"}）")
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
                    200 to JSONObject().put("ok", true).put("apps", JSONArray().apply {
                        apps.forEach { a ->
                            put(JSONObject()
                                .put("packageName", a.packageName)
                                .put("label", a.label)
                                .put("versionName", a.versionName)
                                .put("versionCode", a.versionCode)
                                .put("isSystem", a.isSystem))
                        }
                    })
                }

                p == "/scan" && method == "GET" -> {
                    val ports = parsePorts(query["ports"] ?: "5555")
                    val found = LanScanner.scan(app, ports)
                    val results = JSONArray()
                    var okCount = 0
                    found.filterNot { it.isSelf }.forEach { f ->
                        val info = try { adb.connect(f.ip, f.port) } catch (_: Exception) { null }
                        if (info != null) okCount++
                        results.put(JSONObject()
                            .put("ip", f.ip)
                            .put("port", f.port)
                            .put("adbOk", info != null)
                            .put("name", info?.marketName?.ifBlank { info.model } ?: "")
                            .put("model", info?.model ?: "")
                            .put("androidVersion", info?.androidVersion ?: "")
                            .put("isGateway", f.isGateway))
                    }
                    AppLogger.i("AgentApi", "扫描完成：候选 ${found.size} 个，ADB 可用 $okCount 个")
                    200 to JSONObject().put("ok", true).put("devices", results)
                }

                p == "/connect" && method == "POST" -> {
                    val host = body.optString("host", "").trim()
                    val port = body.optInt("port", 5555)
                    if (host.isBlank()) 400 to JSONObject().put("ok", false).put("error", "host 不能为空")
                    else {
                        val info = try { adb.connect(host, port) } catch (_: Exception) { null }
                        AppLogger.log(
                            if (info != null) AppLogger.Level.I else AppLogger.Level.W,
                            "AgentApi", "测试连接 $host:$port → ${if (info != null) "成功 ${info.marketName.ifBlank { info.model }}" else "失败"}",
                        )
                        if (info == null) 200 to JSONObject().put("ok", false).put("error", "ADB 连接失败")
                        else 200 to JSONObject().put("ok", true).put("name", info.marketName)
                            .put("model", info.model).put("androidVersion", info.androidVersion)
                    }
                }

                // 核心：同步/发送应用。支持 packages（包名数组，省略=全部第三方应用）与 deviceIds（设备ID数组，省略=全部已启用设备）
                p == "/sync" && method == "POST" -> doSync(body)

                // 语义化命令入口，方便 Agent 用自然语言意图对接：{"action":"sync_apps"}
                p == "/command" && method == "POST" -> {
                    when (body.optString("action", "").lowercase()) {
                        "sync_apps", "send_apps", "同步应用", "同步手机的应用" -> doSync(body)
                        "scan" -> dispatch("GET", "/scan", query, body)
                        "stop" -> dispatch("POST", "/stop", query, body)
                        else -> 400 to JSONObject().put("ok", false)
                            .put("error", "未知 action，支持 sync_apps / scan / stop")
                    }
                }

                p == "/stop" && method == "POST" -> {
                    engine.requestStop()
                    AppLogger.i("AgentApi", "收到停止同步请求")
                    200 to JSONObject().put("ok", true).put("message", "已请求停止（当前安装项完成后退出）")
                }

                p == "/logs" && method == "GET" -> {
                    val limit = query["limit"]?.toIntOrNull()?.coerceIn(1, 500) ?: 100
                    val logs = AppLogger.snapshot().take(limit)
                    200 to JSONObject().put("ok", true).put("logs", JSONArray().apply {
                        logs.forEach { e ->
                            put(JSONObject()
                                .put("time", e.time)
                                .put("level", e.level.name)
                                .put("tag", e.tag)
                                .put("message", e.message))
                        }
                    })
                }

                p == "/history" && method == "GET" -> {
                    val limit = query["limit"]?.toIntOrNull()?.coerceIn(1, 500) ?: 100
                    val hist = store.loadHistory().take(limit)
                    200 to JSONObject().put("ok", true).put("history", JSONArray().apply {
                        hist.forEach { r ->
                            put(JSONObject()
                                .put("timestamp", r.timestamp)
                                .put("appLabel", r.appLabel)
                                .put("packageName", r.packageName)
                                .put("deviceName", r.deviceName)
                                .put("success", r.success)
                                .put("message", r.message))
                        }
                    })
                }

                // ---- 设置与配置管理（CLI 覆盖所有操作）----
                p == "/settings" && method == "GET" -> 200 to JSONObject()
                    .put("ok", true)
                    .put("theme", store.loadThemeMode().name)
                    .put("agentEnabled", AgentApiConfig.enabled(app))
                    .put("agentPort", AgentApiConfig.port(app))
                    .put("agentToken", token)
                    .put("localIp", AgentApiConfig.localIp(app) ?: "")
                    .put("serviceRunning", AgentApiService.running)

                p == "/settings" && method == "POST" -> {
                    val changes = mutableListOf<String>()
                    var needRestart = false
                    var err: String? = null
                    val theme = body.optString("theme", "").trim().uppercase()
                    if (theme.isNotEmpty()) {
                        val mode = runCatching { ThemeMode.valueOf(theme) }.getOrNull()
                        if (mode == null) err = "theme 只能是 SYSTEM / LIGHT / DARK"
                        else {
                            store.saveThemeMode(mode)
                            changes.add("theme=$theme")
                        }
                    }
                    val portOpt = body.optString("port", "").trim()
                    if (err == null && portOpt.isNotEmpty()) {
                        val np = portOpt.toIntOrNull()
                        if (np == null || np !in 1024..65535) err = "port 需为 1024-65535"
                        else if (np != AgentApiConfig.port(app)) {
                            AgentApiConfig.setPort(app, np)
                            needRestart = true
                            changes.add("port=$np")
                        }
                    }
                    val enableOpt = body.optString("agentEnabled", "").trim().lowercase()
                    if (err == null) when (enableOpt) {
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
                    if (err == null && body.optBoolean("rotateToken", false)) {
                        AgentApiConfig.rotateToken(app)
                        changes.add("token=rotated")
                        needRestart = true
                    }
                    if (err != null) 400 to JSONObject().put("ok", false).put("error", err)
                    else {
                        AppLogger.i("AgentApi", "设置变更：${changes.joinToString(", ").ifEmpty { "无" }}")
                        val res = JSONObject().put("ok", true)
                            .put("changed", changes)
                            .put("theme", store.loadThemeMode().name)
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
                    if (list.size == before) 404 to JSONObject().put("ok", false).put("error", "设备不存在：$id")
                    else {
                        store.saveDevices(list)
                        AppLogger.i("AgentApi", "删除设备 $id")
                        200 to JSONObject().put("ok", true).put("devices", deviceArray(list))
                    }
                }

                // 更新设备：PUT /devices 或 POST /devices {"action":"update", ...}（按 id 改 name/host/port/enabled）
                (p == "/devices" && method == "PUT") ||
                    (p == "/devices" && method == "POST" && body.optString("action", "").lowercase() == "update") -> {
                    val id = body.optString("id", "")
                    val list = store.loadDevices().toMutableList()
                    val idx = list.indexOfFirst { it.id == id }
                    if (idx < 0) 404 to JSONObject().put("ok", false).put("error", "设备不存在：$id")
                    else {
                        val old = list[idx]
                        val updated = old.copy(
                            name = body.optString("name", old.name).ifBlank { old.name },
                            host = body.optString("host", old.host).ifBlank { old.host },
                            port = body.optInt("port", old.port).takeIf { it in 1..65535 } ?: old.port,
                            enabled = if (body.has("enabled")) body.optBoolean("enabled") else old.enabled,
                        )
                        list[idx] = updated
                        store.saveDevices(list)
                        AppLogger.i("AgentApi", "更新设备 ${updated.name} ${updated.host}:${updated.port} enabled=${updated.enabled}")
                        200 to JSONObject().put("ok", true).put("device", JSONObject()
                            .put("id", updated.id).put("name", updated.name).put("host", updated.host)
                            .put("port", updated.port).put("enabled", updated.enabled))
                    }
                }

                // 清空日志 / 历史
                p == "/logs" && method == "DELETE" -> {
                    AppLogger.clear()
                    200 to JSONObject().put("ok", true).put("message", "日志已清空")
                }
                p == "/history" && method == "DELETE" -> {
                    store.clearHistory()
                    AppLogger.i("AgentApi", "清空同步历史")
                    200 to JSONObject().put("ok", true).put("message", "历史已清空")
                }

                // 服务自身控制（CLI）：{"action":"stop"|"restart"}
                p == "/service" && method == "POST" -> when (body.optString("action", "").lowercase()) {
                    "stop" -> {
                        AgentApiConfig.setEnabled(app, false)
                        AppLogger.i("AgentApi", "CLI 请求停止服务")
                        Thread { try { Thread.sleep(200) } catch (_: InterruptedException) {}; AgentApiService.stop(app) }.start()
                        200 to JSONObject().put("ok", true).put("message", "服务将停止")
                    }
                    "restart" -> {
                        AgentApiService.restart(app)
                        200 to JSONObject().put("ok", true).put("message", "服务将重启")
                    }
                    else -> 400 to JSONObject().put("ok", false).put("error", "action 只能是 stop / restart")
                }

                else -> 404 to JSONObject().put("ok", false).put("error", "not found: $method $p")
            }
        } catch (e: Exception) {
            AppLogger.e("AgentApi", "接口异常 $method $p：${e.message}")
            500 to JSONObject().put("ok", false).put("error", e.message ?: "internal error")
        }
    }

    private suspend fun doSync(body: JSONObject): Pair<Int, JSONObject> {
        synchronized(syncLock) {
            if (syncing) return 409 to JSONObject().put("ok", false).put("error", "已有同步任务在进行中")
            syncing = true
        }
        try {
            engine.clearStop()
            val allDevices = store.loadDevices().filter { it.enabled }
            val devIds = body.optJSONArray("deviceIds")?.let { arr ->
                (0 until arr.length()).map { arr.optString(it) }.toSet()
            }
            val devices = if (devIds.isNullOrEmpty()) allDevices else allDevices.filter { it.id in devIds }
            if (devices.isEmpty()) return 400 to JSONObject().put("ok", false).put("error", "没有可用的目标设备")

            val allApps = scanner.scan(AppFilter.THIRD_PARTY)
            val pkgs = body.optJSONArray("packages")?.let { arr ->
                (0 until arr.length()).map { arr.optString(it) }.toSet()
            }
            val targets = if (pkgs.isNullOrEmpty()) allApps else allApps.filter { it.packageName in pkgs }
            if (targets.isEmpty()) return 400 to JSONObject().put("ok", false).put("error", "没有可推送的应用")

            AppLogger.i("AgentApi", "外部触发同步：${targets.size} 个应用 → ${devices.size} 台设备")
            SyncService.start(app, "Agent 接口触发同步 ${targets.size} 个应用…")
            val records = engine.sync(targets, devices, onProgress = { p: SyncEngine.Progress ->
                SyncService.update(app, "${p.currentApp} → ${p.currentDevice}（${p.appIndex + 1}/${p.appTotal}）")
            })
            store.appendHistory(records)
            val ok = records.count { it.success }
            val details = JSONArray().apply {
                records.forEach { r ->
                    put(JSONObject()
                        .put("appLabel", r.appLabel)
                        .put("packageName", r.packageName)
                        .put("deviceName", r.deviceName)
                        .put("success", r.success)
                        .put("message", r.message))
                }
            }
            AppLogger.i("AgentApi", "外部同步结束：成功 $ok / ${records.size}")
            return 200 to JSONObject()
                .put("ok", true)
                .put("success", ok)
                .put("total", records.size)
                .put("stopped", engine.isStopRequested())
                .put("records", details)
        } finally {
            SyncService.stop(app)
            synchronized(syncLock) { syncing = false }
        }
    }

    private suspend fun info(): JSONObject = JSONObject()
        .put("ok", true)
        .put("service", "AppSync Agent API")
        .put("version", BuildConfig.VERSION_NAME)
        .put("port", port)
        .put("devices", store.loadDevices().size)
        .put("apps", scanner.scan(AppFilter.THIRD_PARTY).size)
        .put("syncing", syncing)
        .put("localIp", AgentApiConfig.localIp(app))

    private suspend fun deviceArray(devices: List<TargetDevice>): JSONArray = JSONArray().apply {
        devices.forEach { d ->
            put(JSONObject()
                .put("id", d.id)
                .put("name", d.name)
                .put("host", d.host)
                .put("port", d.port)
                .put("model", d.model)
                .put("marketName", d.marketName)
                .put("androidVersion", d.androidVersion)
                .put("enabled", d.enabled)
                .put("lastConnected", d.lastConnected))
        }
    }

    /** 解析端口串：5555 / 5555,5000-5010 / 5555,37xxx */
    private fun parsePorts(raw: String): List<Int> {
        val out = LinkedHashSet<Int>()
        raw.split(',', ' ', ';').map { it.trim() }.filter { it.isNotEmpty() }.forEach { token ->
            val dash = token.indexOf('-')
            if (dash > 0) {
                val a = token.substring(0, dash).toIntOrNull()
                val b = token.substring(dash + 1).toIntOrNull()
                if (a != null && b != null && a in 1..65535 && b in a..65535) {
                    // 限制范围长度，避免一次扫爆
                    for (p in a..minOf(b, a + 255)) out.add(p)
                }
            } else {
                token.toIntOrNull()?.takeIf { it in 1..65535 }?.let { out.add(it) }
            }
        }
        return out.ifEmpty { listOf(5555) }.toList()
    }

    private fun parseQuery(raw: String): Map<String, String> {
        val out = HashMap<String, String>()
        raw.split("&").forEach { pair ->
            val i = pair.indexOf('=')
            if (i > 0) {
                val k = URLDecoder.decode(pair.substring(0, i), "UTF-8")
                val v = URLDecoder.decode(pair.substring(i + 1), "UTF-8")
                out[k] = v
            }
        }
        return out
    }

    private fun writeResponse(sock: java.net.Socket, code: Int, json: JSONObject) {
        val reason = when (code) {
            200 -> "OK"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            404 -> "Not Found"
            409 -> "Conflict"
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
