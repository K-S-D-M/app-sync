package com.lh.appsync

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

class SyncViewModel(app: Application) : AndroidViewModel(app) {

    private val store = DeviceStore(app)
    private val scanner = AppScanner2(app)
    private val engine = SyncEngine(app)
    private val adb = AdbClient(AdbKeyAssets.keyPair(app))

    private val _apps = MutableStateFlow<List<AppEntry>>(emptyList())
    val apps: StateFlow<List<AppEntry>> = _apps.asStateFlow()

    private val _filter = MutableStateFlow(AppFilter.THIRD_PARTY)
    val filter: StateFlow<AppFilter> = _filter.asStateFlow()

    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning.asStateFlow()

    private val _selected = MutableStateFlow<Set<String>>(emptySet())
    val selected: StateFlow<Set<String>> = _selected.asStateFlow()

    private val _themeMode = MutableStateFlow(ThemeMode.SYSTEM)
    val themeMode: StateFlow<ThemeMode> = _themeMode.asStateFlow()

    private val _devices = MutableStateFlow<List<TargetDevice>>(emptyList())
    val devices: StateFlow<List<TargetDevice>> = _devices.asStateFlow()

    private val _history = MutableStateFlow<List<SyncRecord>>(emptyList())
    val history: StateFlow<List<SyncRecord>> = _history.asStateFlow()

    private val _progress = MutableStateFlow<SyncEngine.Progress?>(null)
    val progress: StateFlow<SyncEngine.Progress?> = _progress.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    /** 当前同步/拉取任务句柄，用于停止 */
    private var syncJob: Job? = null

    /** 首页「发送到」要推送的设备ID集合；空 = 所有已启用设备 */
    private val _selectedDeviceIds = MutableStateFlow<Set<String>>(emptySet())
    val selectedDeviceIds: StateFlow<Set<String>> = _selectedDeviceIds.asStateFlow()

    private val _toast = MutableStateFlow<String?>(null)
    val toast: StateFlow<String?> = _toast.asStateFlow()

    // ---- 对比 ----
    private val _compareDevice = MutableStateFlow<TargetDevice?>(null)
    val compareDevice: StateFlow<TargetDevice?> = _compareDevice.asStateFlow()

    private val _compareItems = MutableStateFlow<List<DeviceCompare.CompareItem>>(emptyList())
    val compareItems: StateFlow<List<DeviceCompare.CompareItem>> = _compareItems.asStateFlow()

    private val _comparing = MutableStateFlow(false)
    val comparing: StateFlow<Boolean> = _comparing.asStateFlow()

    private val _compareSelected = MutableStateFlow<Set<String>>(emptySet())
    val compareSelected: StateFlow<Set<String>> = _compareSelected.asStateFlow()

    private val _compareHint = MutableStateFlow<String?>(null)
    val compareHint: StateFlow<String?> = _compareHint.asStateFlow()

    /** 对比页用的本机三方应用快照（不含系统应用），推送时从这里取 APK 条目 */
    private var compareLocalApps: Map<String, AppEntry> = emptyMap()

    /** 反向拉取（对方更新/仅对方有）：待拉取时记住设备信息，便于写入历史 */
    private var pullDevice: TargetDevice? = null

    // ---- 局域网发现 ----
    private val _found = MutableStateFlow<List<LanScanner.FoundDevice>>(emptyList())
    val found: StateFlow<List<LanScanner.FoundDevice>> = _found.asStateFlow()

    private val _scanningLan = MutableStateFlow(false)
    val scanningLan: StateFlow<Boolean> = _scanningLan.asStateFlow()

    // ---- 连接引导（P1）----
    // ---- 安装失败提醒（弹窗 + 系统通知）----
    private val _failureNotice = MutableStateFlow<SyncEngine.FailureNotice?>(null)
    val failureNotice: StateFlow<SyncEngine.FailureNotice?> = _failureNotice.asStateFlow()

    private val _guide = MutableStateFlow<ConnectGuide?>(null)
    val guide: StateFlow<ConnectGuide?> = _guide.asStateFlow()

    // ---- 无线调试扫码配对 ----
    private val _qrScanning = MutableStateFlow(false)
    val qrScanning: StateFlow<Boolean> = _qrScanning.asStateFlow()

    private val _pairing = MutableStateFlow(false)
    val pairing: StateFlow<Boolean> = _pairing.asStateFlow()

