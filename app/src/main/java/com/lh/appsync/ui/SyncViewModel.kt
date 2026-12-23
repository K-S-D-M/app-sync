package com.lh.appsync.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.lh.appsync.R
import com.lh.appsync.adb.AdbClient
import com.lh.appsync.adb.AdbKeyAssets
import com.lh.appsync.adb.AdbMdns
import com.lh.appsync.adb.LanScanner
import com.lh.appsync.adb.WirelessDebugQr
import com.lh.appsync.adb.WirelessPairing
import com.lh.appsync.data.AppEntry
import com.lh.appsync.data.AppLanguage
import com.lh.appsync.data.AppLogger
import com.lh.appsync.data.AppScanner2
import com.lh.appsync.data.ConflictRegistry
import com.lh.appsync.data.DeviceCompare
import com.lh.appsync.data.DeviceStore
import com.lh.appsync.data.InstallFailures
import com.lh.appsync.data.L10n
import com.lh.appsync.data.SyncRecord
import com.lh.appsync.data.TargetDevice
import com.lh.appsync.sync.ApkExtractor
import com.lh.appsync.sync.InstallResultBus
import com.lh.appsync.sync.LocalInstaller
import com.lh.appsync.sync.PortParser
import com.lh.appsync.sync.SyncEngine
import com.lh.appsync.sync.SyncService
import com.lh.appsync.sync.SystemNotifier
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

class SyncViewModel(app: Application) : AndroidViewModel(app) {

    companion object {
        /** 「卸载对方并重装」确认弹窗超时（秒）：超时未点确定则默认跳过重装，不卡住流程 */
        const val REINSTALL_CONFIRM_TIMEOUT_SEC = 30
    }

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

    private val _language = MutableStateFlow(AppLanguage.SYSTEM)
    val language: StateFlow<AppLanguage> = _language.asStateFlow()

    private val _devices = MutableStateFlow<List<TargetDevice>>(emptyList())
    val devices: StateFlow<List<TargetDevice>> = _devices.asStateFlow()

    private val _history = MutableStateFlow<List<SyncRecord>>(emptyList())
    val history: StateFlow<List<SyncRecord>> = _history.asStateFlow()

    private val _progress = MutableStateFlow<SyncEngine.Progress?>(null)
    val progress: StateFlow<SyncEngine.Progress?> = _progress.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    /** 已点“停止”，正在等当前这一项安装结束（此时按钮显示“正在停止…”） */
    private val _stopping = MutableStateFlow(false)
    val stopping: StateFlow<Boolean> = _stopping.asStateFlow()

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

    /** 已提交给系统安装器、但还没收到结果的拉取数量（全部返回后再刷新对比页，避免每装一个就重载一次） */
    private var pendingPullResults = 0

    // ---- 局域网发现 ----
    private val _found = MutableStateFlow<List<LanScanner.FoundDevice>>(emptyList())
    val found: StateFlow<List<LanScanner.FoundDevice>> = _found.asStateFlow()

    private val _scanningLan = MutableStateFlow(false)
    val scanningLan: StateFlow<Boolean> = _scanningLan.asStateFlow()

    /** 扫描结果正在逐个做 ADB 连接验证（true 时界面显示“验证中…”） */
    private val _verifyingFound = MutableStateFlow(false)
    val verifyingFound: StateFlow<Boolean> = _verifyingFound.asStateFlow()

    /** 验证扫描结果的协程句柄，重新扫描时取消旧的验证 */
    private var verifyJob: Job? = null

    /** 当前网络环境（本机 WiFi IP、热点网关 IP、是否开着 VPN/代理虚拟网卡）；null 表示还没检测 */
    private val _netInfo = MutableStateFlow<LanScanner.NetInfo?>(null)
    val netInfo: StateFlow<LanScanner.NetInfo?> = _netInfo.asStateFlow()

    /** 点扫描时发现虚拟网卡 → 非 null 时设备页弹出引导弹窗，建议关闭代理；关闭弹窗置回 null */
    private val _vpnNotice = MutableStateFlow<LanScanner.NetInfo?>(null)
    val vpnNotice: StateFlow<LanScanner.NetInfo?> = _vpnNotice.asStateFlow()

    // ---- 安装失败提醒（弹窗 + 系统通知）----
    private val _failureNotice = MutableStateFlow<SyncEngine.FailureNotice?>(null)
    val failureNotice: StateFlow<SyncEngine.FailureNotice?> = _failureNotice.asStateFlow()

    /** 「卸载对方并重装」确认弹窗的剩余秒数（0 = 无倒计时 / 非重装确认） */
    private val _reinstallCountdown = MutableStateFlow(0)
    val reinstallCountdown: StateFlow<Int> = _reinstallCountdown.asStateFlow()

    /** 重装确认超时任务句柄，弹窗关闭/确认时取消 */
    private var reinstallTimeoutJob: Job? = null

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

    // ---- 待同步收件箱 ----
    /** 一条待同步：本机应用 + 需要更新的目标设备（对方版本） */
    data class PendingTarget(val device: TargetDevice, val remoteVersionCode: Long)
    data class PendingItem(val app: AppEntry, val targets: List<PendingTarget>)

    private val _pending = MutableStateFlow<List<PendingItem>>(emptyList())
    val pending: StateFlow<List<PendingItem>> = _pending.asStateFlow()

    private val _pendingChecking = MutableStateFlow(false)
    val pendingChecking: StateFlow<Boolean> = _pendingChecking.asStateFlow()

    private val _ignoredApps = MutableStateFlow<Set<String>>(emptySet())
    val ignoredApps: StateFlow<Set<String>> = _ignoredApps.asStateFlow()

    /** 兼容旧命名：待同步排除名单即全局忽略名单（同一份数据） */
    val pendingExcluded: StateFlow<Set<String>> get() = ignoredApps

