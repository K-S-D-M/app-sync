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