    private val _pairMessage = MutableStateFlow<String?>(null)
    val pairMessage: StateFlow<String?> = _pairMessage.asStateFlow()

    data class ConnectGuide(val host: String, val port: Int, val reason: String)

    init {
        viewModelScope.launch {
            _themeMode.value = store.loadThemeMode()
            _devices.value = store.loadDevices()
            _history.value = store.loadHistory()
        }
        refreshApps(rescan = true)
        viewModelScope.launch {
            InstallResultBus.event.collect { ev ->
                if (ev != null) onLocalInstallResult(ev)
            }
        }
    }

    /** 本机安装器结果（反向拉取时由系统弹窗确认后回调） */
    private fun onLocalInstallResult(ev: InstallResultBus.Event) {
        InstallResultBus.consume()
        val dev = pullDevice ?: return
        val ok = ev.status == android.content.pm.PackageInstaller.STATUS_SUCCESS
        val msg = if (ok) "从对方拉取安装成功" else InstallFailures.shortText(ev.message).ifBlank { "安装失败（状态 ${ev.status}）" }
        val local = _apps.value.firstOrNull { it.packageName == ev.packageName }
        val rec = SyncRecord(
            id = java.util.UUID.randomUUID().toString(),
            timestamp = System.currentTimeMillis(),
            deviceId = dev.id, deviceName = dev.name,
            packageName = ev.packageName, appLabel = local?.label ?: ev.packageName,
            versionName = local?.versionName ?: "", versionCode = local?.versionCode ?: 0L,
            success = ok, message = msg,
        )
        viewModelScope.launch {
            store.appendHistory(listOf(rec))
            _history.value = store.loadHistory()
            _toast.value = if (ok) "已从对方安装 ${local?.label ?: ev.packageName}" else "${local?.label ?: ev.packageName}：$msg"
            if (ok) refreshApps(rescan = false)
            pullDevice?.let { openCompare(it) }
        }
        if (!ok) {
            _failureNotice.value = SyncEngine.FailureNotice(
                appLabel = local?.label ?: ev.packageName, packageName = ev.packageName, deviceId = dev.id,
                deviceName = dev.name, rawMessage = ev.message,
                info = InstallFailures.classify(ev.message).let {
                    if (it.kind == InstallFailures.Kind.OTHER)
                        InstallFailures.Info(InstallFailures.Kind.OTHER, "拉取安装失败", ev.message.ifBlank { "系统安装器返回失败" })
                    else it
                },
            )
            SystemNotifier.notifyFailure(getApplication(), "拉取安装失败", ev.packageName, ev.message)
        }
    }

    fun setThemeMode(mode: ThemeMode) {
        _themeMode.value = mode
        viewModelScope.launch { store.saveThemeMode(mode) }
    }

    fun setFilter(f: AppFilter) {
        _filter.value = f
        refreshApps(rescan = true)
    }

    fun refreshApps(rescan: Boolean = true) {
        viewModelScope.launch {
            _scanning.value = true
            try {
                _apps.value = withContext(Dispatchers.IO) { scanner.scan(_filter.value) }
                if (rescan) _selected.value = emptySet()
            } finally {
                _scanning.value = false
            }
        }
    }

    fun toggleSelect(pkg: String) {
        _selected.value = if (pkg in _selected.value) _selected.value - pkg else _selected.value + pkg
    }

    fun selectAll(list: List<AppEntry>) {
        _selected.value = _selected.value + list.map { it.packageName }
    }

    fun clearSelection() { _selected.value = emptySet() }

    fun addDevice(name: String, host: String, port: Int) {
        viewModelScope.launch {
            val d = TargetDevice(id = UUID.randomUUID().toString(), name = name, host = host, port = port)
            _devices.value = _devices.value + d
            store.saveDevices(_devices.value)
        }
    }

    fun addDeviceFromFound(f: LanScanner.FoundDevice) {
        viewModelScope.launch {
            val dup = _devices.value.any { it.host == f.ip && it.port == f.port }
            if (dup) { _toast.value = "${f.ip} 已在列表中"; return@launch }
            val d = TargetDevice(id = UUID.randomUUID().toString(), name = "设备 ${f.ip}", host = f.ip, port = f.port)
            _devices.value = _devices.value + d
            store.saveDevices(_devices.value)
            _toast.value = "已添加 ${f.ip}"
        }
    }

