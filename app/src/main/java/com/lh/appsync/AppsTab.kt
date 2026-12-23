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
fun PendingInboxCard(vm: SyncViewModel) {
    val pending by vm.pending.collectAsState()
    val checking by vm.pendingChecking.collectAsState()
    val excluded by vm.pendingExcluded.collectAsState()
    val busy by vm.busy.collectAsState()
    val devices by vm.devices.collectAsState()
    if (devices.none { it.enabled }) return
    Card(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (pending.isEmpty()) "待同步收件箱" else "待同步 ${pending.size} 个应用",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { vm.refreshPending() }, enabled = !checking && !busy) {
                    Text(if (checking) "检查中…" else "检查待同步")
                }
                if (pending.isNotEmpty()) {
                    Button(onClick = { vm.syncPending() }, enabled = !busy) { Text("一键同步") }
                }
            }
            if (pending.isEmpty() && !checking) {
                Text(
                    "点「检查待同步」对比已启用设备，只列本机更新/对方没有的应用",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            pending.take(8).forEach { item ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    AppIcon(item.app.icon, size = 36)
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(item.app.label, style = MaterialTheme.typography.bodySmall, maxLines = 1,
                            overflow = TextOverflow.Ellipsis)
                        Text(
                            item.targets.joinToString("、") { it.device.name } +
                                " · ${ByteProgress.formatBytes(item.app.totalBytes)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    TextButton(onClick = { vm.excludePending(item.app.packageName) }) { Text("排除") }
                }
            }
            if (pending.size > 8) {
                Text("…还有 ${pending.size - 8} 个", style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (excluded.isNotEmpty()) {
                TextButton(onClick = { vm.clearPendingExcluded() }) {
                    Text("已排除 ${excluded.size} 个，点此清空排除名单")
                }
            }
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

        PendingInboxCard(vm)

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
                    val bytes = p.bytes
                    if (bytes != null && bytes.totalBytes > 0) {
                        LinearProgressIndicator(
                            progress = { bytes.percent / 100f },
                            modifier = Modifier.fillMaxWidth(),
                            color = MaterialTheme.colorScheme.primary,
                        )
                    } else {
                        LinearProgressIndicator(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.primary)
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        if (stopping) "正在停止：正在中断当前传输…"
                        else p.transferLabel.ifBlank { "${p.currentApp} → ${p.currentDevice}" },
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (bytes != null) {
                        Text(
                            bytes.describe(),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Text(
                        "应用 ${p.appIndex + 1}/${p.appTotal} · 设备 ${p.deviceTotal} 台（并发 2 路）",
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

