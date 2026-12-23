@file:OptIn(ExperimentalMaterial3Api::class)

package com.lh.appsync

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            val vm: SyncViewModel = viewModel()
            val mode by vm.themeMode.collectAsState()
            AppSyncTheme(mode) { AppRoot(vm) }
        }
    }
}

@Composable
fun AppRoot(vm: SyncViewModel = viewModel()) {
    val snackbar = remember { SnackbarHostState() }
    val toast by vm.toast.collectAsState()
    val compareDevice by vm.compareDevice.collectAsState()
    val guide by vm.guide.collectAsState()
    val qrScanning by vm.qrScanning.collectAsState()
    val pairing by vm.pairing.collectAsState()
    val pairMessage by vm.pairMessage.collectAsState()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var showHelp by rememberSaveable { mutableStateOf(false) }
    var showLogs by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(toast) {
        toast?.let { snackbar.showSnackbar(it); vm.consumeToast() }
    }

    // Android 13+ 通知权限：不申请的话“安装失败通知”和同步进度通知都会被系统静默丢弃
    val appCtx = LocalContext.current
    val notifPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33) {
            val granted = ContextCompat.checkSelfPermission(
                appCtx, Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    // 同步/拉取期间保持主设备屏幕常亮（双保险：前台服务里还有 WakeLock + WiFi 锁）
    val busyForScreen by vm.busy.collectAsState()
    val view = LocalView.current
    DisposableEffect(busyForScreen) {
        view.keepScreenOn = busyForScreen
        onDispose { view.keepScreenOn = false }
    }

    guide?.let { ConnectGuideDialog(it) { vm.dismissGuide() } }
    val failure by vm.failureNotice.collectAsState()
    val reinstallCountdown by vm.reinstallCountdown.collectAsState()
    val busyGlobal by vm.busy.collectAsState()
    failure?.let { f ->
        AlertDialog(
            onDismissRequest = { vm.dismissFailureNotice() },
            icon = { Icon(Icons.Default.WarningAmber, null, tint = MaterialTheme.colorScheme.error) },
            title = { Text(f.info.title) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${f.appLabel} → ${f.deviceName}", style = MaterialTheme.typography.titleSmall)
                    Text(f.info.detail, style = MaterialTheme.typography.bodySmall)
                    if (f.info.kind == InstallFailures.Kind.SIGNATURE_MISMATCH) {
                        // 明确提醒数据会被清空：卸载对方应用 = 该应用在对方手机上的数据全部删除
                        Text(
                            "⚠ 点「卸载对方并重装」会先卸载对方手机上的这个应用，它在对方手机里的数据（登录状态、设置、本地记录等）会被清空，且无法恢复。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                        if (reinstallCountdown > 0) {
                            Text(
                                "$reinstallCountdown 秒内未点「卸载对方并重装」将自动跳过本次重装（对方旧包保持不变，不影响其它设备安装）。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    if (f.rawMessage.isNotBlank()) {
                        Text(
                            "原始报错：${f.rawMessage.trim().take(180)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (f.info.kind == InstallFailures.Kind.SIGNATURE_MISMATCH) {
                        Button(
                            onClick = { vm.resolveConflictAndInstall(f) },
                            enabled = !busyGlobal,
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        ) { Text("卸载对方并重装") }
                    }
                    TextButton(onClick = { vm.dismissFailureNotice() }) { Text("知道了") }
                }
            },
        )
    }
    pairMessage?.let { msg ->
        AlertDialog(
            onDismissRequest = { vm.dismissPairMessage() },
            title = { Text(if (pairing) "配对中" else "配对结果") },
            text = {
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    if (pairing) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                    }
                    Text(msg)
                }
            },
            confirmButton = { TextButton(onClick = { vm.dismissPairMessage() }) { Text("好") } },
        )
    }

    // 兜底：任何全屏子页（日志 / 引导 / 扫码 / 对比）打开时，系统返回键一律回到 App 主页，
    // 绝不直接退出 Activity 回到桌面。子页自身也注册了 BackHandler，两处幂等。
    BackHandler(enabled = showHelp || showLogs || qrScanning || compareDevice != null) {
        when {
            showHelp -> showHelp = false
            showLogs -> showLogs = false
            qrScanning -> vm.stopQrScan()
            compareDevice != null -> vm.closeCompare()
        }
    }

    if (showHelp) {
        HelpScreen { showHelp = false }
        return
    }

    if (showLogs) {
        LogScreen { showLogs = false }
        return
    }

    if (qrScanning) {
        QrScanScreen(onScanned = { vm.onQrScanned(it) }, onBack = { vm.stopQrScan() })
        return
    }

    val compare = compareDevice
    if (compare != null) {
        CompareScreen(vm, compare) { vm.closeCompare() }
        return
    }

    val scheme = MaterialTheme.colorScheme
    Scaffold(
        containerColor = scheme.background,
        contentColor = scheme.onBackground,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            CenterAlignedTopAppBar(
                title = { Text("应用同步", fontWeight = FontWeight.SemiBold) },
                colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                    containerColor = scheme.background,
                    scrolledContainerColor = scheme.background,
                    titleContentColor = scheme.onBackground,
                    actionIconContentColor = scheme.onSurfaceVariant,
                ),
                actions = {
                    IconButton(onClick = { showLogs = true }) { Icon(Icons.Default.Article, "运行日志") }
                    IconButton(onClick = { showHelp = true }) { Icon(Icons.Default.HelpOutline, "使用引导") }
                    IconButton(onClick = { tab = 3 }) { Icon(Icons.Default.Settings, "设置") }
                },
            )
        },
        bottomBar = {
            NavigationBar(containerColor = scheme.surfaceContainer, tonalElevation = 0.dp) {
                NavigationBarItem(
                    selected = tab == 0,
                    onClick = { tab = 0 },
                    icon = { Icon(Icons.Default.Apps, null) },
                    label = { Text("应用") },
                )
                NavigationBarItem(
                    selected = tab == 1,
                    onClick = { tab = 1 },
                    icon = { Icon(Icons.Default.Devices, null) },
                    label = { Text("设备") },
                )
                NavigationBarItem(
                    selected = tab == 2,
                    onClick = { tab = 2 },
                    icon = { Icon(Icons.Default.History, null) },
                    label = { Text("历史") },
                )
            }
        },
    ) { pad ->
        // 底部 tab 不退出 App：非首页时按系统返回键回到首页
        BackHandler(enabled = tab != 0) { tab = 0 }
        Box(Modifier.padding(pad).fillMaxSize()) {
            when (tab) {
                0 -> AppsTab(vm)
                1 -> DevicesTab(vm)
                2 -> HistoryTab(vm)
                else -> SettingsTab(vm, onBack = { tab = 0 }, onHelp = { showHelp = true }, onLogs = { showLogs = true })
            }
        }
    }
}

