package com.lh.appsync

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID

class SyncViewModel(app: Application) : AndroidViewModel(app) {

    private val store = DeviceStore(app)
    private val scanner = AppScanner(app)
    private val engine = SyncEngine(app)
    private val adb = AdbClient()

    private val _apps = MutableStateFlow<List<AppEntry>>(emptyList())
    val apps: StateFlow<List<AppEntry>> = _apps.asStateFlow()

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

    private val _toast = MutableStateFlow<String?>(null)
    val toast: StateFlow<String?> = _toast.asStateFlow()

    init {
        viewModelScope.launch {
            _themeMode.value = store.loadThemeMode()
            _devices.value = store.loadDevices()
            _history.value = store.loadHistory()
            _apps.value = scanner.scan()
        }
    }

    fun setThemeMode(mode: ThemeMode) {
        _themeMode.value = mode
        viewModelScope.launch { store.saveThemeMode(mode) }
    }

    fun refreshApps() {
        viewModelScope.launch { _apps.value = scanner.scan() }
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
                _devices.value = _devices.value.map {
                    if (it.id == id) it.copy(model = info.model, androidVersion = info.androidVersion, lastSeen = now, lastConnected = now) else it
                }
                store.saveDevices(_devices.value)
                _toast.value = "已连接 ${info.model}（Android ${info.androidVersion}）"
            } catch (e: Exception) {
                _toast.value = "连接失败：${e.message ?: e.javaClass.simpleName}"
            } finally {
                _busy.value = false
            }
        }
    }

    fun startSync() {
        val targets = _apps.value.filter { it.packageName in _selected.value }
        val devices = _devices.value.filter { it.enabled }
        if (targets.isEmpty()) { _toast.value = "请先选择要同步的应用"; return }
        if (devices.isEmpty()) { _toast.value = "请先添加目标设备"; return }

        viewModelScope.launch {
            _busy.value = true
            _progress.value = SyncEngine.Progress(appTotal = targets.size, deviceTotal = devices.size)
            try {
                val records = engine.sync(targets, devices) { p -> _progress.value = p }
                store.appendHistory(records)
                _history.value = store.loadHistory()
                val ok = records.count { it.success }
                _toast.value = "同步完成：成功 $ok / ${records.size}"
            } catch (e: Exception) {
                _toast.value = "同步出错：${e.message ?: e.javaClass.simpleName}"
            } finally {
                _busy.value = false
                _progress.value = null
            }
        }
    }

    fun consumeToast() { _toast.value = null }
}