    /** 编辑设备：改名称/IP/端口（用于对方换 IP 或改名） */
    fun updateDevice(id: String, name: String, host: String, port: Int) {
        viewModelScope.launch {
            _devices.value = _devices.value.map {
                if (it.id == id) it.copy(name = name.trim(), host = host.trim(), port = port) else it
            }
            store.saveDevices(_devices.value)
            _toast.value = "已更新设备信息"
        }
    }

    fun renameDevice(id: String, name: String) {
        val n = name.trim()
        if (n.isEmpty()) return
        viewModelScope.launch {
            _devices.value = _devices.value.map { if (it.id == id) it.copy(name = n) else it }
            store.saveDevices(_devices.value)
        }
    }

    fun removeDevice(id: String) {
        viewModelScope.launch {
            _devices.value = _devices.value.filterNot { it.id == id }
            store.saveDevices(_devices.value)
        }
    }

    fun testDevice(id: String) {
        viewModelScope.launch {
            val d = _devices.value.firstOrNull { it.id == id } ?: return@launch
            _busy.value = true
            try {
                val info = adb.connect(d.host, d.port)
                val now = System.currentTimeMillis()
                val market = info.marketName.trim()
                _devices.value = _devices.value.map {
                    if (it.id == id) {
                        val autoName = it.name.isBlank() || it.name == "设备 ${it.host}" ||
                            it.name == it.model || it.name.startsWith("${it.model} (") || it.name == it.marketName
                        it.copy(
                            name = if (market.isNotBlank() && autoName) market else it.name,
                            model = info.model, marketName = market,
                            androidVersion = info.androidVersion, lastSeen = now, lastConnected = now,
                        )
                    } else it
                }
                store.saveDevices(_devices.value)
                _toast.value = "已连接 ${market.ifBlank { info.model }}（Android ${info.androidVersion}）"
            } catch (e: Exception) {
                val msg = e.message ?: e.javaClass.simpleName
                _guide.value = ConnectGuide(d.host, d.port, msg.trim().take(200))
            } finally {
                _busy.value = false
            }
        }
    }

    fun dismissGuide() { _guide.value = null }

    // ---- 对比 ----
    fun openCompare(device: TargetDevice) {
        _compareDevice.value = device
        _compareItems.value = emptyList()
        _compareSelected.value = emptySet()
        _compareHint.value = null
        viewModelScope.launch {
            _comparing.value = true
            try {
                val remote = adb.remotePackages(device.host, device.port)
                // 对比始终用「第三方应用」：不随首页筛选变成系统/全部，避免系统应用混进「仅本机独有」
                val local = withContext(Dispatchers.IO) { scanner.scan(AppFilter.THIRD_PARTY) }
                compareLocalApps = local.associateBy { it.packageName }
                _compareItems.value = DeviceCompare.compare(local, remote)
            } catch (e: Exception) {
                _compareHint.value = "对比失败：${e.message ?: e.javaClass.simpleName}"
                _guide.value = ConnectGuide(device.host, device.port, (e.message ?: "连接失败").take(200))
            } finally {
                _comparing.value = false
            }
        }
    }

    fun closeCompare() { _compareDevice.value = null }

    fun toggleCompare(pkg: String) {
        _compareSelected.value = if (pkg in _compareSelected.value) _compareSelected.value - pkg else _compareSelected.value + pkg
    }

    /** 一键：本机可推的（本机更新/仅本机有），不含反向 */
    fun selectSyncable(items: List<DeviceCompare.CompareItem>) {
        _compareSelected.value = _compareSelected.value + items
            .filter { it.kind == DeviceCompare.DiffKind.LOCAL_NEWER || it.kind == DeviceCompare.DiffKind.ONLY_LOCAL }
            .map { it.packageName }
    }

    /** 一键：反向可拉的（对方更新/仅对方有） */
    fun selectPullable(items: List<DeviceCompare.CompareItem>) {
        _compareSelected.value = _compareSelected.value + items
            .filter { it.kind == DeviceCompare.DiffKind.REMOTE_NEWER || it.kind == DeviceCompare.DiffKind.ONLY_REMOTE }
            .map { it.packageName }
    }

