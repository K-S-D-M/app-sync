package com.lh.appsync.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.lh.appsync.R
import com.lh.appsync.adb.AdbClient
import com.lh.appsync.adb.AdbKeyAssets
import com.lh.appsync.adb.AdbMdns
import com.lh.appsync.adb.LanScanner
import com.lh.appsync.adb.SelfAdb
import com.lh.appsync.adb.WirelessDebugQr
import com.lh.appsync.adb.WirelessPairing
import com.lh.appsync.data.AppEntry
import com.lh.appsync.data.AppLanguage
import com.lh.appsync.data.AppLogger
import com.lh.appsync.data.AppScanner2
import com.lh.appsync.data.ConflictRegistry
import com.lh.appsync.data.DeviceCompare
import com.lh.appsync.data.DeviceIdentity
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
        /** 卸载目标设备应用并重新安装的确认对话框超时时间（秒）：超时未确认时默认跳过重新安装，避免阻塞流程 */
        const val REINSTALL_CONFIRM_TIMEOUT_SEC = 30
    }

    private val store = DeviceStore(app)
    private val scanner = AppScanner2(app)
    private val engine = SyncEngine(app)
    private val adb = AdbClient(AdbKeyAssets.keyPairOrNull(app))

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

    /** 已点击“停止”，正在等待当前项目安装结束（此时按钮显示“正在停止…”） */
    private val _stopping = MutableStateFlow(false)
    val stopping: StateFlow<Boolean> = _stopping.asStateFlow()

    /** 当前同步或拉回任务的句柄，用于停止任务 */
    private var syncJob: Job? = null

    /** 首页“发送到”所选推送目标设备的 ID 集合；为空时表示所有已启用设备 */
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

    /** 对比页使用的本设备第三方应用快照（不含系统应用），推送时从中获取 APK 条目 */
    private var compareLocalApps: Map<String, AppEntry> = emptyMap()

    /** 拉回（目标设备版本较新或仅目标设备已安装）：待拉回时记录设备信息，以便写入历史记录 */
    private var pullDevice: TargetDevice? = null

    /** 已提交至系统安装程序、但尚未收到结果的拉回数量（全部返回后再刷新对比页，避免每安装一个应用即重新加载一次） */
    private var pendingPullResults = 0

    // ---- 局域网发现 ----
    private val _found = MutableStateFlow<List<LanScanner.FoundDevice>>(emptyList())
    val found: StateFlow<List<LanScanner.FoundDevice>> = _found.asStateFlow()

    private val _scanningLan = MutableStateFlow(false)
    val scanningLan: StateFlow<Boolean> = _scanningLan.asStateFlow()

    /** 正在逐个对扫描结果执行 ADB 连接验证（为 true 时界面显示“验证中…”） */
    private val _verifyingFound = MutableStateFlow(false)
    val verifyingFound: StateFlow<Boolean> = _verifyingFound.asStateFlow()

    /** 验证扫描结果的协程句柄；重新扫描时取消旧的验证任务 */
    private var verifyJob: Job? = null

    /** 当前网络环境（本设备 Wi-Fi IP、热点网关 IP、VPN 或代理虚拟网卡是否开启）；为 null 时表示尚未检测 */
    private val _netInfo = MutableStateFlow<LanScanner.NetInfo?>(null)
    val netInfo: StateFlow<LanScanner.NetInfo?> = _netInfo.asStateFlow()

    /** 点击扫描时发现虚拟网卡后置为非 null，设备页随即显示引导对话框并建议关闭代理；关闭对话框后恢复为 null */
    private val _vpnNotice = MutableStateFlow<LanScanner.NetInfo?>(null)
    val vpnNotice: StateFlow<LanScanner.NetInfo?> = _vpnNotice.asStateFlow()

    // ---- 安装失败提醒（对话框与系统通知）----
    private val _failureNotice = MutableStateFlow<SyncEngine.FailureNotice?>(null)
    val failureNotice: StateFlow<SyncEngine.FailureNotice?> = _failureNotice.asStateFlow()

    /** 卸载目标设备应用并重新安装的确认对话框剩余秒数（0 表示无倒计时或当前并非重新安装确认） */
    private val _reinstallCountdown = MutableStateFlow(0)
    val reinstallCountdown: StateFlow<Int> = _reinstallCountdown.asStateFlow()

    /** 重新安装确认的超时任务句柄；关闭或确认对话框时取消 */
    private var reinstallTimeoutJob: Job? = null

    /** 待显示的安装失败提醒队列：批量同步或拉回中多个冲突逐个提示，不相互覆盖 */
    private val failureNoticeQueue = ArrayDeque<SyncEngine.FailureNotice>()

    /** 拉回签名冲突待处理项：保留已拉回的 APK 文件，确认卸载本机版本后直接安装，无需重新拉回 */
    private data class PullConflict(val device: TargetDevice, val files: List<java.io.File>)
    private val pullConflicts = mutableMapOf<String, PullConflict>()

    /** 已提交系统安装器、等待结果的拉回 APK 文件：签名冲突时转入 pullConflicts 保留，其余结果后清除 */
    private val pendingManualPullFiles = mutableMapOf<String, List<java.io.File>>()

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

    // ---- 待同步 ----
    /** 一条待同步记录：本设备应用及需要更新的目标设备（包含目标设备版本） */
    data class PendingTarget(val device: TargetDevice, val remoteVersionCode: Long)
    data class PendingItem(val app: AppEntry, val targets: List<PendingTarget>)

    private val _pending = MutableStateFlow<List<PendingItem>>(emptyList())
    val pending: StateFlow<List<PendingItem>> = _pending.asStateFlow()

    private val _pendingChecking = MutableStateFlow(false)
    val pendingChecking: StateFlow<Boolean> = _pendingChecking.asStateFlow()

    private val _ignoredApps = MutableStateFlow<Set<String>>(emptySet())
    val ignoredApps: StateFlow<Set<String>> = _ignoredApps.asStateFlow()

    /** 兼容旧命名：原待同步排除名单即全局忽略名单（为同一份数据） */
    val pendingExcluded: StateFlow<Set<String>> get() = ignoredApps

    /** 拉回进度文本（拉回过程的字节进度） */
    private val _pullProgress = MutableStateFlow<String?>(null)
    val pullProgress: StateFlow<String?> = _pullProgress.asStateFlow()

    /** 本机自连 ADB 端点（拉回静默安装）；为 null 时尚未配对或未检测 */
    private val _selfAdbEndpoint = MutableStateFlow<SelfAdb.Endpoint?>(null)
    val selfAdbEndpoint: StateFlow<SelfAdb.Endpoint?> = _selfAdbEndpoint.asStateFlow()

    /** 正在配对本机或检测本机 ADB 连接 */
    private val _selfAdbBusy = MutableStateFlow(false)
    val selfAdbBusy: StateFlow<Boolean> = _selfAdbBusy.asStateFlow()

    init {
        viewModelScope.launch {
            _themeMode.value = store.loadThemeMode()
            _language.value = store.loadLanguage()
            val loaded = store.loadDevices()
            // 合并同一设备在不同网络下产生的重复记录（以稳定身份标识判定）
            val merged = DeviceIdentity.mergeDuplicates(loaded)
            _devices.value = merged
            if (merged.size != loaded.size) store.saveDevices(merged)
            _history.value = store.loadHistory()
            _ignoredApps.value = store.loadExcluded()
            _selfAdbEndpoint.value = store.loadSelfAdbEndpoint()?.let { SelfAdb.Endpoint(it.first, it.second) }
        }
        refreshApps(rescan = true)
        viewModelScope.launch {
            InstallResultBus.event.collect { ev ->
                if (ev != null) onLocalInstallResult(ev)
            }
        }
    }

    /** 本设备安装程序结果（拉回时由系统对话框确认后回调） */
    private fun onLocalInstallResult(ev: InstallResultBus.Event) {
        InstallResultBus.consume()
        val dev = pullDevice ?: return
        val ok = ev.status == android.content.pm.PackageInstaller.STATUS_SUCCESS
        val rawMsg = ev.message
        val label = _compareItems.value.firstOrNull { it.packageName == ev.packageName }?.label ?: ev.packageName
        if (!ok) {
            val info = InstallFailures.classify(rawMsg)
            if (info.kind == InstallFailures.Kind.SIGNATURE_MISMATCH) {
                pendingManualPullFiles.remove(ev.packageName)?.let { files ->
                    pullConflicts[ev.packageName] = PullConflict(dev, files)
                }
            } else {
                pendingManualPullFiles.remove(ev.packageName)?.firstOrNull()?.parentFile?.deleteRecursively()
            }
            showFailureNotice(
                SyncEngine.FailureNotice(
                    appLabel = label,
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
                    },
                    isPull = true
                )
            )
            SystemNotifier.notifyFailure(getApplication(), L10n.get(R.string.sync_pull_install_failed_title), label, rawMsg)
        } else {
            pendingManualPullFiles.remove(ev.packageName)?.firstOrNull()?.parentFile?.deleteRecursively()
        }
        viewModelScope.launch {
            recordPullResult(dev, ev.packageName, ok, rawMsg, ev.status)

            // 全部拉回结果返回后，再刷新一次对比页
            pendingPullResults = (pendingPullResults - 1).coerceAtLeast(0)
            if (pendingPullResults == 0) {
                pullDevice?.let { d -> if (_compareDevice.value?.id == d.id) openCompare(d) }
            }
        }
    }

    /** 记录一次拉回安装结果（静默安装与系统安装器共用）：写入历史并提示 */
    private suspend fun recordPullResult(dev: TargetDevice, pkg: String, ok: Boolean, rawMsg: String, status: Int = 0) {
        // 安装完成后重新扫描一次本设备应用，以获取刚安装的版本，确保历史记录准确
        val local = withContext(Dispatchers.IO) {
            scanner.scan(AppFilter.THIRD_PARTY).firstOrNull { it.packageName == pkg }
        } ?: _apps.value.firstOrNull { it.packageName == pkg }
        val label = local?.label ?: pkg
        val msg = if (ok) L10n.get(R.string.sync_pull_install_success_history) else InstallFailures.shortText(rawMsg).ifBlank { L10n.get(R.string.sync_install_failed_status, status) }
        val rec = SyncRecord(
            id = UUID.randomUUID().toString(),
            timestamp = System.currentTimeMillis(),
            deviceId = dev.id, deviceName = dev.name,
            packageName = pkg, appLabel = label,
            versionName = local?.versionName ?: "", versionCode = local?.versionCode ?: 0L,
            success = ok, message = msg
        )
        store.appendHistory(listOf(rec))
        _history.value = store.loadHistory()
        _ignoredApps.value = store.loadExcluded()
        _toast.value = if (ok) L10n.get(R.string.sync_installed_from_peer, label) else L10n.get(R.string.sync_label_message, label, msg)
        if (ok) refreshApps(rescan = false)
    }

    /** 解析当前可用的本机 ADB 端点并持久化（端口变化后自动更新）；不可用时返回 null */
    private suspend fun resolveSelfAdb(): SelfAdb.Endpoint? {
        val ctx = getApplication<Application>()
        val saved = _selfAdbEndpoint.value
            ?: store.loadSelfAdbEndpoint()?.let { SelfAdb.Endpoint(it.first, it.second) }
        val ep = SelfAdb.resolve(ctx, adb, saved, _devices.value) ?: return null
        if (ep != saved) {
            _selfAdbEndpoint.value = ep
            store.saveSelfAdbEndpoint(ep.host, ep.port)
        }
        return ep
    }

    /** 设置页「检测连接」：验证本机 ADB 是否可达 */
    fun checkSelfAdb() {
        if (_selfAdbBusy.value) return
        _selfAdbBusy.value = true
        viewModelScope.launch {
            try {
                val ep = resolveSelfAdb()
                _toast.value = if (ep != null) {
                    L10n.get(R.string.settings_self_adb_check_ok, ep.host, ep.port)
                } else {
                    L10n.get(R.string.settings_self_adb_check_failed)
                }
            } finally {
                _selfAdbBusy.value = false
            }
        }
    }

    /**
     * 设置页「配对本机」：使用系统无线调试「使用配对码配对设备」显示的地址与 6 位配对码，
     * 将本应用的 ADB 密钥写入本机白名单；配对后发现连接端点并保存，拉回即可静默安装。
     */
    fun pairSelf(address: String, code: String) {
        if (_selfAdbBusy.value) return
        val host = address.trim().substringBeforeLast(':', "")
        val port = address.trim().substringAfterLast(':', "").toIntOrNull()
        if (host.isBlank() || port == null || port !in 1..65535) {
            _toast.value = L10n.get(R.string.settings_self_adb_address_invalid)
            return
        }
        _selfAdbBusy.value = true
        _toast.value = L10n.get(R.string.settings_self_adb_pairing)
        viewModelScope.launch {
            try {
                val ctx = getApplication<Application>()
                val result = withContext(Dispatchers.IO) { WirelessPairing.pair(ctx, host, port, code) }
                if (!result.ok) {
                    _toast.value = result.message
                    return@launch
                }
                val ep = resolveSelfAdb()
                _toast.value = if (ep != null) {
                    L10n.get(R.string.settings_self_adb_pair_success)
                } else {
                    L10n.get(R.string.settings_self_adb_pair_no_endpoint)
                }
            } catch (e: Exception) {
                _toast.value = e.message ?: e.javaClass.simpleName
            } finally {
                _selfAdbBusy.value = false
            }
        }
    }

    fun setThemeMode(mode: ThemeMode) {
        _themeMode.value = mode
        viewModelScope.launch { store.saveThemeMode(mode) }
    }

    /** 切换应用内语言：持久化后由调用方重新创建 Activity，以立即生效 */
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
            } catch (e: Exception) {
                _toast.value = L10n.get(R.string.sync_scan_apps_failed, e.message ?: e.javaClass.simpleName)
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
            // 同一设备在不同网络下地址不同：以稳定身份标识判定，命中则更新原记录地址，不新增重复记录
            val same = _devices.value.firstOrNull {
                DeviceIdentity.isSameDevice(it, TargetDevice(id = "", name = "", host = f.ip, port = f.port, androidId = f.androidId, serial = f.serial))
            }
            if (same != null) {
                val now = System.currentTimeMillis()
                _devices.value = _devices.value.map {
                    if (it.id == same.id) {
                        it.copy(
                            host = f.ip,
                            port = f.port,
                            model = f.model.ifBlank { it.model },
                            marketName = f.marketName.ifBlank { it.marketName },
                            androidVersion = f.androidVersion.ifBlank { it.androidVersion },
                            lastSeen = now,
                            lastConnected = now,
                            androidId = f.androidId.ifBlank { it.androidId },
                            serial = f.serial.ifBlank { it.serial }
                        )
                    } else {
                        it
                    }
                }
                store.saveDevices(_devices.value)
                _toast.value = L10n.get(R.string.sync_device_address_updated, same.name, f.ip)
                return@launch
            }
            val dup = _devices.value.any { it.host == f.ip && it.port == f.port }
            if (dup) {
                _toast.value = L10n.get(R.string.sync_device_already_in_list, f.ip)
                return@launch
            }
            // 名称优先级：经验证读取的销售名称或型号 > 热点网关 > 默认 IP 名称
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
                lastConnected = if (f.adbOk == true) System.currentTimeMillis() else 0L,
                androidId = f.androidId,
                serial = f.serial
            )
            _devices.value = _devices.value + d
            store.saveDevices(_devices.value)
            _toast.value = L10n.get(R.string.sync_device_added, label)
        }
    }

    /** 批量将扫描结果中所有经 ADB 验证可用的设备加入列表（跳过已存在的设备） */
    fun addAllAvailableFound() {
        viewModelScope.launch {
            val candidates = LanScanner.availableDevices(_found.value)
            val now = System.currentTimeMillis()
            var devices = _devices.value
            var addedCount = 0
            var updatedCount = 0
            for (f in candidates) {
                // 同一设备多地址：更新原记录地址，不新增重复记录
                val same = devices.firstOrNull {
                    DeviceIdentity.isSameDevice(it, TargetDevice(id = "", name = "", host = f.ip, port = f.port, androidId = f.androidId, serial = f.serial))
                }
                when {
                    same != null -> {
                        devices = devices.map {
                            if (it.id == same.id) {
                                it.copy(
                                    host = f.ip,
                                    port = f.port,
                                    model = f.model.ifBlank { it.model },
                                    marketName = f.marketName.ifBlank { it.marketName },
                                    androidVersion = f.androidVersion.ifBlank { it.androidVersion },
                                    lastSeen = now,
                                    lastConnected = now,
                                    androidId = f.androidId.ifBlank { it.androidId },
                                    serial = f.serial.ifBlank { it.serial }
                                )
                            } else {
                                it
                            }
                        }
                        updatedCount++
                    }
                    devices.any { it.host == f.ip && it.port == f.port } -> Unit
                    else -> {
                        val label = f.deviceName.ifBlank { if (f.isGateway) L10n.get(R.string.sync_hotspot_host_name, f.ip) else L10n.get(R.string.sync_device_name, f.ip) }
                        devices = devices + TargetDevice(
                            id = UUID.randomUUID().toString(),
                            name = label, host = f.ip, port = f.port,
                            model = f.model, marketName = f.marketName, androidVersion = f.androidVersion,
                            lastSeen = now, lastConnected = now,
                            androidId = f.androidId, serial = f.serial
                        )
                        addedCount++
                    }
                }
            }
            if (addedCount == 0 && updatedCount == 0) {
                _toast.value = L10n.get(R.string.sync_no_new_devices_to_add)
                return@launch
            }
            _devices.value = devices
            store.saveDevices(_devices.value)
            _toast.value = if (addedCount > 0) {
                L10n.quantity(R.plurals.sync_available_devices_added, addedCount)
            } else {
                L10n.get(R.string.sync_device_address_updated, candidates.first().deviceName, candidates.first().ip)
            }
        }
    }

    /** 将 Wi-Fi 网关（连接目标设备热点时，网关即目标设备 IP）添加为设备，端口默认为 5555 */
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

    /** 编辑设备：修改名称、IP 或端口（用于目标设备更换 IP 或名称的情形） */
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
        if (n.isEmpty()) {
            _toast.value = L10n.get(R.string.devices_error_name_empty)
            return
        }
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
                // 本次连接补齐稳定标识后，合并同一设备的历史重复记录
                _devices.value = DeviceIdentity.mergeDuplicates(_devices.value)
                store.saveDevices(_devices.value)
                AppLogger.i("Connect", "测试连接成功：${d.name} ${d.host}:${d.port} → ${market.ifBlank { info.model }} (Android ${info.androidVersion})")
                _toast.value = L10n.get(R.string.sync_connected_device, market.ifBlank { info.model }, info.androidVersion)
            } catch (e: Exception) {
                val msg = e.message ?: e.javaClass.simpleName
                AppLogger.w("Connect", "测试连接失败：${d.name} ${d.host}:${d.port} → $msg")
                // 无线调试端口变化时，通过 mDNS 与稳定身份标识自动恢复新端口连接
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
                // 对比始终使用“第三方应用”范围：不随首页筛选切换为系统应用或全部应用，避免系统应用混入仅本设备已安装的列表
                val local = withContext(Dispatchers.IO) { scanner.scan(AppFilter.THIRD_PARTY) }
                compareLocalApps = local.associateBy { it.packageName }
                // 对比列表图标：本设备存在同包名应用时优先使用本设备图标（含系统应用），不存在时保留默认图标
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

    /** 批量勾选可推送应用（本设备版本较新或仅本设备已安装），不含拉回项 */
    fun selectSyncable(items: List<DeviceCompare.CompareItem>) {
        _compareSelected.value = _compareSelected.value + items
            .filter { (it.kind == DeviceCompare.DiffKind.LOCAL_NEWER || it.kind == DeviceCompare.DiffKind.ONLY_LOCAL) && it.packageName !in _ignoredApps.value }
            .map { it.packageName }
    }

    /** 批量勾选可拉回应用（目标设备版本较新或仅目标设备已安装） */
    fun selectPullable(items: List<DeviceCompare.CompareItem>) {
        _compareSelected.value = _compareSelected.value + items
            .filter { (it.kind == DeviceCompare.DiffKind.REMOTE_NEWER || it.kind == DeviceCompare.DiffKind.ONLY_REMOTE) && it.packageName !in _ignoredApps.value }
            .map { it.packageName }
    }

    /** 批量勾选：按差异类型勾选（可多选），不覆盖已选项目 */
    fun selectCompareByKinds(items: List<DeviceCompare.CompareItem>, kinds: Set<DeviceCompare.DiffKind>) {
        _compareSelected.value = _compareSelected.value + items
            .filter { it.kind in kinds && it.packageName !in _ignoredApps.value }
            .map { it.packageName }
    }

    fun clearCompareSelection() {
        _compareSelected.value = emptySet()
    }

    /** 从对比页执行同步：本设备版本较新的应用推送至目标设备，目标设备版本较新的应用拉回本设备 */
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
        // 版本相同勾选后亦拉回覆盖（DEV 版等 versionCode 相同但内容不同时手动同步）
        val pullPkgs = pkgs.filter { p -> items.any { it.packageName == p && (it.kind == DeviceCompare.DiffKind.REMOTE_NEWER || it.kind == DeviceCompare.DiffKind.ONLY_REMOTE || it.kind == DeviceCompare.DiffKind.SAME) } }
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
                    // 停止后不再开始新的拉回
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

    /**
     * 拉回：通过目标设备的 pm path 获取路径，将 APK 拉回至缓存后安装至本机。
     * 本机已完成无线调试自配对时经本机 ADB 静默安装（含 split APK），无需逐个确认；
     * 无法自连时回退至系统安装器，由系统对话框逐个确认。
     * 静默安装因传输或连接原因失败时亦回退至系统安装器；包管理器的明确拒绝
     * （版本降级等）手动安装同样无法解决，仅显示失败原因，不重复提交。
     * 签名冲突单独处理：保留已拉回的 APK 并排队提示，确认后卸载本机版本再安装；
     * 批量拉回中单个冲突不中断整批，其余应用继续处理，结束时汇总冲突数量。
     */
    /** 拉回预检：本机已安装同包名应用且与拉回 APK 签名不同时返回 true（无法读取签名时不阻断） */
    private fun localSignatureMismatch(pkg: String, files: List<java.io.File>): Boolean {
        val ctx = getApplication<Application>()
        val pm = ctx.packageManager
        val flags = if (android.os.Build.VERSION.SDK_INT >= 28) {
            android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            android.content.pm.PackageManager.GET_SIGNATURES
        }
        fun digests(info: android.content.pm.PackageInfo?): Set<String> {
            val signers = if (android.os.Build.VERSION.SDK_INT >= 28) {
                info?.signingInfo?.apkContentsSigners
            } else {
                @Suppress("DEPRECATION")
                info?.signatures
            } ?: return emptySet()
            return signers.map { sig ->
                java.security.MessageDigest.getInstance("SHA-256").digest(sig.toByteArray())
                    .joinToString("") { "%02x".format(it.toInt() and 0xff) }
            }.toSet()
        }
        val installed = runCatching {
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                pm.getPackageInfo(pkg, android.content.pm.PackageManager.PackageInfoFlags.of(flags.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(pkg, flags)
            }
        }.getOrNull() ?: return false
        val archive = files.firstOrNull()?.let { f ->
            runCatching {
                if (android.os.Build.VERSION.SDK_INT >= 33) {
                    pm.getPackageArchiveInfo(f.absolutePath, android.content.pm.PackageManager.PackageInfoFlags.of(flags.toLong()))
                } else {
                    @Suppress("DEPRECATION")
                    pm.getPackageArchiveInfo(f.absolutePath, flags)
                }
            }.getOrNull()
        }
        val a = digests(installed)
        val b = digests(archive)
        return a.isNotEmpty() && b.isNotEmpty() && a.intersect(b).isEmpty()
    }

    private suspend fun pullFromDevice(device: TargetDevice, pkgs: List<String>) {
        pullDevice = device
        val ctx = getApplication<Application>()
        var submitted = 0
        var silentOk = 0
        var conflicts = 0
        // 整个批次仅解析一次本机端点，避免每个应用重复发现
        val selfEp = runCatching { resolveSelfAdb() }.getOrNull()
        if (selfEp == null) {
            AppLogger.i("SelfAdb", "本机 ADB 不可达，拉回回退至系统安装器手动确认")
        }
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
                val label = _compareItems.value.firstOrNull { it.packageName == pkg }?.label ?: pkg
                if (localSignatureMismatch(pkg, files)) {
                    // 本机同包名应用签名不同：静默与手动安装均会被拒绝，保留 APK 排队提示卸载本机版本
                    conflicts++
                    pullConflicts[pkg] = PullConflict(device, files)
                    val info = InstallFailures.classify("INSTALL_FAILED_UPDATE_INCOMPATIBLE: signatures do not match")
                    showFailureNotice(
                        SyncEngine.FailureNotice(label, pkg, device.id, device.name, "", info, isPull = true)
                    )
                    SystemNotifier.notifyFailure(ctx, info.title, label, info.detail)
                    recordPullResult(device, pkg, ok = false, rawMsg = "INSTALL_FAILED_UPDATE_INCOMPATIBLE: signatures do not match")
                    return@forEach
                }
                var installedSilently = false
                var retainFiles = false
                if (selfEp != null) {
                    try {
                        _pullProgress.value = L10n.get(R.string.sync_pull_silent_installing, pkg)
                        SyncService.update(ctx, L10n.get(R.string.sync_pull_silent_installing, pkg))
                        adb.install(selfEp.host, selfEp.port, files)
                        installedSilently = true
                        silentOk++
                        recordPullResult(device, pkg, ok = true, rawMsg = "")
                    } catch (e: Exception) {
                        val msg = e.message ?: e.javaClass.simpleName
                        AppLogger.w("SelfAdb", "静默安装失败 $pkg：$msg")
                        if (msg.contains("INSTALL_FAILED")) {
                            // 包管理器明确拒绝：显示失败原因，不再提交系统安装器重复失败；
                            // 签名冲突保留 APK，确认卸载本机版本后可直接安装
                            val info = InstallFailures.classify(msg)
                            if (info.kind == InstallFailures.Kind.SIGNATURE_MISMATCH) {
                                conflicts++
                                pullConflicts[pkg] = PullConflict(device, files)
                                retainFiles = true
                            }
                            showFailureNotice(
                                SyncEngine.FailureNotice(
                                    appLabel = label,
                                    packageName = pkg,
                                    deviceId = device.id,
                                    deviceName = device.name,
                                    rawMessage = msg,
                                    info = info,
                                    isPull = true
                                )
                            )
                            SystemNotifier.notifyFailure(ctx, L10n.get(R.string.sync_pull_install_failed_title), label, msg)
                            recordPullResult(device, pkg, ok = false, rawMsg = msg)
                            installedSilently = true // 已处理完毕，不回退手动安装
                        } else {
                            _toast.value = L10n.get(R.string.sync_pull_silent_failed_fallback)
                        }
                    } finally {
                        _pullProgress.value = null
                    }
                }
                if (!installedSilently) {
                    LocalInstaller.install(ctx, pkg, files)
                    submitted++
                    // 保留缓存副本至安装结果返回：签名冲突时确认卸载本机版本后直接安装
                    pendingManualPullFiles[pkg] = files
                    retainFiles = true
                }
                if (!retainFiles) runCatching { dir.deleteRecursively() }
            } catch (e: Exception) {
                val msg = e.message ?: e.javaClass.simpleName
                showFailureNotice(
                    SyncEngine.FailureNotice(
                        appLabel = pkg,
                        packageName = pkg,
                        deviceId = device.id,
                        deviceName = device.name,
                        rawMessage = msg,
                        info = InstallFailures.Info(InstallFailures.Kind.CONNECTION, L10n.get(R.string.sync_pull_failed_title), msg.take(160)),
                        isPull = true
                    )
                )
                SystemNotifier.notifyFailure(ctx, L10n.get(R.string.sync_pull_failed_title), "$pkg ← ${device.name}", msg.take(160))
            }
        }
        pendingPullResults = submitted
        if (conflicts > 0) {
            _toast.value = L10n.get(R.string.sync_pull_conflict_summary, conflicts)
        } else {
            _toast.value = when {
                submitted > 0 && selfEp == null ->
                    L10n.quantity(R.plurals.sync_submitted_for_install, submitted) + "\n" + L10n.get(R.string.sync_pull_manual_hint)
                submitted > 0 -> L10n.quantity(R.plurals.sync_submitted_for_install, submitted)
                silentOk > 0 -> L10n.get(R.string.sync_pull_silent_done, silentOk)
                else -> _toast.value
            }
        }
        if (submitted == 0 && silentOk > 0 && _compareDevice.value?.id == device.id) {
            openCompare(device)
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

    /** 重新检测当前网络（进入设备页时及扫描前后调用），结果供界面显示本设备 IP、网关与虚拟网卡状态 */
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
     * @param bypassVpn true 表示用户已知代理开启仍要扫描：绑定真实 Wi-Fi 网卡直接发送数据包，尝试绕过 VPN 的 TUN；
     *                  false 表示先行检测，发现虚拟网卡时不扫描，并通过 _vpnNotice 引导用户关闭代理
     */
    fun scanLan(bypassVpn: Boolean = false) {
        val ports = parsePorts(_scanPorts.value)
        if (ports.isEmpty()) {
            _toast.value = L10n.get(R.string.sync_scan_ports_invalid)
            return
        }
        viewModelScope.launch {
            val app = getApplication<Application>()
            val info = LanScanner.inspect(app)
            _netInfo.value = info
            // 虚拟网卡开启且用户未选择“仍然扫描（绕过）”时：不扫描虚假网段，并显示对话框提醒用户关闭代理
            if (info.vpnActive && !bypassVpn) {
                _vpnNotice.value = info
                _found.value = emptyList()
                return@launch
            }
            _scanningLan.value = true
            _found.value = emptyList()
            verifyJob?.cancel()
            try {
                // 子网扫描与 mDNS 并行：无线调试使用随机端口，仅扫固定端口会漏掉此类设备
                val mdnsDeferred = async(Dispatchers.IO) {
                    runCatching { AdbMdns.findConnectAll(app, 6000) }.getOrDefault(emptyList())
                }
                val subnetFound = LanScanner.scan(app, ports, bypassVpn = bypassVpn)
                val mdnsFound = mdnsDeferred.await().map { svc ->
                    LanScanner.FoundDevice(svc.host, svc.port, isSelf = svc.host == info.wifiIp)
                }
                if (mdnsFound.isNotEmpty()) {
                    AppLogger.i("Scan", "mDNS 发现无线调试设备 ${mdnsFound.size} 台：${mdnsFound.joinToString { "${it.ip}:${it.port}" }}")
                }
                val scanned = (subnetFound + mdnsFound).distinctBy { it.ip to it.port }
                    .sortedWith(compareBy({ it.ip }, { it.port }))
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
                AppLogger.i("Scan", "局域网扫描完成：发现 ${scanned.size} 台候选设备（端口 ${ports.joinToString(",")}）")
                // 扫描到候选设备后，逐个执行 ADB 实际连接验证，并标示真正可用的设备
                if (scanned.isNotEmpty()) verifyFoundDevices(scanned)
            } finally {
                _scanningLan.value = false
            }
        }
    }

    /**
     * 并发对每个候选设备执行 ADB 握手验证（仅读取 getprop，不修改设备），逐项回填可用性与设备信息。
     * 验证不占用全局 _busy，仅更新扫描结果列表；重新扫描或离开页面时将取消旧任务。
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
                // 每完成一台设备即立即回填，界面可逐个显示“✓ 可用”
                for (job in jobs) {
                    val (f, result) = job.await()
                    val info = result.getOrNull()
                    val ok = info != null
                    if (ok) {
                        AppLogger.i("Scan", "ADB 连接验证通过：地址=${f.ip}:${f.port}，名称=${info?.marketName?.ifBlank { info.model } ?: ""}")
                    } else {
                        AppLogger.d("Scan", "ADB 连接验证未通过：地址=${f.ip}:${f.port}，原因=${result.exceptionOrNull()?.javaClass?.simpleName ?: "未知"}")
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
                                androidVersion = info?.androidVersion?.trim().orEmpty(),
                                androidId = info?.androidId?.trim().orEmpty(),
                                serial = info?.serial?.trim().orEmpty()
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

    /** 当前推送目标设备：已勾选“发送到”时仅推送至所选设备，否则推送至所有已启用设备 */
    fun targetDevices(): List<TargetDevice> {
        // 同一设备多条记录只保留一条，避免重复推送
        val enabled = DeviceIdentity.mergeDuplicates(_devices.value.filter { it.enabled })
        val picked = _selectedDeviceIds.value
        return if (picked.isEmpty()) enabled else enabled.filter { it.id in picked }
    }

    /** 更新前台服务通知中的进度文本 */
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
     * 停止正在进行的同步或拉回。
     * 不直接取消协程：阻塞中的 ADB socket 无法通过协程取消中断，强制终止还会丢失已完成记录。
     * 改为设置停止标记；当前项目安装完成后，由 SyncEngine 正常退出并返回已完成记录。
     */
    fun stopSync() {
        if (syncJob == null || !_busy.value) return
        if (_stopping.value) return
        engine.requestStop()
        _stopping.value = true
        _toast.value = L10n.get(R.string.apps_stopping_transfer)
    }

    /** 等待当前同步批次结束（冲突确认可在批次进行中点击，确认后排队执行，不与正在传输的任务并发） */
    private suspend fun waitBusyIdle() {
        while (_busy.value) delay(300)
    }

    /** 签名冲突处理：推送时卸载目标设备上的同名应用并重新安装；拉回时卸载本机版本并安装已拉回的 APK */
    fun resolveConflictAndInstall(f: SyncEngine.FailureNotice) {
        if (f.isPull) {
            resolvePullConflict(f)
            return
        }
        val device = _devices.value.firstOrNull { it.id == f.deviceId } ?: run {
            dismissFailureNotice()
            _toast.value = L10n.get(R.string.sync_device_no_longer_exists)
            return
        }
        dismissFailureNotice() // 用户已点击确认，取消超时跳过任务；批次进行中则等待其结束后执行
        viewModelScope.launch {
            waitBusyIdle()
            _busy.value = true
            AppLogger.i("Conflict", "用户已确认卸载目标设备应用并重新安装：${f.appLabel} → ${device.name}")
            try {
                withContext(Dispatchers.IO) {
                    adb.uninstall(device.host, device.port, f.packageName)
                }
                AppLogger.i("Conflict", "已卸载目标设备上的 ${f.appLabel} → ${device.name}，开始重新安装")
                _toast.value = L10n.get(R.string.sync_peer_app_uninstalled_reinstalling, f.appLabel)
                // 不能仅在当前筛选后的 _apps 中查找（用户可能已切换至“系统”页签）；未找到时，单独扫描一次第三方应用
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
                        android.util.Log.w("AppSync", "卸载后重新安装失败：${e.message}")
                        false
                    } finally {
                        // 直传时 ex.dir 为 null，不删除源文件；复制时删除临时目录（见 ApkExtractor.cleanup）
                    }
                }
                AppLogger.log(
                    if (ok) AppLogger.Level.I else AppLogger.Level.W,
                    "Conflict",
                    "重新安装 ${app.label} → ${device.name}：" + if (ok) "成功" else "失败"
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

    /**
     * 拉回签名冲突处理：确认后卸载本机同包名应用（数据将被清除），随后安装保留的拉回 APK。
     * 本机自连 ADB 可用时全程静默；不可用时打开系统卸载界面，检测到卸载完成后自动提交安装。
     */
    private fun resolvePullConflict(f: SyncEngine.FailureNotice) {
        val conflict = pullConflicts.remove(f.packageName)
        dismissFailureNotice()
        if (conflict == null) {
            _toast.value = L10n.get(R.string.sync_pull_conflict_files_gone)
            return
        }
        val ctx = getApplication<Application>()
        viewModelScope.launch {
            waitBusyIdle()
            _busy.value = true
            try {
                val selfEp = runCatching { resolveSelfAdb() }.getOrNull()
                if (selfEp != null) {
                    _toast.value = L10n.get(R.string.sync_pull_uninstalling_local, f.appLabel)
                    withContext(Dispatchers.IO) { adb.uninstall(selfEp.host, selfEp.port, f.packageName) }
                    AppLogger.i("Conflict", "已卸载本机 ${f.appLabel}，开始安装拉回版本")
                    _toast.value = L10n.get(R.string.sync_pull_local_uninstalled_installing, f.appLabel)
                    try {
                        withContext(Dispatchers.IO) { adb.install(selfEp.host, selfEp.port, conflict.files) }
                        recordPullResult(conflict.device, f.packageName, ok = true, rawMsg = "")
                        if (_compareDevice.value?.id == conflict.device.id) openCompare(conflict.device)
                    } catch (e: Exception) {
                        val msg = e.message ?: e.javaClass.simpleName
                        showFailureNotice(f.copy(rawMessage = msg, info = InstallFailures.classify(msg)))
                        recordPullResult(conflict.device, f.packageName, ok = false, rawMsg = msg)
                    } finally {
                        conflict.files.firstOrNull()?.parentFile?.deleteRecursively()
                    }
                } else {
                    // 无自连 ADB：引导系统卸载界面，轮询检测卸载完成后自动继续安装
                    _toast.value = L10n.get(R.string.sync_pull_uninstall_via_system, f.appLabel)
                    val intent = android.content.Intent(
                        android.content.Intent.ACTION_DELETE,
                        android.net.Uri.parse("package:" + f.packageName)
                    ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { ctx.startActivity(intent) }
                    var uninstalled = false
                    for (i in 1..120) {
                        delay(1000)
                        if (runCatching { ctx.packageManager.getPackageInfo(f.packageName, 0) }.isFailure) {
                            uninstalled = true
                            break
                        }
                    }
                    if (uninstalled) {
                        pullDevice = conflict.device
                        pendingPullResults += 1
                        pendingManualPullFiles[f.packageName] = conflict.files
                        LocalInstaller.install(ctx, f.packageName, conflict.files)
                        _toast.value = L10n.get(R.string.sync_pull_local_uninstalled_installing, f.appLabel)
                    } else {
                        conflict.files.firstOrNull()?.parentFile?.deleteRecursively()
                        _toast.value = L10n.get(R.string.sync_pull_uninstall_not_completed, f.appLabel)
                    }
                }
            } catch (e: Exception) {
                conflict.files.firstOrNull()?.parentFile?.deleteRecursively()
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

    /** 扫码获取二维码文本后依次执行：解析 -> 查找 mDNS 配对端口 -> SPAKE2 配对 -> 查找连接端口 -> 添加设备 */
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

                // 配对成功后查找 _adb-tls-connect 端口（随机高位端口），并延长等待时间以便接收其广播
                _pairMessage.value = L10n.get(R.string.sync_paired_finding_connect_port)
                val conn = AdbMdns.findConnect(ctx, 15000)
                if (conn == null) {
                    // 此前此处会静默回退至 5555；在 Android 11 及以上版本中该端口基本无法连接，且容易误导问题排查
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
     * 对签名冲突时卸载目标设备应用并重新安装这类需要用户确认的对话框启动倒计时：
     * 超时未确认时自动跳过重新安装（不卸载目标设备应用、不计入成功），关闭对话框并提示用户，避免流程阻塞。
     */
    private fun showFailureNotice(f: SyncEngine.FailureNotice) {
        // 已有对话框显示时排队，逐个提示，避免批量冲突相互覆盖
        val current = _failureNotice.value
        if (current != null && (current.packageName != f.packageName || current.deviceId != f.deviceId || current.isPull != f.isPull)) {
            if (failureNoticeQueue.none { it.packageName == f.packageName && it.deviceId == f.deviceId && it.isPull == f.isPull }) {
                failureNoticeQueue.addLast(f)
            }
            return
        }
        presentFailureNotice(f)
    }

    private fun presentFailureNotice(f: SyncEngine.FailureNotice) {
        reinstallTimeoutJob?.cancel()
        _failureNotice.value = f
        AppLogger.w("Failure", "${f.appLabel} → ${f.deviceName}：${f.info.title}" + (f.rawMessage.ifBlank { "" }.let { if (it.isBlank()) "" else " [$it]" }))
        if (f.info.kind != InstallFailures.Kind.SIGNATURE_MISMATCH) {
            _reinstallCountdown.value = 0
            return
        }
        AppLogger.i("Conflict", "已显示卸载目标设备应用并重新安装的确认提示：${f.appLabel} → ${f.deviceName}，${REINSTALL_CONFIRM_TIMEOUT_SEC} 秒内未确认将跳过")
        reinstallTimeoutJob = viewModelScope.launch {
            var sec = REINSTALL_CONFIRM_TIMEOUT_SEC
            while (sec >= 1) {
                _reinstallCountdown.value = sec
                delay(1000)
                // 同步批次进行中暂停倒计时：弹窗在批次中途出现时，用户仍有完整的确认时间
                if (!_busy.value) sec--
            }
            // 超时处理：仅当当前对话框仍为该提醒时才自动跳过，避免覆盖用户随后打开的新提醒
            if (_failureNotice.value?.packageName == f.packageName && _failureNotice.value?.deviceId == f.deviceId) {
                _failureNotice.value = null
                _reinstallCountdown.value = 0
                if (f.isPull) {
                    pullConflicts.remove(f.packageName)?.files?.firstOrNull()?.parentFile?.deleteRecursively()
                }
                AppLogger.i("Conflict", "确认超时，已跳过重新安装 ${f.appLabel}（原有应用未作更改）")
                _toast.value = L10n.get(R.string.sync_reinstall_skipped_timeout, f.appLabel)
                showNextFailureNotice()
            }
        }
    }

    fun dismissFailureNotice() {
        reinstallTimeoutJob?.cancel()
        _reinstallCountdown.value = 0
        val current = _failureNotice.value
        _failureNotice.value = null
        // 取消拉回冲突处理即保留本机版本，清除保留的拉回 APK
        if (current?.isPull == true && current.info.kind == InstallFailures.Kind.SIGNATURE_MISMATCH) {
            pullConflicts.remove(current.packageName)?.files?.firstOrNull()?.parentFile?.deleteRecursively()
        }
        showNextFailureNotice()
    }

    private fun showNextFailureNotice() {
        if (_failureNotice.value != null) return
        failureNoticeQueue.removeFirstOrNull()?.let { presentFailureNotice(it) }
    }

    fun dismissPairMessage() {
        _pairMessage.value = null
    }

    // ---- 待同步 ----

    /** 自动对比全部已启用设备，汇总本设备版本较新或目标设备未安装的待同步应用（忽略名单中的应用除外） */
    fun refreshPending() {
        if (_pendingChecking.value) return
        viewModelScope.launch {
            _pendingChecking.value = true
            try {
                // 同一设备多条记录只检查一次，避免待同步与无法连接计数重复
                val devices = DeviceIdentity.mergeDuplicates(_devices.value.filter { it.enabled })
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
                        if (failed > 0) "（$failed 台设备无法连接，未计入）" else ""
                )
                if (failed > 0) _toast.value = L10n.get(R.string.pending_with_unreachable, items.size, failed)
            } catch (e: Exception) {
                _toast.value = L10n.get(R.string.pending_check_failed, e.message ?: e.javaClass.simpleName)
            } finally {
                _pendingChecking.value = false
            }
        }
    }

    /** 全局忽略：记录该应用后，全选、待同步与对比批量勾选均自动跳过（与原待同步排除名单为同一份数据） */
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

    /** 批量推送待同步应用中需要更新的项目（每台设备仅推送其缺少或版本较旧的应用） */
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
     * 端口自动恢复：通过 mDNS 发现全部 _adb-tls-connect 服务，逐个连接并使用
     * android_id 或序列号核对是否为同一台设备；若是，则更新 host/port 并保存。
     * 无稳定身份记录的旧设备无法核对，返回 null（显示原有引导对话框）。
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
                AppLogger.i("Connect", "已自动恢复设备连接地址 ${d.name}：${d.host}:${d.port} → ${svc.host}:${svc.port}")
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
