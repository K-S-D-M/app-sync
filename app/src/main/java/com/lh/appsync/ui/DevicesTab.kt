@file:OptIn(ExperimentalMaterial3Api::class)

package com.lh.appsync.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.lh.appsync.R
import com.lh.appsync.adb.LanScanner
import com.lh.appsync.adb.NetCheck
import com.lh.appsync.data.DeviceIdentity
import com.lh.appsync.data.L10n
import com.lh.appsync.data.TargetDevice

@Composable
fun DevicesTab(vm: SyncViewModel) {
    val devices by vm.devices.collectAsState()
    val found by vm.found.collectAsState()
    val scanningLan by vm.scanningLan.collectAsState()
    val verifyingFound by vm.verifyingFound.collectAsState()
    val busy by vm.busy.collectAsState()
    // 当前网络状态（本设备 Wi-Fi IP、网关、代理虚拟网卡是否开启）与虚拟网卡提醒
    val netInfo by vm.netInfo.collectAsState()
    val vpnNotice by vm.vpnNotice.collectAsState()
    var showIpGuide by remember { mutableStateOf(false) }
    // 每次进入设备页时检测一次网络（切换至其他页签后返回时将重新检测，例如刚连接热点或刚关闭代理）
    LaunchedEffect(Unit) { vm.refreshNetInfo() }
    var showDialog by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var host by remember { mutableStateOf("") }
    var port by remember { mutableStateOf("5555") }
    // 添加设备对话框各字段的校验错误标记：保存时校验不通过则在对应输入框下显示提示
    var nameError by remember { mutableStateOf(false) }
    var hostError by remember { mutableStateOf(false) }
    var portError by remember { mutableStateOf(false) }
    // 编辑已有设备（修改名称、IP 或端口）
    var editDevice by remember { mutableStateOf<TargetDevice?>(null) }
    var editName by remember { mutableStateOf("") }
    var editHost by remember { mutableStateOf("") }
    var editPort by remember { mutableStateOf("5555") }
    // 编辑设备对话框各字段的校验错误标记
    var editNameError by remember { mutableStateOf(false) }
    var editHostError by remember { mutableStateOf(false) }
    var editPortError by remember { mutableStateOf(false) }
    var deleteDevice by remember { mutableStateOf<TargetDevice?>(null) }

    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        item {
            Spacer(Modifier.height(8.dp))
            Text(stringResource(R.string.devices_added_title), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }

        if (devices.isEmpty()) {
            item {
                Card(
                    Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
                ) {
                    Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Default.DevicesOther, null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(6.dp))
                        Text(stringResource(R.string.devices_empty_title), style = MaterialTheme.typography.titleSmall)
                        Text(stringResource(R.string.devices_empty_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }

        items(devices, key = { it.id }) { d ->
            Card(
                Modifier.fillMaxWidth().padding(vertical = 5.dp),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
            ) {
                Column(Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Smartphone, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(26.dp))
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(DeviceIdentity.displayLabel(d, devices), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                            Text(
                                if (d.model.isNotBlank() || d.marketName.isNotBlank()) {
                                    val title = d.marketName.ifBlank { d.model }
                                    val extra = if (d.marketName.isNotBlank() && d.model.isNotBlank() && d.marketName != d.model) {
                                        "（${d.model}）"
                                    } else {
                                        ""
                                    }
                                    "$title$extra · Android ${d.androidVersion} · ${d.host}:${d.port}"
                                } else {
                                    stringResource(R.string.devices_host_port_untested, d.host, d.port)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(onClick = {
                            editDevice = d
                            editName = d.name
                            editHost = d.host
                            editPort = d.port.toString()
                            editNameError = false
                            editHostError = false
                            editPortError = false
                        }) {
                            Icon(Icons.Default.Edit, stringResource(R.string.devices_cd_edit), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        IconButton(onClick = { deleteDevice = d }) {
                            Icon(Icons.Default.DeleteOutline, stringResource(R.string.devices_cd_delete), tint = MaterialTheme.colorScheme.error)
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(
                            onClick = { vm.testDevice(d.id) },
                            enabled = !busy,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp)
                        ) { Text(stringResource(R.string.devices_test_connection)) }
                        Button(
                            onClick = { vm.openCompare(d) },
                            enabled = !busy,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp)
                        ) { Text(stringResource(R.string.devices_compare_apps)) }
                    }
                }
            }
        }

        // 当前网络状态卡片：识别虚拟网卡（VPN/TUN）并提供引导；连接热点时直接显示本设备 IP 与网关（目标设备 IP）
        item {
            val info = netInfo
            Card(
                Modifier.fillMaxWidth().padding(vertical = 6.dp),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(
                    containerColor = if (info?.vpnActive == true) {
                        MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f)
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerLow
                    }
                )
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    when {
                        info == null -> Text(stringResource(R.string.devices_net_checking), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        info.vpnActive -> {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.Warning, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.devices_vpn_detected_tun), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.error)
                            }
                            Text(
                                if (info.activeIp != null) {
                                    stringResource(R.string.devices_vpn_active_with_ip, info.activeIp.orEmpty())
                                } else {
                                    stringResource(R.string.devices_vpn_active_no_ip)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (info.wifiIp != null) {
                                Text(
                                    if (info.gateway != null) {
                                        stringResource(R.string.devices_wifi_adapter_with_gateway, info.wifiIp.orEmpty(), info.gateway.orEmpty())
                                    } else {
                                        stringResource(R.string.devices_wifi_adapter_no_gateway, info.wifiIp.orEmpty())
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                        info.wifiIp != null -> {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.Wifi, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.devices_wifi_connected), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            }
                            Text(
                                stringResource(R.string.devices_local_gateway_ip, info.wifiIp.orEmpty(), info.gateway ?: stringResource(R.string.devices_gateway_not_read)),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                if (info.gateway != null) {
                                    stringResource(R.string.devices_gateway_hint_has)
                                } else {
                                    stringResource(R.string.devices_gateway_hint_none)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        else -> {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.WifiOff, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.devices_wifi_not_connected), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            }
                            Text(stringResource(R.string.devices_no_wifi_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val gw = info?.gateway
                        if (!gw.isNullOrBlank()) {
                            TextButton(onClick = { vm.addGatewayDevice(gw) }, contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)) {
                                Icon(Icons.Default.Add, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(2.dp))
                                Text(stringResource(R.string.devices_add_gateway))
                            }
                        }
                        TextButton(onClick = { showIpGuide = true }, contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)) {
                            Text(stringResource(R.string.devices_how_to_find_peer_ip))
                        }
                    }
                }
            }
        }

        item {
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.devices_lan_discovery), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
                OutlinedButton(onClick = { vm.startQrScan() }, shape = RoundedCornerShape(20.dp)) {
                    Icon(Icons.Default.Camera, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.devices_scan_qr_pair))
                }
                Spacer(Modifier.width(6.dp))
                FilledTonalButton(onClick = { vm.scanLan() }, enabled = !scanningLan, shape = RoundedCornerShape(20.dp)) {
                    if (scanningLan) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Default.WifiFind, null, Modifier.size(18.dp))
                    }
                    Spacer(Modifier.width(6.dp))
                    Text(
                        if (scanningLan) {
                            stringResource(R.string.devices_scanning)
                        } else if (verifyingFound) {
                            stringResource(R.string.devices_verifying)
                        } else {
                            stringResource(R.string.devices_scan)
                        }
                    )
                }
            }
            val scanPorts by vm.scanPorts.collectAsState()
            OutlinedTextField(
                value = scanPorts,
                onValueChange = { vm.setScanPorts(it) },
                label = { Text(stringResource(R.string.devices_scan_ports_label)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                shape = RoundedCornerShape(12.dp),
                textStyle = MaterialTheme.typography.bodySmall
            )
        }

        if (found.isNotEmpty()) {
            item {
                val avail = LanScanner.availableDevices(found)
                if (avail.isNotEmpty()) {
                    FilledTonalButton(
                        onClick = { vm.addAllAvailableFound() },
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Default.AddCircle, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(pluralStringResource(R.plurals.devices_add_all_available, avail.size, avail.size))
                    }
                }
            }
            items(found, key = { "found-" + it.ip + ":" + it.port }) { f ->
                val selfSuffix = stringResource(R.string.devices_self_suffix)
                val statusText = when {
                    f.isSelf -> selfSuffix
                    f.adbOk == true -> stringResource(R.string.devices_available)
                    f.adbOk == false -> stringResource(R.string.devices_adb_unreachable)
                    verifyingFound -> stringResource(R.string.devices_verifying)
                    else -> ""
                }
                val gatewaySuffix = stringResource(R.string.devices_hotspot_gateway_suffix)
                val nameLine = f.deviceName.ifBlank {
                    f.ip + when {
                        f.isSelf -> selfSuffix
                        f.isGateway -> gatewaySuffix
                        else -> ""
                    }
                }
                val portText = stringResource(R.string.devices_found_port, f.port)
                val subLine = buildString {
                    if (f.deviceName.isNotBlank()) append(f.ip)
                    append(" · " + portText)
                    if (f.androidVersion.isNotBlank()) append(" · Android ${f.androidVersion}")
                    if (statusText.isNotBlank()) append(" · $statusText")
                }
                ListItem(
                    headlineContent = {
                        Text(
                            nameLine + if (f.deviceName.isNotBlank() && f.isGateway) stringResource(R.string.devices_hotspot_host_suffix) else "",
                            fontWeight = FontWeight.Medium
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
                            }
                        )
                    },
                    trailingContent = {
                        if (!f.isSelf) TextButton(onClick = { vm.addDeviceFromFound(f) }) { Text(stringResource(R.string.devices_add)) }
                    }
                )
            }
        } else if (!scanningLan && found.isEmpty()) {
            item {
                Text(stringResource(R.string.devices_scan_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 6.dp))
            }
        }

        item {
            Spacer(Modifier.height(12.dp))
            OutlineButton(
                onClick = {
                    nameError = false
                    hostError = false
                    portError = false
                    showDialog = true
                },
                Modifier.fillMaxWidth()
            ) { L10n.get(R.string.devices_add_manually) }
            Spacer(Modifier.height(80.dp))
        }
    }

    deleteDevice?.let { d ->
        AlertDialog(
            onDismissRequest = { deleteDevice = null },
            title = { Text(stringResource(R.string.devices_delete_title)) },
            text = { Text(stringResource(R.string.devices_delete_body, d.name, d.host, d.port)) },
            confirmButton = {
                TextButton(onClick = {
                    vm.removeDevice(d.id)
                    deleteDevice = null
                }) { Text(stringResource(R.string.devices_cd_delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton({ deleteDevice = null }) { Text(stringResource(R.string.common_cancel)) } }
        )
    }

    if (showDialog) {
        AlertDialog(
            onDismissRequest = { showDialog = false },
            title = { Text(stringResource(R.string.devices_add_target_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        name,
                        {
                            name = it
                            nameError = false
                        },
                        label = { Text(stringResource(R.string.devices_field_name)) },
                        isError = nameError,
                        supportingText = if (nameError) {
                            { Text(stringResource(R.string.devices_error_name_empty)) }
                        } else {
                            null
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        host,
                        {
                            host = it
                            hostError = false
                        },
                        label = { Text(stringResource(R.string.devices_field_ip)) },
                        isError = hostError,
                        supportingText = if (hostError) {
                            { Text(stringResource(R.string.devices_error_ip_empty)) }
                        } else {
                            null
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        port,
                        {
                            port = it
                            portError = false
                        },
                        label = { Text(stringResource(R.string.devices_field_port)) },
                        isError = portError,
                        supportingText = if (portError) {
                            { Text(stringResource(R.string.devices_error_port_invalid)) }
                        } else {
                            null
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        nameError = name.isBlank()
                        hostError = host.isBlank()
                        val portValue = port.toIntOrNull()
                        portError = portValue == null || portValue !in 1..65535
                        if (!nameError && !hostError && !portError) {
                            vm.addDevice(name.trim(), host.trim(), portValue!!)
                            name = ""
                            host = ""
                            port = "5555"
                            showDialog = false
                        }
                    }
                ) { Text(stringResource(R.string.devices_add)) }
            },
            dismissButton = { TextButton({ showDialog = false }) { Text(stringResource(R.string.common_cancel)) } }
        )
    }

    editDevice?.let { d ->
        AlertDialog(
            onDismissRequest = { editDevice = null },
            title = { Text(stringResource(R.string.devices_edit_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        editName,
                        {
                            editName = it
                            editNameError = false
                        },
                        label = { Text(stringResource(R.string.devices_field_name)) },
                        isError = editNameError,
                        supportingText = if (editNameError) {
                            { Text(stringResource(R.string.devices_error_name_empty)) }
                        } else {
                            null
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        editHost,
                        {
                            editHost = it
                            editHostError = false
                        },
                        label = { Text(stringResource(R.string.devices_field_ip)) },
                        isError = editHostError,
                        supportingText = if (editHostError) {
                            { Text(stringResource(R.string.devices_error_ip_empty)) }
                        } else {
                            null
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        editPort,
                        {
                            editPort = it
                            editPortError = false
                        },
                        label = { Text(stringResource(R.string.devices_field_port)) },
                        isError = editPortError,
                        supportingText = if (editPortError) {
                            { Text(stringResource(R.string.devices_error_port_invalid)) }
                        } else {
                            null
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        editNameError = editName.isBlank()
                        editHostError = editHost.isBlank()
                        val editPortValue = editPort.toIntOrNull()
                        editPortError = editPortValue == null || editPortValue !in 1..65535
                        if (!editNameError && !editHostError && !editPortError) {
                            vm.updateDevice(d.id, editName.trim(), editHost.trim(), editPortValue!!)
                            editDevice = null
                        }
                    }
                ) { Text(stringResource(R.string.devices_save)) }
            },
            dismissButton = { TextButton({ editDevice = null }) { Text(stringResource(R.string.common_cancel)) } }
        )
    }

    // 虚拟网卡（VPN 或代理 TUN）提醒对话框：说明原因并建议关闭，同时提供“尝试绕过”入口
    vpnNotice?.let { info ->
        AlertDialog(
            onDismissRequest = { vm.dismissVpnNotice() },
            icon = { Icon(Icons.Default.Warning, null, tint = MaterialTheme.colorScheme.error) },
            title = { Text(stringResource(R.string.devices_vpn_detected_proxy)) },
            text = {
                Column(
                    Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(if (info.activeIp != null) stringResource(R.string.devices_vpn_dialog_active_with_ip, info.activeIp.orEmpty()) else stringResource(R.string.devices_vpn_dialog_active_no_ip))
                    if (NetCheck.isFakeIp(info.activeIp)) {
                        Text(
                            stringResource(R.string.devices_fake_ip_explain),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text(stringResource(R.string.devices_vpn_recommended), fontWeight = FontWeight.Medium)
                    if (info.wifiIp != null) {
                        Text(
                            if (info.gateway != null) {
                                stringResource(R.string.devices_vpn_wifi_found_with_gateway, info.wifiIp.orEmpty(), info.gateway.orEmpty())
                            } else {
                                stringResource(R.string.devices_vpn_wifi_found_no_gateway, info.wifiIp.orEmpty())
                            },
                            style = MaterialTheme.typography.bodySmall
                        )
                    } else {
                        Text(
                            stringResource(R.string.devices_vpn_no_wifi),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            },
            confirmButton = {
                // 三个选项纵向排列，避免英文长文案横排溢出或对齐错乱
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = {
                        vm.dismissVpnNotice()
                        vm.scanLan()
                    }) { Text(stringResource(R.string.devices_recheck_scan)) }
                    if (info.canBypass) {
                        TextButton(onClick = {
                            vm.dismissVpnNotice()
                            vm.scanLan(bypassVpn = true)
                        }) { Text(stringResource(R.string.devices_scan_anyway_bypass)) }
                    }
                    TextButton(onClick = { vm.dismissVpnNotice() }) { Text(stringResource(R.string.common_cancel)) }
                }
            }
        )
    }

    // 目标设备（热点主机）IP 查找引导对话框
    if (showIpGuide) {
        AlertDialog(
            onDismissRequest = { showIpGuide = false },
            icon = { Icon(Icons.Default.Wifi, null) },
            title = { Text(stringResource(R.string.devices_ip_guide_title)) },
            text = {
                Column(
                    Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(stringResource(R.string.devices_ip_guide_step1_title), fontWeight = FontWeight.Medium)
                    Text(
                        stringResource(R.string.devices_ip_guide_step1_body),
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(stringResource(R.string.devices_ip_guide_step2_title), fontWeight = FontWeight.Medium)
                    Text(
                        stringResource(R.string.devices_ip_guide_step2_body),
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(stringResource(R.string.devices_ip_guide_step3_title), fontWeight = FontWeight.Medium)
                    Text(
                        stringResource(R.string.devices_ip_guide_step3_body),
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(stringResource(R.string.devices_ip_guide_step4_title), fontWeight = FontWeight.Medium)
                    Text(
                        stringResource(R.string.devices_ip_guide_step4_body),
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        stringResource(R.string.devices_ip_guide_adb_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = { TextButton(onClick = { showIpGuide = false }) { Text(stringResource(R.string.common_got_it)) } }
        )
    }
}

@Composable
fun OutlineButton(onClick: () -> Unit, modifier: Modifier = Modifier, text: () -> String) {
    OutlinedButton(onClick = onClick, modifier = modifier.height(46.dp), shape = RoundedCornerShape(23.dp)) {
        Text(text())
    }
}