    /** 一键添加：按差异类型勾选（可多选），不覆盖已选 */
    fun selectCompareByKinds(items: List<DeviceCompare.CompareItem>, kinds: Set<DeviceCompare.DiffKind>) {
        _compareSelected.value = _compareSelected.value + items
            .filter { it.kind in kinds }
            .map { it.packageName }
    }

    fun clearCompareSelection() { _compareSelected.value = emptySet() }

    /** 从对比页执行：本机新的推过去，对方新的拉回来 */
    fun syncFromCompare() {
        val device = _compareDevice.value ?: return
        val pkgs = _compareSelected.value
        if (pkgs.isEmpty()) { _toast.value = "请先勾选项目"; return }

        val items = _compareItems.value
        val pushPkgs = pkgs.filter { p -> items.any { it.packageName == p && (it.kind == DeviceCompare.DiffKind.LOCAL_NEWER || it.kind == DeviceCompare.DiffKind.ONLY_LOCAL) } }
        val pullPkgs = pkgs.filter { p -> items.any { it.packageName == p && (it.kind == DeviceCompare.DiffKind.REMOTE_NEWER || it.kind == DeviceCompare.DiffKind.ONLY_REMOTE) } }
        val localMap = compareLocalApps.ifEmpty { _apps.value.associateBy { it.packageName } }
        val targets = pushPkgs.mapNotNull { localMap[it] }
        if (targets.isEmpty() && pullPkgs.isEmpty()) { _toast.value = "选中的项不可同步"; return }

        viewModelScope.launch {
            _busy.value = true
            try {
                if (targets.isNotEmpty()) {
                    _progress.value = SyncEngine.Progress(appTotal = targets.size, deviceTotal = 1)
                    val records = engine.sync(targets, listOf(device), onProgress = { p -> _progress.value = p }) { f ->
                        _failureNotice.value = f
                        SystemNotifier.notifyFailure(getApplication(), f.info.title, "${f.appLabel} → ${f.deviceName}", f.info.detail)
                    }
                    store.appendHistory(records)
                    _history.value = store.loadHistory()
                    val ok = records.count { it.success }
                    if (pullPkgs.isEmpty()) _toast.value = "同步完成：成功 $ok / ${records.size}"
                    else _toast.value = "已推送：成功 $ok / ${records.size}，接着拉取 ${pullPkgs.size} 项…"
                }
                _progress.value = null
                if (pullPkgs.isNotEmpty()) pullFromDevice(device, pullPkgs)
                if (pullPkgs.isEmpty()) openCompare(device)
            } catch (e: Exception) {
                _toast.value = "同步出错：${e.message ?: e.javaClass.simpleName}"
            } finally {
                _busy.value = false
                _progress.value = null
            }
        }
    }

    /** 反向拉取：从对方手机 pm path → pull APK 到缓存 → 提交本机安装器（系统弹窗确认） */
    private suspend fun pullFromDevice(device: TargetDevice, pkgs: List<String>) {
        pullDevice = device
        val ctx = getApplication<Application>()
        var submitted = 0
        pkgs.forEach { pkg ->
            try {
                val paths = adb.remoteApkPaths(device.host, device.port, pkg)
                if (paths.isEmpty()) {
                    _toast.value = "对方设备找不到 ${pkg} 的 APK"
                    return@forEach
                }
                val dir = java.io.File(ctx.cacheDir, "pull/${pkg.replace('/', '_')}")
                dir.deleteRecursively()
                val files = adb.pullApks(device.host, device.port, paths, dir)
                LocalInstaller.install(ctx, pkg, files)
                submitted++
            } catch (e: Exception) {
                val msg = e.message ?: e.javaClass.simpleName
                _failureNotice.value = SyncEngine.FailureNotice(
                    appLabel = pkg, packageName = pkg, deviceId = device.id, deviceName = device.name,
                    rawMessage = msg, info = InstallFailures.Info(InstallFailures.Kind.CONNECTION, "拉取失败", msg.take(160)),
                )
                SystemNotifier.notifyFailure(ctx, "拉取失败", "$pkg ← ${device.name}", msg.take(160))
            }
        }
        if (submitted > 0) {
            _toast.value = "已提交系统安装 $submitted 项，请在弹窗中点「安装」"
        }
    }

    // ---- 局域网发现 ----
    private val _scanPorts = MutableStateFlow("5555")
    val scanPorts: StateFlow<String> = _scanPorts.asStateFlow()