/** 应用原始图标（带圆角容器） */
@Composable
fun AppIcon(icon: android.graphics.drawable.Drawable?, size: Int = 44) {
    val bmp: ImageBitmap? = remember(icon) {
        icon?.let { runCatching { it.toBitmap(96, 96).asImageBitmap() }.getOrNull() }
    }
    Box(
        Modifier.size(size.dp).clip(RoundedCornerShape(12.dp)),
        contentAlignment = Alignment.Center,
    ) {
        if (bmp != null) {
            androidx.compose.foundation.Image(
                bitmap = bmp,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Fit,
            )
        } else {
            Icon(
                Icons.Default.Android,
                null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size((size * 0.6f).dp),
            )
        }
    }
}

@Composable
fun AppsTab(vm: SyncViewModel) {
    val apps by vm.apps.collectAsState()
    val selected by vm.selected.collectAsState()
    val busy by vm.busy.collectAsState()
    val stopping by vm.stopping.collectAsState()
    val progress by vm.progress.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }

    val devices by vm.devices.collectAsState()
    val enabledDevices = remember(devices) { devices.filter { it.enabled } }
    val selectedDeviceIds by vm.selectedDeviceIds.collectAsState()

    Column(Modifier.fillMaxSize()) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = { Text("搜索应用或包名") },
            leadingIcon = { Icon(Icons.Default.Search, null) },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = { query = "" }) { Icon(Icons.Default.Clear, "清空") }
                }
            },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            singleLine = true,
            shape = RoundedCornerShape(28.dp),
            colors = OutlinedTextFieldDefaults.colors(
                unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
            ),
        )

        val filter by vm.filter.collectAsState()
        val scanning by vm.scanning.collectAsState()
        SingleChoiceSegmentedButtonRow(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        ) {
            val labels = listOf("第三方" to AppFilter.THIRD_PARTY, "系统" to AppFilter.SYSTEM, "全部" to AppFilter.ALL)
            labels.forEachIndexed { i, (label, f) ->
                SegmentedButton(
                    selected = filter == f,
                    onClick = { vm.setFilter(f) },
                    shape = SegmentedButtonDefaults.itemShape(i, labels.size),
                ) { Text(label) }
            }
        }
        // 发送到哪些设备（不选 = 所有已启用设备）
        if (enabledDevices.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("发送到", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                enabledDevices.forEach { d ->
                    FilterChip(
                        selected = d.id in selectedDeviceIds,
                        onClick = { vm.toggleDeviceSelected(d.id) },
                        label = { Text(d.name) },
                    )
                }
                if (selectedDeviceIds.isNotEmpty()) {
                    TextButton(onClick = { vm.clearDeviceSelection() }, contentPadding = PaddingValues(horizontal = 6.dp)) { Text("全部") }
                }
            }
            if (enabledDevices.size >= 2) {
                val picked = selectedDeviceIds.size
                Text(
                    if (picked == 0) "已添加 ${enabledDevices.size} 台：点设备名可只推其中几台，不选则全部推送"
                    else "已选 $picked 台：一次同步会依次推送到这 $picked 台（可多选）",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
        }

        if (scanning) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))

        val filtered = remember(apps, query) {
            apps.filter {
                query.isBlank() || it.label.contains(query, true) || it.packageName.contains(query, true)
            }
        }

        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "已选 ${selected.size} / ${filtered.size}",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { vm.selectAll(filtered) }) { Text("全选") }
            TextButton(onClick = { vm.clearSelection() }) { Text("清空") }
            IconButton(onClick = { vm.refreshApps() }) { Icon(Icons.Default.Refresh, "刷新") }
        }

        if (progress != null) {
            val p = progress!!
            Card(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            ) {
                Column(Modifier.padding(12.dp)) {
                    LinearProgressIndicator(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        if (stopping) "正在停止：等当前这一项装完就停…"
                        else "${p.currentApp} → ${p.currentDevice}",
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "应用 ${p.appIndex + 1}/${p.appTotal} · 设备 ${p.deviceIndex + 1}/${p.deviceTotal}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            items(filtered, key = { it.packageName }) { app ->
                val checked = app.packageName in selected
                AppRow(
                    app = app,
                    checked = checked,
                    onToggle = { vm.toggleSelect(app.packageName) },
                )
            }
            item { Spacer(Modifier.height(88.dp)) }
        }

        Surface(
            color = MaterialTheme.colorScheme.surfaceContainer,
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = { vm.startSync() },
                    enabled = !busy && selected.isNotEmpty(),
                    modifier = Modifier.weight(1f).height(48.dp),
                    shape = RoundedCornerShape(24.dp),
                ) {
                    if (busy) {
                        CircularProgressIndicator(
                            Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                    val picked = selectedDeviceIds.size
                    Text(
                        if (busy && stopping) "正在停止…"
                        else if (busy) "同步中…"
                        else if (picked == 0) "开始同步（${selected.size}）"
                        else "开始同步（${selected.size} → ${picked} 台）",
                    )
                }
                if (busy) {
                    OutlinedButton(
                        onClick = { vm.stopSync() },
                        enabled = !stopping,
                        modifier = Modifier.height(48.dp),
                        shape = RoundedCornerShape(24.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    ) { Text(if (stopping) "正在停止…" else "停止") }
                }
            }
        }
    }
}

@Composable
fun AppRow(app: AppEntry, checked: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onToggle)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppIcon(app.icon)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                app.label,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                buildString {
                    append(app.versionName)
                    append(" (")
                    append(app.versionCode)
                    append(")")
                    if (app.totalBytes > 0) {
                        append("  ")
                        append("%.1f MB".format(app.totalBytes / 1048576.0))
                    }
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Checkbox(checked = checked, onCheckedChange = { onToggle() })
    }
}