    /** 拉取进度文字（反向拉回字节进度） */
    private val _pullProgress = MutableStateFlow<String?>(null)
    val pullProgress: StateFlow<String?> = _pullProgress.asStateFlow()

    init {
        viewModelScope.launch {
            _themeMode.value = store.loadThemeMode()
            _language.value = store.loadLanguage()
            _devices.value = store.loadDevices()
            _history.value = store.loadHistory()
            _ignoredApps.value = store.loadExcluded()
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
        val rawMsg = ev.message
        if (!ok) {
            showFailureNotice(
                SyncEngine.FailureNotice(
                    appLabel = ev.packageName,
                    packageName = ev.packageName,
                    deviceId = dev.id,
                    deviceName = dev.name,
                    rawMessage = rawMsg,
                    info = InstallFailures.classify(rawMsg).let {
                        if (it.kind == InstallFailures.Kind.OTHER) {
                            InstallFailures.Info(InstallFailures.Kind.OTHER, L10n.get(R.string.sync_pull_install_failed_title), rawMsg.ifBlank { L10n.get(R.string.sync_installer_returned_failure) })
                        } else {
                            it
                        }
                    }
                )
            )
            SystemNotifier.notifyFailure(getApplication(), L10n.get(R.string.sync_pull_install_failed_title), ev.packageName, rawMsg)
        }
        viewModelScope.launch {
            // 安装完成后重新扫一次本机应用，拿到“刚装上的版本”，历史记录才准确
            // （旧逻辑取的是安装前列表，仅对方有的应用会记成 versionCode=0）
            val local = withContext(Dispatchers.IO) {
                scanner.scan(AppFilter.THIRD_PARTY).firstOrNull { it.packageName == ev.packageName }
            } ?: _apps.value.firstOrNull { it.packageName == ev.packageName }
            val label = local?.label ?: ev.packageName
            val msg = if (ok) L10n.get(R.string.sync_pull_install_success_history) else InstallFailures.shortText(rawMsg).ifBlank { L10n.get(R.string.sync_install_failed_status, ev.status) }
            val rec = SyncRecord(
                id = UUID.randomUUID().toString(),
                timestamp = System.currentTimeMillis(),
                deviceId = dev.id, deviceName = dev.name,
                packageName = ev.packageName, appLabel = label,
                versionName = local?.versionName ?: "", versionCode = local?.versionCode ?: 0L,
                success = ok, message = msg
            )
            store.appendHistory(listOf(rec))
            _history.value = store.loadHistory()
            _ignoredApps.value = store.loadExcluded()
            _toast.value = if (ok) L10n.get(R.string.sync_installed_from_peer, label) else L10n.get(R.string.sync_label_message, label, msg)
            if (ok) refreshApps(rescan = false)

            // 全部拉取结果都回来后，再刷新一次对比页
            pendingPullResults = (pendingPullResults - 1).coerceAtLeast(0)
            if (pendingPullResults == 0) {
                pullDevice?.let { d -> if (_compareDevice.value?.id == d.id) openCompare(d) }
            }
        }
    }

    fun setThemeMode(mode: ThemeMode) {
        _themeMode.value = mode
        viewModelScope.launch { store.saveThemeMode(mode) }
    }

    /** 切换应用内语言：持久化后由调用方 recreate Activity 立即生效 */
    fun setLanguage(language: AppLanguage, onSaved: () -> Unit = {}) {
        _language.value = language
        viewModelScope.launch {
            store.saveLanguage(language)
            onSaved()
        }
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
        if (pkg in _ignoredApps.value) return
        _selected.value = if (pkg in _selected.value) _selected.value - pkg else _selected.value + pkg
    }

    /** 全选自动跳过已忽略应用 */
    fun selectAll(list: List<AppEntry>) {
        _selected.value = _selected.value + list.filter { it.packageName !in _ignoredApps.value }.map { it.packageName }
    }

    fun clearSelection() {
        _selected.value = emptySet()
    }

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
            if (dup) {
                _toast.value = L10n.get(R.string.sync_device_already_in_list, f.ip)
                return@launch
            }
            // 名称优先级：已验证读到的销售名/型号 > 热点网关 > 默认 IP 名
            val label = f.deviceName.ifBlank { if (f.isGateway) L10n.get(R.string.sync_hotspot_host_name, f.ip) else L10n.get(R.string.sync_device_name, f.ip) }
            val d = TargetDevice(
                id = UUID.randomUUID().toString(),
                name = label,
                host = f.ip,
                port = f.port,
                model = f.model,
                marketName = f.marketName,
                androidVersion = f.androidVersion,
                lastSeen = if (f.adbOk == true) System.currentTimeMillis() else 0L,
                lastConnected = if (f.adbOk == true) System.currentTimeMillis() else 0L
            )
            _devices.value = _devices.value + d
            store.saveDevices(_devices.value)
            _toast.value = L10n.get(R.string.sync_device_added, label)
        }
    }

    /** 一键把扫描结果中所有 ADB 验证可用的设备加入列表（跳过已存在的） */
    fun addAllAvailableFound() {
        viewModelScope.launch {
            val candidates = LanScanner.availableDevices(_found.value)
            val existing = _devices.value.map { it.host to it.port }.toSet()
            val fresh = candidates.filterNot { (it.ip to it.port) in existing }
            if (fresh.isEmpty()) {
                _toast.value = L10n.get(R.string.sync_no_new_devices_to_add)
                return@launch
            }
            val now = System.currentTimeMillis()
            val added = fresh.map { f ->
                val label = f.deviceName.ifBlank { if (f.isGateway) L10n.get(R.string.sync_hotspot_host_name, f.ip) else L10n.get(R.string.sync_device_name, f.ip) }
                TargetDevice(
                    id = UUID.randomUUID().toString(),
                    name = label, host = f.ip, port = f.port,
                    model = f.model, marketName = f.marketName, androidVersion = f.androidVersion,
                    lastSeen = now, lastConnected = now
                )
            }
            _devices.value = _devices.value + added
            store.saveDevices(_devices.value)
            _toast.value = L10n.quantity(R.plurals.sync_available_devices_added, added.size)
        }
    }

    /** 把 WiFi 网关（连着对方手机热点时，网关就是对方手机 IP）一键添加为设备，端口默认 5555 */
    fun addGatewayDevice(gateway: String, port: Int = 5555) {
        viewModelScope.launch {
            val dup = _devices.value.any { it.host == gateway && it.port == port }
            if (dup) {
                _toast.value = L10n.get(R.string.sync_device_already_in_list, gateway)
                return@launch
            }
            val d = TargetDevice(id = UUID.randomUUID().toString(), name = L10n.get(R.string.sync_hotspot_host_name, gateway), host = gateway, port = port)
            _devices.value = _devices.value + d
            store.saveDevices(_devices.value)
            _toast.value = L10n.get(R.string.sync_hotspot_host_added, gateway, port)
        }
    }

    /** 编辑设备：改名称/IP/端口（用于对方换 IP 或改名） */
    fun updateDevice(id: String, name: String, host: String, port: Int) {
        viewModelScope.launch {
            _devices.value = _devices.value.map {
                if (it.id == id) it.copy(name = name.trim(), host = host.trim(), port = port) else it
            }
            store.saveDevices(_devices.value)
            _toast.value = L10n.get(R.string.sync_device_info_updated)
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
                        val autoName = it.name.isBlank() ||
                            it.name == "设备 ${it.host}" ||
                            it.name == L10n.get(R.string.sync_device_name, it.host) ||
                            it.name == it.model ||
                            it.name.startsWith("${it.model} (") ||
                            it.name == it.marketName
                        it.copy(
                            name = if (market.isNotBlank() && autoName) market else it.name,
                            model = info.model,
                            marketName = market,
                            androidVersion = info.androidVersion,
                            lastSeen = now,
                            lastConnected = now,
                            androidId = info.androidId.ifBlank { it.androidId },
                            serial = info.serial.ifBlank { it.serial }
                        )
                    } else {
                        it
                    }
                }
                store.saveDevices(_devices.value)
                AppLogger.i("Connect", "测试连接成功：${d.name} ${d.host}:${d.port} → ${market.ifBlank { info.model }} (Android ${info.androidVersion})")
                _toast.value = L10n.get(R.string.sync_connected_device, market.ifBlank { info.model }, info.androidVersion)
            } catch (e: Exception) {
                val msg = e.message ?: e.javaClass.simpleName
                AppLogger.w("Connect", "测试连接失败：${d.name} ${d.host}:${d.port} → $msg")
                // 无线调试端口变化时用 mDNS + 稳定身份自动找回新端口
                val recovered = tryRecoverDevice(d)
                if (recovered != null) {
                    _toast.value = L10n.get(R.string.sync_device_port_recovered, recovered.name, recovered.host, recovered.port)
                } else {
                    _guide.value = ConnectGuide(d.host, d.port, msg.trim().take(200))
                }
            } finally {
                _busy.value = false
            }
        }
    }

    fun dismissGuide() {
        _guide.value = null
    }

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
                // 对比列表图标：本机同包名应用优先用本机图标（含系统应用），本机没有保持默认
                _compareItems.value = withContext(Dispatchers.IO) {
                    DeviceCompare.compare(local, remote).map { item ->
                        if (item.icon != null) {
                            item
                        } else {
                            scanner.localLabelAndIcon(item.packageName)?.let { (label, icon) ->
                                item.copy(label = if (item.label == item.packageName) label else item.label, icon = icon)
                            } ?: item
                        }
                    }
                }
            } catch (e: Exception) {
                _compareHint.value = L10n.get(R.string.sync_compare_failed, e.message ?: e.javaClass.simpleName)
                _guide.value = ConnectGuide(device.host, device.port, (e.message ?: L10n.get(R.string.sync_connection_failed)).take(200))
            } finally {
                _comparing.value = false
            }
        }
    }

    fun closeCompare() {
        _compareDevice.value = null
    }

    fun toggleCompare(pkg: String) {
        if (pkg in _ignoredApps.value) return
        _compareSelected.value = if (pkg in _compareSelected.value) _compareSelected.value - pkg else _compareSelected.value + pkg
    }

    /** 一键：本机可推的（本机更新/仅本机有），不含反向 */
    fun selectSyncable(items: List<DeviceCompare.CompareItem>) {
        _compareSelected.value = _compareSelected.value + items
            .filter { (it.kind == DeviceCompare.DiffKind.LOCAL_NEWER || it.kind == DeviceCompare.DiffKind.ONLY_LOCAL) && it.packageName !in _ignoredApps.value }
            .map { it.packageName }
    }

    /** 一键：反向可拉的（对方更新/仅对方有） */
    fun selectPullable(items: List<DeviceCompare.CompareItem>) {
        _compareSelected.value = _compareSelected.value + items
            .filter { (it.kind == DeviceCompare.DiffKind.REMOTE_NEWER || it.kind == DeviceCompare.DiffKind.ONLY_REMOTE) && it.packageName !in _ignoredApps.value }
            .map { it.packageName }
    }

    /** 一键添加：按差异类型勾选（可多选），不覆盖已选 */
    fun selectCompareByKinds(items: List<DeviceCompare.CompareItem>, kinds: Set<DeviceCompare.DiffKind>) {
        _compareSelected.value = _compareSelected.value + items
            .filter { it.kind in kinds && it.packageName !in _ignoredApps.value }
            .map { it.packageName }
    }

    fun clearCompareSelection() {
        _compareSelected.value = emptySet()
    }

    /** 从对比页执行：本机新的推过去，对方新的拉回来 */
    fun syncFromCompare() {
        val device = _compareDevice.value ?: return
        val pkgs = _compareSelected.value
        if (pkgs.isEmpty()) {
            _toast.value = L10n.get(R.string.sync_select_items_first)
            return
        }
        if (_busy.value) {
            _toast.value = L10n.get(R.string.sync_sync_in_progress_wait)
            return
        }

        val items = _compareItems.value
        val pushPkgs = pkgs.filter { p -> items.any { it.packageName == p && (it.kind == DeviceCompare.DiffKind.LOCAL_NEWER || it.kind == DeviceCompare.DiffKind.ONLY_LOCAL) } }
        val pullPkgs = pkgs.filter { p -> items.any { it.packageName == p && (it.kind == DeviceCompare.DiffKind.REMOTE_NEWER || it.kind == DeviceCompare.DiffKind.ONLY_REMOTE) } }
        val localMap = compareLocalApps.ifEmpty { _apps.value.associateBy { it.packageName } }
        val targets = pushPkgs.mapNotNull { localMap[it] }
        if (targets.isEmpty() && pullPkgs.isEmpty()) {
            _toast.value = L10n.get(R.string.sync_selected_items_not_syncable)
            return
        }

        val app = getApplication<Application>()
        syncJob = viewModelScope.launch {
            _busy.value = true
            _stopping.value = false
            engine.clearStop()
            SyncService.start(app, L10n.get(R.string.sync_preparing_sync))
            try {
                if (targets.isNotEmpty()) {
                    _progress.value = SyncEngine.Progress(appTotal = targets.size, deviceTotal = 1)
                    val records = engine.sync(targets, listOf(device), onProgress = { p ->
                        _progress.value = p
                        updateProgressNotification(app, p)
                    }) { f ->
                        showFailureNotice(f)
                        SystemNotifier.notifyFailure(app, f.info.title, "${f.appLabel} → ${f.deviceName}", f.info.detail)
                    }
                    store.appendHistory(records)
                    _history.value = store.loadHistory()
                    _ignoredApps.value = store.loadExcluded()
                    val ok = records.count { it.success }
                    _toast.value = when {
                        engine.isStopRequested() -> L10n.get(R.string.sync_stopped_completed, ok, records.size)
                        pullPkgs.isEmpty() -> L10n.get(R.string.sync_sync_complete, ok, records.size)
                        else -> L10n.get(R.string.sync_pushed_then_pull, ok, records.size, pullPkgs.size)
                    }
                }
                _progress.value = null
                if (engine.isStopRequested()) {
                    // 停止后不再开始新的拉取
                } else if (pullPkgs.isNotEmpty()) {
                    SyncService.update(app, L10n.quantity(R.plurals.sync_pull_waiting_install_confirm, pullPkgs.size))
                    pullFromDevice(device, pullPkgs)
                } else {
                    openCompare(device)
                }
            } catch (e: CancellationException) {
                _toast.value = L10n.get(R.string.sync_sync_stopped_unfinished)
                throw e
            } catch (e: Exception) {
                _toast.value = L10n.get(R.string.sync_sync_error, e.message ?: e.javaClass.simpleName)
            } finally {
                SyncService.stop(app)
                _busy.value = false
                _stopping.value = false
                _progress.value = null
                syncJob = null
            }
        }
    }

    /** 反向拉取：从对方手机 pm path → pull APK 到缓存 → 提交本机安装器（系统弹窗确认） */
    private suspend fun pullFromDevice(device: TargetDevice, pkgs: List<String>) {
        pullDevice = device
        val ctx = getApplication<Application>()
        var submitted = 0
        pkgs.forEach { pkg ->
            if (engine.isStopRequested()) return@forEach
            try {
                val paths = adb.remoteApkPaths(device.host, device.port, pkg)
                if (paths.isEmpty()) {
                    _toast.value = L10n.get(R.string.sync_peer_apk_not_found, pkg)
                    return@forEach
                }
                val dir = java.io.File(ctx.cacheDir, "pull/${pkg.replace('/', '_')}")
                dir.deleteRecursively()
                val files = adb.pullApks(device.host, device.port, paths, dir) { bytes ->
                    _pullProgress.value = L10n.get(R.string.sync_pull_progress, pkg, bytes.describe())
                    SyncService.update(ctx, L10n.get(R.string.sync_pull_progress, pkg, bytes.describe()))
                }
                _pullProgress.value = null
                LocalInstaller.install(ctx, pkg, files)
                submitted++
                // 会话已提交（系统已把 APK 复制进安装会话），缓存里的副本可以立刻清掉，避免长期占用空间
                runCatching { dir.deleteRecursively() }
            } catch (e: Exception) {
                val msg = e.message ?: e.javaClass.simpleName
                showFailureNotice(
                    SyncEngine.FailureNotice(
                        appLabel = pkg,
                        packageName = pkg,
                        deviceId = device.id,
                        deviceName = device.name,
                        rawMessage = msg,
                        info = InstallFailures.Info(InstallFailures.Kind.CONNECTION, L10n.get(R.string.sync_pull_failed_title), msg.take(160))
                    )
                )
                SystemNotifier.notifyFailure(ctx, L10n.get(R.string.sync_pull_failed_title), "$pkg ← ${device.name}", msg.take(160))
            }
        }
        pendingPullResults = submitted
        if (submitted > 0) {
            _toast.value = L10n.quantity(R.plurals.sync_submitted_for_install, submitted)
        }
    }

    // ---- 局域网发现 ----
    private val _scanPorts = MutableStateFlow("5555")
    val scanPorts: StateFlow<String> = _scanPorts.asStateFlow()

    fun setScanPorts(text: String) {
        _scanPorts.value = text
    }

    /** 解析端口输入（与 Agent 共用 PortParser） */
    fun parsePorts(text: String): List<Int> = PortParser.parse(text)

    /** 重新检测当前网络（设备页进入时、扫描前后调用），结果给界面显示本机 IP / 网关 / 虚拟网卡状态 */
    fun refreshNetInfo() {
        viewModelScope.launch(Dispatchers.IO) {
            _netInfo.value = LanScanner.inspect(getApplication())
        }
    }

    fun dismissVpnNotice() {
        _vpnNotice.value = null
    }

    /**
     * 扫描局域网设备。
     * @param bypassVpn true = 用户已知开着代理仍要扫：绑定真实 WiFi 网卡直接发包，尝试绕过 VPN 的 TUN；
     *                  false = 先检测，发现虚拟网卡就不扫，弹 _vpnNotice 引导用户关闭代理
     */
    fun scanLan(bypassVpn: Boolean = false) {
        val ports = parsePorts(_scanPorts.value).ifEmpty { listOf(5555) }
        viewModelScope.launch {
            val app = getApplication<Application>()
            val info = LanScanner.inspect(app)
            _netInfo.value = info
            // 开着虚拟网卡且用户没选择“仍然扫描（绕过）”：不扫描假网段，弹窗提醒关闭
            if (info.vpnActive && !bypassVpn) {
                _vpnNotice.value = info
                _found.value = emptyList()
                return@launch
            }
            _scanningLan.value = true
            _found.value = emptyList()
            verifyJob?.cancel()
            try {
                val scanned = LanScanner.scan(app, ports, bypassVpn = bypassVpn)
                _found.value = scanned
                _netInfo.value = LanScanner.inspect(app)
                when {
                    scanned.isEmpty() && bypassVpn ->
                        _toast.value = L10n.get(R.string.sync_bypass_scan_no_results)
                    scanned.isEmpty() && info.wifiIp == null ->
                        _toast.value = L10n.get(R.string.sync_no_wifi_connected)
                    scanned.isEmpty() ->
                        _toast.value = L10n.get(R.string.sync_scan_not_found, ports.joinToString(","))
                }
                AppLogger.i("Scan", "局域网扫描完成：发现 ${scanned.size} 个候选（端口 ${ports.joinToString(",")}）")
                // 扫到候选后，逐个做 ADB 实际连接验证，标出真正可用的设备
                if (scanned.isNotEmpty()) verifyFoundDevices(scanned)
            } finally {
                _scanningLan.value = false
            }
        }
    }

    /**
     * 并发对每个候选做 ADB 握手验证（纯读 getprop，不改动设备），逐项回填可用性 + 设备信息。
     * 验证不占用全局 _busy，只更新扫描结果列表；重新扫描或离开时会取消旧任务。
     */
    private fun verifyFoundDevices(candidates: List<LanScanner.FoundDevice>) {
        verifyJob?.cancel()
        _verifyingFound.value = true
        verifyJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val sem = kotlinx.coroutines.sync.Semaphore(6) // 最多 6 路并发，避免占满资源
                val jobs = candidates.filterNot { it.isSelf }.map { f ->
                    async(Dispatchers.IO) {
                        sem.withPermit {
                            val result = runCatching { adb.connect(f.ip, f.port) }
                            f to result
                        }
                    }
                }
                // 每完成一台就立刻回填，界面可逐个看到「✓ 可用」
                for (job in jobs) {
                    val (f, result) = job.await()
                    val info = result.getOrNull()
                    val ok = info != null
                    if (ok) {
                        AppLogger.i("Scan", "ADB 验证可用：$f.ip:$f.port → ${info?.marketName?.ifBlank { info.model } ?: ""}")
                    } else {
                        AppLogger.d("Scan", "ADB 验证不可用：$f.ip:$f.port（${result.exceptionOrNull()?.javaClass?.simpleName ?: "未知"}）")
                    }
                    _found.value = _found.value.map {
                        if (it.ip == f.ip && it.port == f.port) {
                            it.copy(
                                adbOk = ok,
                                deviceName = info?.marketName?.trim().orEmpty()
                                    .ifBlank { info?.model?.trim().orEmpty() }
                                    .ifBlank { if (it.isGateway) L10n.get(R.string.sync_hotspot_host_name, it.ip) else "" },
                                model = info?.model?.trim().orEmpty(),
                                marketName = info?.marketName?.trim().orEmpty(),
                                androidVersion = info?.androidVersion?.trim().orEmpty()
                            )
                        } else {
                            it
                        }
                    }
                }
            } finally {
                _verifyingFound.value = false
            }
        }
    }

    fun toggleDeviceSelected(id: String) {
        _selectedDeviceIds.value = if (id in _selectedDeviceIds.value) _selectedDeviceIds.value - id else _selectedDeviceIds.value + id
    }

    fun selectAllDevices(ids: List<String>) {
        _selectedDeviceIds.value = _selectedDeviceIds.value + ids
    }

    fun clearDeviceSelection() {
        _selectedDeviceIds.value = emptySet()
    }

    /** 当前要推送的设备：如果勾了“发送到”就只推这些，否则所有已启用设备 */
    fun targetDevices(): List<TargetDevice> {
        val enabled = _devices.value.filter { it.enabled }
        val picked = _selectedDeviceIds.value
        return if (picked.isEmpty()) enabled else enabled.filter { it.id in picked }
    }

    /** 更新前台服务通知上的进度文字 */
    private fun updateProgressNotification(app: Application, p: SyncEngine.Progress) {
        if (p.finished || p.currentApp.isBlank()) return
        val dev = p.currentDevice.ifBlank { L10n.get(R.string.sync_preparing) }
        val bytesText = p.bytes?.let { " · ${it.describe()}" } ?: ""
        SyncService.update(app, L10n.get(R.string.sync_progress_notification, p.currentApp, dev, p.appIndex + 1, p.appTotal, bytesText))
    }

    fun startSync() {
        val targets = _apps.value.filter { it.packageName in _selected.value && it.packageName !in _ignoredApps.value }
        val devices = targetDevices()
        if (targets.isEmpty()) {
            _toast.value = L10n.get(R.string.sync_select_apps_first)
            return
        }
        if (devices.isEmpty()) {
            _toast.value = if (_devices.value.isEmpty()) L10n.get(R.string.sync_add_target_device_first) else L10n.get(R.string.sync_no_target_device_selected)
            return
        }
        if (_busy.value) {
            _toast.value = L10n.get(R.string.sync_sync_in_progress_wait)
            return
        }

        val app = getApplication<Application>()
        syncJob = viewModelScope.launch {
            _busy.value = true
            _stopping.value = false
            engine.clearStop()
            _progress.value = SyncEngine.Progress(appTotal = targets.size, deviceTotal = devices.size)
            SyncService.start(app, L10n.get(R.string.sync_preparing_sync_apps_to_devices, targets.size, devices.size))
            try {
                val records = engine.sync(targets, devices, onProgress = { p ->
                    _progress.value = p
                    updateProgressNotification(app, p)
                }) { f ->
                    showFailureNotice(f)
                    SystemNotifier.notifyFailure(app, f.info.title, "${f.appLabel} → ${f.deviceName}", f.info.detail)
                }
                store.appendHistory(records)
                _history.value = store.loadHistory()
                _ignoredApps.value = store.loadExcluded()
                val ok = records.count { it.success }
                _toast.value = if (engine.isStopRequested()) {
                    L10n.get(R.string.sync_sync_stopped_completed_items, records.size, ok)
                } else {
                    L10n.get(R.string.sync_sync_complete, ok, records.size)
                }
            } catch (e: CancellationException) {
                _toast.value = L10n.get(R.string.sync_sync_stopped_unfinished)
                throw e
            } catch (e: Exception) {
                _toast.value = L10n.get(R.string.sync_sync_error, e.message ?: e.javaClass.simpleName)
            } finally {
                SyncService.stop(app)
                _busy.value = false
                _stopping.value = false
                _progress.value = null
                syncJob = null
            }
        }
    }

    /**
     * 停止正在进行的同步/拉取。
     * 不直接 cancel 协程：阻塞中的 ADB socket 无法被协程取消打断，强杀还会丢掉已完成记录。
     * 改为置停止标记，当前这一项装完后由 SyncEngine 正常退出并返回已完成记录。
     */
    fun stopSync() {
        if (syncJob == null || !_busy.value) return
        if (_stopping.value) return
        engine.requestStop()
        _stopping.value = true
        _toast.value = L10n.get(R.string.apps_stopping_transfer)
    }

    /** 签名冲突处理：卸载对方设备上的同名包，再立即重装本机这份 APK */
    fun resolveConflictAndInstall(f: SyncEngine.FailureNotice) {
        val device = _devices.value.firstOrNull { it.id == f.deviceId } ?: run {
            dismissFailureNotice()
            _toast.value = L10n.get(R.string.sync_device_no_longer_exists)
            return
        }
        viewModelScope.launch {
            _busy.value = true
            dismissFailureNotice() // 用户已点确定，取消超时跳过后开始卸载重装
            AppLogger.i("Conflict", "用户确认「卸载对方并重装」：${f.appLabel} → ${device.name}")
            try {
                withContext(Dispatchers.IO) {
                    adb.uninstall(device.host, device.port, f.packageName)
                }
                AppLogger.i("Conflict", "已卸载对方 ${f.appLabel} → ${device.name}，开始重装")
                _toast.value = L10n.get(R.string.sync_peer_app_uninstalled_reinstalling, f.appLabel)
                // 不能只在当前筛选后的 _apps 里找（用户可能切到了“系统”页签），找不到就单独扫一次第三方应用
                val app = _apps.value.firstOrNull { it.packageName == f.packageName }
                    ?: withContext(Dispatchers.IO) {
                        scanner.scan(AppFilter.THIRD_PARTY).firstOrNull { it.packageName == f.packageName }
                    }
                if (app == null) {
                    _toast.value = L10n.get(R.string.sync_peer_app_uninstalled_not_found_locally, f.appLabel)
                    return@launch
                }
                val ok = withContext(Dispatchers.IO) {
                    try {
                        val ex = ApkExtractor.extract(getApplication(), app.packageName)
                        try {
                            adb.install(device.host, device.port, ex.apkFiles)
                        } finally {
                            ex.cleanup()
                        }
                        true
                    } catch (e: Exception) {
                        android.util.Log.w("AppSync", "reinstall after uninstall failed: ${e.message}")
                        false
                    } finally {
                        // 直传时 ex.dir 为 null，不删源文件；拷贝时删临时目录（见 ApkExtractor.cleanup）
                    }
                }
                AppLogger.log(
                    if (ok) AppLogger.Level.I else AppLogger.Level.W,
                    "Conflict",
                    "重装 ${app.label} → ${device.name}：" + if (ok) "成功" else "失败"
                )
                val msg = if (ok) L10n.get(R.string.sync_reinstall_success_history, app.label) else L10n.get(R.string.sync_reinstall_failed_history, app.label)
                val rec = SyncRecord(
                    id = UUID.randomUUID().toString(),
                    timestamp = System.currentTimeMillis(),
                    deviceId = device.id, deviceName = device.name,
                    packageName = app.packageName, appLabel = app.label,
                    versionName = app.versionName, versionCode = app.versionCode,
                    success = ok, message = msg
                )
                store.appendHistory(listOf(rec))
                _history.value = store.loadHistory()
                _ignoredApps.value = store.loadExcluded()
                ConflictRegistry.remove(f.packageName, f.deviceId)
                _toast.value = msg
                if (ok) {
                    if (_compareDevice.value?.id == device.id) openCompare(device)
                } else {
                    showFailureNotice(f.copy(rawMessage = L10n.get(R.string.sync_reinstall_after_uninstall_failed)))
                }
            } catch (e: Exception) {
                _toast.value = L10n.get(R.string.sync_uninstall_failed, e.message ?: e.javaClass.simpleName)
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
    fun stopQrScan() {
        _qrScanning.value = false
    }

    /** 扫码得到 QR 文本，开始：解析 -> 找 mDNS 配对端口 -> SPAKE2 配对 -> 找连接端口 -> 添加设备 */
    fun onQrScanned(raw: String) {
        _qrScanning.value = false
        val payload = WirelessDebugQr.parse(raw)
        if (payload == null) {
            _pairMessage.value = L10n.get(R.string.sync_not_pairing_qr)
            return
        }
        _pairing.value = true
        _pairMessage.value = L10n.get(R.string.sync_pairing_with, payload.serviceName)
        viewModelScope.launch {
            try {
                val ctx = getApplication<Application>()
                val svc = AdbMdns.findPairing(ctx, payload.serviceName, 20000)
                if (svc == null) {
                    _pairMessage.value = L10n.get(R.string.sync_pairing_service_not_found)
                    return@launch
                }
                val result = withContext(Dispatchers.IO) {
                    WirelessPairing.pair(ctx, svc.host, svc.port, payload.password)
                }
                if (!result.ok) {
                    _pairMessage.value = result.message
                    return@launch
                }

                // 配对成功：找 _adb-tls-connect 端口（随机高位端口），等久一点让它广播出来
                _pairMessage.value = L10n.get(R.string.sync_paired_finding_connect_port)
                val conn = AdbMdns.findConnect(ctx, 15000)
                if (conn == null) {
                    // 以前这里会悄悄退回 5555，Android 11+ 基本必败，还让人以为是别的问题
                    _pairMessage.value = L10n.get(R.string.sync_paired_no_connect_port)
                    return@launch
                }
                _pairMessage.value = L10n.get(R.string.sync_paired_connecting, conn.host, conn.port)

                val host = conn.host
                val port = conn.port
                var model = ""
                var market = ""
                var androidVer = ""
                try {
                    val info = withContext(Dispatchers.IO) { adb.connect(host, port) }
                    model = info.model
                    market = info.marketName
                    androidVer = info.androidVersion
                } catch (e: Exception) {
                    _pairMessage.value = L10n.get(R.string.sync_paired_connect_failed, e.message ?: e.javaClass.simpleName)
                    return@launch
                }

                val shown = market.ifBlank { model }
                addDevice("${shown.ifBlank { L10n.get(R.string.sync_device_fallback_name) }} ($host:$port)", host, port)
                _pairMessage.value = L10n.get(R.string.sync_paired_success, shown.ifBlank { host }, androidVer)
            } catch (e: Exception) {
                _pairMessage.value = L10n.get(R.string.sync_pairing_failed, e.message ?: e.javaClass.simpleName)
            } finally {
                _pairing.value = false
            }
        }
    }

    /**
     * 显示安装失败提醒。
     * 对「签名冲突 → 卸载对方并重装」这类需要用户点确定的弹窗启动倒计时：
     * 超时未确认则自动跳过重装（不卸载对方应用、不计入成功），关闭弹窗并提示，避免流程卡住。
     */
    private fun showFailureNotice(f: SyncEngine.FailureNotice) {
        reinstallTimeoutJob?.cancel()
        _failureNotice.value = f
        AppLogger.w("Failure", "${f.appLabel} → ${f.deviceName}：${f.info.title}" + (f.rawMessage.ifBlank { "" }.let { if (it.isBlank()) "" else " [$it]" }))
        if (f.info.kind != InstallFailures.Kind.SIGNATURE_MISMATCH) {
            _reinstallCountdown.value = 0
            return
        }
        AppLogger.i("Conflict", "弹出「卸载对方并重装」确认：${f.appLabel} → ${f.deviceName}，${REINSTALL_CONFIRM_TIMEOUT_SEC} 秒未确认将跳过")
        reinstallTimeoutJob = viewModelScope.launch {
            for (sec in REINSTALL_CONFIRM_TIMEOUT_SEC downTo 1) {
                _reinstallCountdown.value = sec
                delay(1000)
            }
            // 超时：仅当弹窗仍是这一条时才自动跳过，避免覆盖到用户后来点开的新提醒
            if (_failureNotice.value?.packageName == f.packageName && _failureNotice.value?.deviceId == f.deviceId) {
                _failureNotice.value = null
                _reinstallCountdown.value = 0
                AppLogger.i("Conflict", "超时未确认，跳过重装 ${f.appLabel} → ${f.deviceName}（对方旧包未改动）")
                _toast.value = L10n.get(R.string.sync_reinstall_skipped_timeout, f.appLabel)
            }
        }
    }

    fun dismissFailureNotice() {
        reinstallTimeoutJob?.cancel()
        _reinstallCountdown.value = 0
        _failureNotice.value = null
    }

    fun dismissPairMessage() {
        _pairMessage.value = null
    }

    // ---- 待同步收件箱 ----

    /** 自动对比全部已启用设备，汇总「本机更新 / 对方没有」的待同步应用（排除名单除外） */
    fun refreshPending() {
        if (_pendingChecking.value) return
        viewModelScope.launch {
            _pendingChecking.value = true
            try {
                val devices = _devices.value.filter { it.enabled }
                if (devices.isEmpty()) {
                    _pending.value = emptyList()
                    return@launch
                }
                val local = withContext(Dispatchers.IO) { scanner.scan(AppFilter.THIRD_PARTY) }
                val excluded = _ignoredApps.value
                val remotes = withContext(Dispatchers.IO) {
                    devices.map { d ->
                        async { d to runCatching { adb.remotePackages(d.host, d.port) }.getOrNull() }
                    }.map { it.await() }
                }
                val items = local.filter { it.packageName !in excluded }.mapNotNull { app ->
                    val targets = remotes.mapNotNull { (d, remote) ->
                        if (remote == null) return@mapNotNull null
                        val rv = remote[app.packageName]
                        if (rv == null || rv < app.versionCode) PendingTarget(d, rv ?: -1L) else null
                    }
                    if (targets.isEmpty()) null else PendingItem(app, targets)
                }.sortedBy { it.app.label.lowercase() }
                _pending.value = items
                val failed = remotes.count { it.second == null }
                AppLogger.i(
                    "Pending",
                    "待同步检查：${items.size} 个应用待同步" +
                        if (failed > 0) "（$failed 台设备连不上，未计入）" else ""
                )
                if (failed > 0) _toast.value = L10n.get(R.string.pending_with_unreachable, items.size, failed)
            } catch (e: Exception) {
                _toast.value = L10n.get(R.string.pending_check_failed, e.message ?: e.javaClass.simpleName)
            } finally {
                _pendingChecking.value = false
            }
        }
    }

    /** 全局忽略：记住该应用，全选/待同步/对比一键勾选都自动跳过（与旧待同步排除名单同一份数据） */
    fun ignoreApp(pkg: String) {
        viewModelScope.launch {
            val next = _ignoredApps.value + pkg
            _ignoredApps.value = next
            store.saveExcluded(next)
            _selected.value = _selected.value - pkg
            _compareSelected.value = _compareSelected.value - pkg
            _pending.value = _pending.value.filterNot { it.app.packageName == pkg }
            _toast.value = L10n.get(R.string.apps_ignored_toast)
        }
    }

    fun unignoreApp(pkg: String) {
        viewModelScope.launch {
            val next = _ignoredApps.value - pkg
            _ignoredApps.value = next
            store.saveExcluded(next)
            _toast.value = L10n.get(R.string.apps_restored_toast)
        }
    }

    fun clearIgnoredApps() {
        viewModelScope.launch {
            _ignoredApps.value = emptySet()
            store.saveExcluded(emptySet())
            _toast.value = L10n.get(R.string.pending_exclusions_cleared)
            refreshPending()
        }
    }

    fun excludePending(pkg: String) = ignoreApp(pkg)

    fun clearPendingExcluded() = clearIgnoredApps()

    /** 一键只推待同步里更新的（每台设备只推它缺的/旧的） */
    fun syncPending() {
        val items = _pending.value.filterNot { it.app.packageName in _ignoredApps.value }
        if (items.isEmpty()) {
            _toast.value = L10n.get(R.string.sync_no_pending_items)
            return
        }
        if (_busy.value) {
            _toast.value = L10n.get(R.string.sync_sync_in_progress_wait)
            return
        }
        val apps = items.map { it.app }
        val devices = items.flatMap { it.targets.map { t -> t.device } }.distinctBy { it.id }
        val deviceApps = devices.associate { d ->
            d.id to items.filter { item -> item.targets.any { it.device.id == d.id } }
                .map { it.app.packageName }.toSet()
        }
        val app = getApplication<Application>()
        syncJob = viewModelScope.launch {
            _busy.value = true
            _stopping.value = false
            engine.clearStop()
            _progress.value = SyncEngine.Progress(appTotal = apps.size, deviceTotal = devices.size)
            SyncService.start(app, L10n.get(R.string.pending_sync_preparing, apps.size))
            try {
                val records = engine.sync(apps, devices, deviceApps = deviceApps, onProgress = { p ->
                    _progress.value = p
                    updateProgressNotification(app, p)
                }) { f ->
                    showFailureNotice(f)
                    SystemNotifier.notifyFailure(app, f.info.title, "${f.appLabel} → ${f.deviceName}", f.info.detail)
                }
                store.appendHistory(records)
                _history.value = store.loadHistory()
                val ok = records.count { it.success }
                _toast.value = if (engine.isStopRequested()) {
                    L10n.get(R.string.sync_stopped_completed_items, records.size, ok)
                } else {
                    L10n.get(R.string.pending_sync_complete, ok, records.size)
                }
                refreshPending()
            } catch (e: CancellationException) {
                _toast.value = L10n.get(R.string.sync_sync_stopped)
                throw e
            } catch (e: Exception) {
                _toast.value = L10n.get(R.string.sync_sync_error, e.message ?: e.javaClass.simpleName)
            } finally {
                SyncService.stop(app)
                _busy.value = false
                _stopping.value = false
                _progress.value = null
                syncJob = null
            }
        }
    }

    /**
     * 端口自动找回：mDNS 发现全部 _adb-tls-connect 服务，逐个连接并用
     * android_id / 序列号核对是不是同一台设备，是则更新 host/port 并保存。
     * 没有稳定身份记录的旧设备无法核对，返回 null（走原引导弹窗）。
     */
    private suspend fun tryRecoverDevice(d: TargetDevice): TargetDevice? {
        if (d.androidId.isBlank() && d.serial.isBlank()) return null
        val ctx = getApplication<Application>()
        _toast.value = L10n.get(R.string.sync_recovering_device_port, d.name)
        val services = runCatching { AdbMdns.findConnectAll(ctx, 8000) }.getOrDefault(emptyList())
        for (svc in services) {
            if (svc.host == d.host && svc.port == d.port) continue
            val info = runCatching { adb.connect(svc.host, svc.port) }.getOrNull() ?: continue
            val sameId = d.androidId.isNotBlank() && info.androidId == d.androidId
            val sameSerial = d.serial.isNotBlank() && info.serial == d.serial
            if (sameId || sameSerial) {
                val now = System.currentTimeMillis()
                var updated: TargetDevice? = null
                _devices.value = _devices.value.map {
                    if (it.id == d.id) {
                        updated = it.copy(
                            host = svc.host, port = svc.port,
                            model = info.model, marketName = info.marketName,
                            androidVersion = info.androidVersion,
                            lastSeen = now, lastConnected = now,
                            androidId = info.androidId.ifBlank { it.androidId },
                            serial = info.serial.ifBlank { it.serial }
                        )
                        updated!!
                    } else {
                        it
                    }
                }
                store.saveDevices(_devices.value)
                AppLogger.i("Connect", "自动找回 ${d.name}：${d.host}:${d.port} → ${svc.host}:${svc.port}")
                return updated
            }
        }
        return null
    }

    fun consumeToast() {
        _toast.value = null
    }
    fun toastValue(msg: String) {
        _toast.value = msg
    }
}