    fun setScanPorts(text: String) { _scanPorts.value = text }

    /** 解析端口输入：逗号/空格分隔，支持范围（如 5555,5000-5010） */
    fun parsePorts(text: String): List<Int> {
        val out = mutableListOf<Int>()
        text.split(',', ' ', '，', ';', '\n').forEach { part ->
            val t = part.trim()
            if (t.isEmpty()) return@forEach
            if (t.contains('-')) {
                val (a, b) = t.split('-', limit = 2).map { it.trim().toIntOrNull() }
                if (a != null && b != null && a <= b && b - a <= 1000) out.addAll(a..b)
            } else {
                t.toIntOrNull()?.let { if (it in 1..65535) out.add(it) }
            }
        }
        return out.distinct().sorted()
    }

    fun scanLan() {
        val ports = parsePorts(_scanPorts.value).ifEmpty { listOf(5555) }
        viewModelScope.launch {
            _scanningLan.value = true
            _found.value = emptyList()
            try {
                _found.value = LanScanner.scan(getApplication(), ports)
                if (_found.value.isEmpty()) _toast.value = "没找到，检查端口是否正确（已扫 ${ports.joinToString(",")}）"
            } finally {
                _scanningLan.value = false
            }
        }
    }

    fun toggleDeviceSelected(id: String) {
        _selectedDeviceIds.value = if (id in _selectedDeviceIds.value) _selectedDeviceIds.value - id else _selectedDeviceIds.value + id
    }

    fun selectAllDevices(ids: List<String>) { _selectedDeviceIds.value = _selectedDeviceIds.value + ids }

    fun clearDeviceSelection() { _selectedDeviceIds.value = emptySet() }

    /** 当前要推送的设备：如果勾了“发送到”就只推这些，否则所有已启用设备 */
    fun targetDevices(): List<TargetDevice> {
        val enabled = _devices.value.filter { it.enabled }
        val picked = _selectedDeviceIds.value
        return if (picked.isEmpty()) enabled else enabled.filter { it.id in picked }
    }

    fun startSync() {
        val targets = _apps.value.filter { it.packageName in _selected.value }
        val devices = targetDevices()
        if (targets.isEmpty()) { _toast.value = "请先选择要同步的应用"; return }
        if (devices.isEmpty()) { _toast.value = if (_devices.value.isEmpty()) "请先添加目标设备" else "未选择目标设备"; return }

        syncJob = viewModelScope.launch {
            _busy.value = true
            _progress.value = SyncEngine.Progress(appTotal = targets.size, deviceTotal = devices.size)
            try {
                val records = engine.sync(targets, devices, onProgress = { p -> _progress.value = p }) { f ->
                    _failureNotice.value = f
                    SystemNotifier.notifyFailure(getApplication(), f.info.title, "${f.appLabel} → ${f.deviceName}", f.info.detail)
                }
                store.appendHistory(records)
                _history.value = store.loadHistory()
                val ok = records.count { it.success }
                _toast.value = "同步完成：成功 $ok / ${records.size}"
            } catch (e: CancellationException) {
                _toast.value = "已停止同步（未完成的项不再推送）"
                throw e
            } catch (e: Exception) {
                _toast.value = "同步出错：${e.message ?: e.javaClass.simpleName}"
            } finally {
                _busy.value = false
                _progress.value = null
                syncJob = null
            }
        }
    }

    /** 停止正在进行的同步/拉取 */
    fun stopSync() {
        engine.requestStop()
        syncJob?.cancel()
        syncJob = null
        _busy.value = false
        _progress.value = null
    }