@Composable
fun DevicesTab(vm: SyncViewModel) {
    val devices by vm.devices.collectAsState()
    val found by vm.found.collectAsState()
    val scanningLan by vm.scanningLan.collectAsState()
    val verifyingFound by vm.verifyingFound.collectAsState()
    val busy by vm.busy.collectAsState()
    // 当前网络状态（本机 WiFi IP / 网关 / 是否开着代理虚拟网卡）与虚拟网卡提醒
    val netInfo by vm.netInfo.collectAsState()
    val vpnNotice by vm.vpnNotice.collectAsState()
    var showIpGuide by remember { mutableStateOf(false) }
    // 每次进入设备页检测一次网络（切到其他 Tab 再回来会重新检测，比如刚连上热点/刚关掉代理）
    LaunchedEffect(Unit) { vm.refreshNetInfo() }
    var showDialog by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var host by remember { mutableStateOf("") }
    var port by remember { mutableStateOf("5555") }
    // 编辑已有设备（改名称/IP/端口）
    var editDevice by remember { mutableStateOf<TargetDevice?>(null) }
    var editName by remember { mutableStateOf("") }
    var editHost by remember { mutableStateOf("") }
    var editPort by remember { mutableStateOf("5555") }

    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        item {
            Spacer(Modifier.height(8.dp))
            Text("已添加设备", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }

        if (devices.isEmpty()) {
            item {
                Card(
                    Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                ) {
                    Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Default.DevicesOther, null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(6.dp))
                        Text("还没有目标设备", style = MaterialTheme.typography.titleSmall)
                        Text("先扫描局域网，或手动添加 IP:5555", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }

        items(devices, key = { it.id }) { d ->
            Card(
                Modifier.fillMaxWidth().padding(vertical = 5.dp),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            ) {
                Column(Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Smartphone, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(26.dp))
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(d.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                            Text(
                                if (d.model.isNotBlank() || d.marketName.isNotBlank()) {
                                    val title = d.marketName.ifBlank { d.model }
                                    val extra = if (d.marketName.isNotBlank() && d.model.isNotBlank() && d.marketName != d.model)
                                        "（${d.model}）" else ""
                                    "$title$extra · Android ${d.androidVersion} · ${d.host}:${d.port}"
                                } else "${d.host}:${d.port}（未测试）",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(onClick = {
                            editDevice = d; editName = d.name; editHost = d.host; editPort = d.port.toString()
                        }) {
                            Icon(Icons.Default.Edit, "编辑名称/IP", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        IconButton(onClick = { vm.removeDevice(d.id) }) {
                            Icon(Icons.Default.DeleteOutline, "删除", tint = MaterialTheme.colorScheme.error)
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(
                            onClick = { vm.testDevice(d.id) },
                            enabled = !busy,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                        ) { Text("测试连接") }
                        Button(
                            onClick = { vm.openCompare(d) },
                            enabled = !busy,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                        ) { Text("对比应用") }
                    }
                }
            }
        }

        // 当前网络状态卡片：识别虚拟网卡（VPN/TUN）并引导；连着热点时直接显示本机 IP 与网关（对方手机 IP）
        item {
            val info = netInfo
            Card(
                Modifier.fillMaxWidth().padding(vertical = 6.dp),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(
                    containerColor = if (info?.vpnActive == true) MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f)
                    else MaterialTheme.colorScheme.surfaceContainerLow,
                ),
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    when {
                        info == null -> Text("正在检测当前网络…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        info.vpnActive -> {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.Warning, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("检测到虚拟网卡（VPN / 代理 TUN）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.error)
                            }
                            Text(
                                "当前活跃网络是代理的虚拟网卡" + (info.activeIp?.let { "（$it）" } ?: "") +
                                    "，直接扫描会得到 198.18.x.x 之类的假地址。推荐先关闭代理 App 的 TUN / VPN 模式再扫描。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (info.wifiIp != null) {
                                Text(
                                    "已找到 WiFi 真实网卡：本机 ${info.wifiIp}" +
                                        (info.gateway?.let { " · 网关（对方热点手机）$it" } ?: ""),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                        info.wifiIp != null -> {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.Wifi, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("已连接 WiFi / 热点", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            }
                            Text(
                                "本机 IP ${info.wifiIp} · 对方热点手机（网关）IP：${info.gateway ?: "未读取到"}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                if (info.gateway != null) "连的是对方手机热点时，网关地址就是对方手机的 IP，可直接点下面「把网关添加为设备」。"
                                else "没读到网关地址时：到 设置 → WLAN → 点当前热点 → 查看详情里的「网关」，再手动添加设备。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        else -> {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.WifiOff, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("未连接 WiFi / 热点", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            }
                            Text("当前是移动数据或其他网络，扫不到局域网设备。请先连接对方手机的热点。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val gw = info?.gateway
                        if (!gw.isNullOrBlank()) {
                            TextButton(onClick = { vm.addGatewayDevice(gw) }, contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)) {
                                Icon(Icons.Default.Add, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(2.dp))
                                Text("把网关添加为设备")
                            }
                        }
                        TextButton(onClick = { showIpGuide = true }, contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)) {
                            Text("对方 IP 怎么查？")
                        }
                    }
                }
            }
        }

        item {
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("局域网发现", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
                OutlinedButton(onClick = { vm.startQrScan() }, shape = RoundedCornerShape(20.dp)) {
                    Icon(Icons.Default.Camera, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("扫码配对")
                }
                Spacer(Modifier.width(6.dp))
                FilledTonalButton(onClick = { vm.scanLan() }, enabled = !scanningLan, shape = RoundedCornerShape(20.dp)) {
                    if (scanningLan) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    else Icon(Icons.Default.WifiFind, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (scanningLan) "扫描中…" else if (verifyingFound) "验证中…" else "扫描")
                }
            }
            val scanPorts by vm.scanPorts.collectAsState()
            OutlinedTextField(
                value = scanPorts,
                onValueChange = { vm.setScanPorts(it) },
                label = { Text("扫描端口（默认 5555，可填多个：5555,37xxx 或 5000-5010）") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                shape = RoundedCornerShape(12.dp),
                textStyle = MaterialTheme.typography.bodySmall,
            )
        }

        if (found.isNotEmpty()) {
            item {
                val avail = LanScanner.availableDevices(found)
                if (avail.isNotEmpty()) {
                    FilledTonalButton(
                        onClick = { vm.addAllAvailableFound() },
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Icon(Icons.Default.AddCircle, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("一键添加全部可用设备（${avail.size}）")
                    }
                }
            }
            items(found, key = { "found-" + it.ip + ":" + it.port }) { f ->
                val statusText = when {
                    f.isSelf -> "（本机）"
                    f.adbOk == true -> "✓ 可用"
                    f.adbOk == false -> "✗ 无法 ADB 连接"
                    verifyingFound -> "验证中…"
                    else -> ""
                }
                val nameLine = f.deviceName.ifBlank {
                    f.ip + when {
                        f.isSelf -> "（本机）"
                        f.isGateway -> "（热点主机 / 网关）"
                        else -> ""
                    }
                }
                val subLine = buildString {
                    if (f.deviceName.isNotBlank()) append(f.ip)
                    append(" · 端口 ${f.port}")
                    if (f.androidVersion.isNotBlank()) append(" · Android ${f.androidVersion}")
                    if (statusText.isNotBlank()) append(" · $statusText")
                }
                ListItem(
                    headlineContent = {
                        Text(
                            nameLine + if (f.deviceName.isNotBlank() && f.isGateway) "（热点主机）" else "",
                            fontWeight = FontWeight.Medium,
                        )
                    },
                    supportingContent = { Text(subLine, style = MaterialTheme.typography.bodySmall) },
                    leadingContent = {
                        Icon(
                            when (f.adbOk) {
                                true -> Icons.Default.CheckCircle
                                false -> Icons.Default.ErrorOutline
                                else -> Icons.Default.Devices
                            },
                            null,
                            tint = when (f.adbOk) {
                                true -> MaterialTheme.colorScheme.primary
                                false -> MaterialTheme.colorScheme.error
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    },
                    trailingContent = {
                        if (!f.isSelf) TextButton(onClick = { vm.addDeviceFromFound(f) }) { Text("添加") }
                    },
                )
            }
        } else if (!scanningLan && found.isEmpty()) {
            item {
                Text("点“扫描”发现同一 WiFi 下开着所填端口的设备，并逐个验证 ADB 是否真正可用（✓ 可用才连得上）；开着代理时会先提醒关闭虚拟网卡", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 6.dp))
            }
        }

        item {
            Spacer(Modifier.height(12.dp))
            OutlineButton(onClick = { showDialog = true }, Modifier.fillMaxWidth()) { "手动添加设备" }
            Spacer(Modifier.height(80.dp))
        }
    }

    if (showDialog) {
        AlertDialog(
            onDismissRequest = { showDialog = false },
            title = { Text("添加目标设备") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(name, { name = it }, label = { Text("名称") }, singleLine = true, shape = RoundedCornerShape(12.dp))
                    OutlinedTextField(host, { host = it }, label = { Text("IP 地址") }, singleLine = true, shape = RoundedCornerShape(12.dp))
                    OutlinedTextField(port, { port = it }, label = { Text("端口") }, singleLine = true, shape = RoundedCornerShape(12.dp))
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (name.isNotBlank() && host.isNotBlank()) {
                            vm.addDevice(name, host, port.toIntOrNull() ?: 5555)
                            name = ""; host = ""; port = "5555"; showDialog = false
                        }
                    },
                ) { Text("添加") }
            },
            dismissButton = { TextButton({ showDialog = false }) { Text("取消") } },
        )
    }

    editDevice?.let { d ->
        AlertDialog(
            onDismissRequest = { editDevice = null },
            title = { Text("编辑设备") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(editName, { editName = it }, label = { Text("名称") }, singleLine = true, shape = RoundedCornerShape(12.dp))
                    OutlinedTextField(editHost, { editHost = it }, label = { Text("IP 地址") }, singleLine = true, shape = RoundedCornerShape(12.dp))
                    OutlinedTextField(editPort, { editPort = it }, label = { Text("端口") }, singleLine = true, shape = RoundedCornerShape(12.dp))
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (editName.isNotBlank() && editHost.isNotBlank()) {
                            vm.updateDevice(d.id, editName, editHost, editPort.toIntOrNull() ?: 5555)
                            editDevice = null
                        }
                    },
                ) { Text("保存") }
            },
            dismissButton = { TextButton({ editDevice = null }) { Text("取消") } },
        )
    }

    // 虚拟网卡（VPN / 代理 TUN）提醒弹窗：说明原因、推荐关闭，附带“尝试绕过”入口
    vpnNotice?.let { info ->
        AlertDialog(
            onDismissRequest = { vm.dismissVpnNotice() },
            icon = { Icon(Icons.Default.Warning, null, tint = MaterialTheme.colorScheme.error) },
            title = { Text("检测到虚拟网卡（VPN / 代理）") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("当前活跃网络是 VPN / 代理的虚拟网卡（TUN）" + (info.activeIp?.let { "，本机地址显示为 $it" } ?: "") + "。")
                    if (NetCheck.isFakeIp(info.activeIp)) {
                        Text(
                            "198.18.0.0/15 是 Clash、FlClash、mihomo 等代理在 TUN 模式下常用的 fake-ip 假地址段；按这个网段扫出来的“设备”全是假的（端口能连上也是代理在应答）。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text("推荐做法：先打开代理 App 关闭「TUN / 虚拟网卡 / VPN」模式（或直接退出代理），再点「重新检测并扫描」。", fontWeight = FontWeight.Medium)
                    if (info.wifiIp != null) {
                        Text(
                            "已找到 WiFi 真实网卡：本机 ${info.wifiIp}" + (info.gateway?.let { "，网关（对方热点手机）IP：$it" } ?: "") +
                                "。也可以点「仍然扫描（尝试绕过）」，由 App 绑定这块 WiFi 网卡直接访问局域网（并非所有代理都放行，关闭代理最稳）。",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    } else {
                        Text(
                            "当前也没有检测到已连接的 WiFi / 热点：请先连上对方手机热点（用移动数据时没有局域网可扫）。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            confirmButton = { TextButton(onClick = { vm.dismissVpnNotice(); vm.scanLan() }) { Text("重新检测并扫描") } },
            dismissButton = {
                Column(horizontalAlignment = Alignment.End) {
                    if (info.canBypass) {
                        TextButton(onClick = { vm.dismissVpnNotice(); vm.scanLan(bypassVpn = true) }) { Text("仍然扫描（尝试绕过）") }
                    }
                    TextButton(onClick = { vm.dismissVpnNotice() }) { Text("取消") }
                }
            },
        )
    }

    // 对方手机（热点主机）IP 查找引导弹窗
    if (showIpGuide) {
        AlertDialog(
            onDismissRequest = { showIpGuide = false },
            icon = { Icon(Icons.Default.Wifi, null) },
            title = { Text("怎么查对方手机（热点主机）的 IP") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("1. 在这台连热点的手机上看网关（最准）", fontWeight = FontWeight.Medium)
                    Text(
                        "设置 → WLAN → 点当前连接的热点名称（或右侧箭头 / ⓘ）→ 详情里的「网关」地址，就是对方手机在热点局域网里的 IP。小米 / 红米 HyperOS 在 WLAN 列表直接点已连接的热点即可看到。",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text("2. 在开热点的那台手机上看", fontWeight = FontWeight.Medium)
                    Text(
                        "设置 → 关于手机 → 状态信息 → IP 地址（看热点接口那个）；或 个人热点 → 已连接设备。部分机型不直接显示，用第 1 条更稳。",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text("3. 常见默认值（仅供参考，以实际网关为准）", fontWeight = FontWeight.Medium)
                    Text(
                        "安卓热点常见 192.168.43.1；iPhone 个人热点是 172.20.10.1；部分机型是 192.168.0.1 或 192.168.1.1。",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text("4. 填到 App 里", fontWeight = FontWeight.Medium)
                    Text(
                        "连着热点时，设备页顶部卡片会直接显示「本机 IP」和「对方热点手机（网关）IP」，点「把网关添加为设备」即可；也可以「手动添加设备」，IP 填网关，端口默认 5555（Android 11+ 无线调试端口是随机高位端口，建议让对方开无线调试后用「扫码配对」）。",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        "另外对方手机要已开启 ADB：Android 10 及以下先在电脑上执行 adb tcpip 5555；Android 11+ 用无线调试配对。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = { TextButton(onClick = { showIpGuide = false }) { Text("知道了") } },
        )
    }
}

@Composable
fun OutlineButton(onClick: () -> Unit, modifier: Modifier = Modifier, text: () -> String) {
    OutlinedButton(onClick = onClick, modifier = modifier.height(46.dp), shape = RoundedCornerShape(23.dp)) {
        Text(text())
    }
}

@Composable
fun HistoryTab(vm: SyncViewModel) {
    val history by vm.history.collectAsState()
    val fmt = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }

    if (history.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    Icons.Default.Inbox,
                    null,
                    Modifier.size(56.dp),
                    tint = MaterialTheme.colorScheme.outlineVariant,
                )
                Spacer(Modifier.height(10.dp))
                Text("暂无同步记录", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        return
    }

    LazyColumn(Modifier.fillMaxSize()) {
        items(history, key = { it.id }) { r ->
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(36.dp).clip(CircleShape)
                        .background(
                            if (r.success) MaterialTheme.colorScheme.primaryContainer
                            else MaterialTheme.colorScheme.errorContainer
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (r.success) Icons.Default.Check else Icons.Default.Close,
                        null,
                        Modifier.size(20.dp),
                        tint = if (r.success) MaterialTheme.colorScheme.onPrimaryContainer
                        else MaterialTheme.colorScheme.onErrorContainer,
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("${r.appLabel} ${r.versionName}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 1)
                    Text(
                        "${r.deviceName} · ${fmt.format(Date(r.timestamp))}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (!r.success && r.message.isNotBlank()) {
                        Text(
                            r.message,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
        }
    }
}

@Composable
fun SettingsTab(vm: SyncViewModel, onBack: () -> Unit, onHelp: () -> Unit = {}, onLogs: () -> Unit = {}) {
    val mode by vm.themeMode.collectAsState()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var updateResult by remember { mutableStateOf<AppUpdate.CheckResult?>(null) }
    var downloading by remember { mutableStateOf(false) }
    var downloadProgress by remember { mutableIntStateOf(0) }

    fun openUrl(url: String) {
        runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            .onFailure { vm.toastValue("无法打开浏览器，请手动访问：$url") }
    }

    fun downloadAndInstall(release: AppUpdate.Release) {
        if (downloading) return
        downloading = true
        downloadProgress = 0
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                AppUpdate.downloadApk(release.downloadUrl) { p -> downloadProgress = p }
            }
            downloading = false
            when (r) {
                is AppUpdate.DownloadResult.Ready -> {
                    if (!AppUpdate.installApk(ctx, r.file)) {
                        vm.toastValue("请允许「安装未知应用」后再次点检查更新")
                    }
                }
                is AppUpdate.DownloadResult.Failed -> {
                    vm.toastValue("下载失败：${r.message}，可改用「打开发布页」手动下载")
                }
            }
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text("外观", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(8.dp))
        Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
            Column(Modifier.padding(4.dp)) {
                ThemeMode.values().forEach { m ->
                    Row(
                        Modifier.fillMaxWidth().clickable { vm.setThemeMode(m) }.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            when (m) {
                                ThemeMode.SYSTEM -> Icons.Default.BrightnessAuto
                                ThemeMode.LIGHT -> Icons.Default.LightMode
                                ThemeMode.DARK -> Icons.Default.DarkMode
                            },
                            null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.width(14.dp))
                        Text(
                            when (m) {
                                ThemeMode.SYSTEM -> "跟随系统"
                                ThemeMode.LIGHT -> "浅色"
                                ThemeMode.DARK -> "深色"
                            },
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        RadioButton(selected = mode == m, onClick = { vm.setThemeMode(m) })
                    }
                }
            }
        }

        Spacer(Modifier.height(24.dp))
        Text("帮助", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(8.dp))
        Card(
            Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        ) {
            Row(
                Modifier.fillMaxWidth().clickable { onHelp() }
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Default.HelpOutline, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("使用引导（全部功能说明）", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                    Text("首页、多设备同时推送、对比双向同步、签名冲突处理、扫码配对等", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Icon(Icons.Default.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        Spacer(Modifier.height(24.dp))
        Text("诊断", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(8.dp))
        Card(
            Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        ) {
            Row(
                Modifier.fillMaxWidth().clickable { onLogs() }.padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Default.Article, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("运行日志", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                    Text("查看连接、扫描、安装、签名冲突与跳过记录，支持筛选和分享导出", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Icon(Icons.Default.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        Spacer(Modifier.height(24.dp))
        AgentApiSection()

        Spacer(Modifier.height(24.dp))
        Text("关于", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(8.dp))
        Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
            Column(Modifier.padding(16.dp)) {
                Text("应用同步 AppSync", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(4.dp))
                Text(
                    "局域网多设备应用同步：主设备勾选应用，通过 ADB 推送到其它设备。\n不需要 root，不需要第三方服务器。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                Text("v" + BuildConfig.VERSION_NAME, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
            Row(
                Modifier.fillMaxWidth().clickable { openUrl(AppUpdate.PROJECT_URL) }.padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Default.Language, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("项目主页", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                    Text("GitHub 仓库、更新日志与源码", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Icon(Icons.Default.OpenInNew, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
            Row(
                Modifier.fillMaxWidth().clickable {
                    if (checking) return@clickable
                    checking = true
                    scope.launch {
                        val r = withContext(Dispatchers.IO) { AppUpdate.check(BuildConfig.VERSION_NAME) }
                        checking = false
                        updateResult = r
                    }
                }.padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Default.SystemUpdate, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(if (checking) "正在检查更新…" else "检查更新", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                    Text("对比最新版本，发现更新可前往下载", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (checking) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Default.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }

    val upd = updateResult
    if (upd != null) {
        AlertDialog(
            onDismissRequest = { if (!downloading) updateResult = null },
            title = {
                Text(
                    when (upd) {
                        is AppUpdate.CheckResult.Update -> "发现新版本 v${upd.release.version}"
                        is AppUpdate.CheckResult.UpToDate -> "已是最新版本"
                        is AppUpdate.CheckResult.Error -> "检查更新失败"
                    }
                )
            },
            text = {
                when (upd) {
                    is AppUpdate.CheckResult.Update -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("当前 v${BuildConfig.VERSION_NAME} → 新版本 v${upd.release.version}，可直接下载安装，或前往发布页手动下载。")
                        if (upd.release.notes.isNotBlank()) {
                            Text(
                                "更新说明：\n" + upd.release.notes.take(500),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 10,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (downloading) {
                            Spacer(Modifier.height(4.dp))
                            Text("正在下载 $downloadProgress%…", style = MaterialTheme.typography.bodySmall)
                            LinearProgressIndicator(progress = { downloadProgress / 100f }, modifier = Modifier.fillMaxWidth())
                        }
                    }
                    is AppUpdate.CheckResult.UpToDate -> Text("当前 v${BuildConfig.VERSION_NAME} 已是最新版本。")
                    is AppUpdate.CheckResult.Error -> Text("${upd.message}\n请检查网络后重试，或前往项目主页查看发布记录。")
                }
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (upd is AppUpdate.CheckResult.Update) {
                        TextButton(enabled = !downloading, onClick = { downloadAndInstall(upd.release) }) {
                            Text(if (downloading) "下载中…" else "直接下载安装")
                        }
                        TextButton(enabled = !downloading, onClick = {
                            updateResult = null
                            openUrl(upd.release.url)
                        }) { Text("打开发布页") }
                    } else {
                        TextButton(onClick = {
                            updateResult = null
                            openUrl(AppUpdate.RELEASES_URL)
                        }) { Text("打开发布页") }
                    }
                    TextButton(enabled = !downloading, onClick = { updateResult = null }) { Text("关闭") }
                }
            },
        )
    }
}