    /** 签名冲突处理：卸载对方设备上的同名包，再立即重装本机这份 APK */
    fun resolveConflictAndInstall(f: SyncEngine.FailureNotice) {
        val device = _devices.value.firstOrNull { it.id == f.deviceId } ?: run {
            _toast.value = "设备已不存在"; return
        }
        viewModelScope.launch {
            _busy.value = true
            _failureNotice.value = null
            try {
                withContext(Dispatchers.IO) {
                    adb.uninstall(device.host, device.port, f.packageName)
                }
                _toast.value = "已卸载对方 ${f.appLabel}，正在重装…"
                val app = _apps.value.firstOrNull { it.packageName == f.packageName }
                if (app == null) {
                    _toast.value = "已卸载对方 ${f.appLabel}（本机列表找不到该应用，请手动重推）"
                    return@launch
                }
                val ok = withContext(Dispatchers.IO) {
                    try {
                        val ex = ApkExtractor.extract(getApplication(), app.packageName)
                        adb.install(device.host, device.port, ex.apkFiles)
                        true
                    } catch (e: Exception) {
                        android.util.Log.w("AppSync", "reinstall after uninstall failed: ${e.message}")
                        false
                    }
                }
                val msg = if (ok) "已卸载对方旧包并重装 ${app.label} 成功" else "已卸载对方旧包，但重装 ${app.label} 失败，请重试"
                val rec = SyncRecord(
                    id = java.util.UUID.randomUUID().toString(),
                    timestamp = System.currentTimeMillis(),
                    deviceId = device.id, deviceName = device.name,
                    packageName = app.packageName, appLabel = app.label,
                    versionName = app.versionName, versionCode = app.versionCode,
                    success = ok, message = msg,
                )
                store.appendHistory(listOf(rec))
                _history.value = store.loadHistory()
                ConflictRegistry.remove(f.packageName, f.deviceId)
                _toast.value = msg
                if (ok) {
                    if (_compareDevice.value?.id == device.id) openCompare(device)
                } else {
                    _failureNotice.value = f.copy(rawMessage = "卸载旧包后重装失败")
                }
            } catch (e: Exception) {
                _toast.value = "卸载失败：${e.message ?: e.javaClass.simpleName}"
            } finally {
                _busy.value = false
            }
        }
    }

    // ---- 扫码配对 ----
    fun startQrScan() {
        _qrScanning.value = true
        _pairMessage.value = null
    }
    fun stopQrScan() { _qrScanning.value = false }

    /** 扫码得到 QR 文本，开始：解析 -> 找 mDNS 配对端口 -> SPAKE2 配对 -> 找连接端口 -> 添加设备 */
    fun onQrScanned(raw: String) {
        _qrScanning.value = false
        val payload = WirelessDebugQr.parse(raw)
        if (payload == null) {
            _pairMessage.value = "不是 ADB 无线调试配对码\n（内容应为 WIFI:T:ADB;S:...;P:...;;）"
            return
        }
        _pairing.value = true
        _pairMessage.value = "正在配对 ${payload.serviceName}…"
        viewModelScope.launch {
            try {
                val ctx = getApplication<Application>()
                val svc = AdbMdns.findPairing(ctx, payload.serviceName, 20000)
                if (svc == null) {
                    _pairMessage.value = "找不到配对服务（mDNS）：\n确认对方停在「使用配对码配对设备」页面，且两台在同一 WiFi"
                    return@launch
                }
                val result = withContext(Dispatchers.IO) {
                    WirelessPairing.pair(ctx, svc.host, svc.port, payload.password)
                }
                if (!result.ok) {
                    _pairMessage.value = result.message
                    return@launch
                }

                // 配对成功：找 _adb-tls-connect 端口，再用它做 adb 连接
                val conn = AdbMdns.findConnect(ctx, 8000)
                val targetPort = conn?.port
                _pairMessage.value = if (targetPort != null)
                    "配对成功，正在连接 ${conn.host}:$targetPort…"
                else "配对成功，正在查找连接端口…"

                val host = conn?.host ?: svc.host
                val port = targetPort ?: 5555
                var model = ""
                var market = ""
                var androidVer = ""
                try {
                    val info = withContext(Dispatchers.IO) { adb.connect(host, port) }
                    model = info.model
                    market = info.marketName
                    androidVer = info.androidVersion
                } catch (e: Exception) {
                    _pairMessage.value = "配对成功，但连接失败：${e.message ?: e.javaClass.simpleName}"
                    return@launch
                }

                val shown = market.ifBlank { model }
                addDevice("${shown.ifBlank { "设备" }} ($host:$port)", host, port)
                _pairMessage.value = "配对成功：${shown.ifBlank { host }}（Android $androidVer）"
            } catch (e: Exception) {
                _pairMessage.value = "配对失败：${e.message ?: e.javaClass.simpleName}"
            } finally {
                _pairing.value = false
            }
        }
    }

    fun dismissFailureNotice() { _failureNotice.value = null }

    fun dismissPairMessage() { _pairMessage.value = null }

    fun consumeToast() { _toast.value = null }
}
