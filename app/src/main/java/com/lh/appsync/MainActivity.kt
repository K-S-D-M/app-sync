@file:OptIn(ExperimentalMaterial3Api::class)

package com.lh.appsync

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = Color(0xFF2E6BE6))) {
                AppRoot()
            }
        }
    }
}

@Composable
fun AppRoot(vm: SyncViewModel = viewModel()) {
    val snackbar = remember { SnackbarHostState() }
    val toast by vm.toast.collectAsState()
    var tab by remember { mutableStateOf(0) }

    LaunchedEffect(toast) {
        toast?.let { snackbar.showSnackbar(it); vm.consumeToast() }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = { TopAppBar(title = { Text("应用同步") }) },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            TabRow(selectedTabIndex = tab) {
                Tab(tab == 0, { tab = 0 }, text = { Text("应用") })
                Tab(tab == 1, { tab = 1 }, text = { Text("设备") })
                Tab(tab == 2, { tab = 2 }, text = { Text("历史") })
            }
            when (tab) {
                0 -> AppsTab(vm)
                1 -> DevicesTab(vm)
                2 -> HistoryTab(vm)
            }
        }
    }
}

@Composable
fun AppsTab(vm: SyncViewModel) {
    val apps by vm.apps.collectAsState()
    val selected by vm.selected.collectAsState()
    val busy by vm.busy.collectAsState()
    val progress by vm.progress.collectAsState()
    var query by remember { mutableStateOf("") }

    Column(Modifier.fillMaxSize()) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            label = { Text("搜索应用") },
            leadingIcon = { Icon(Icons.Default.Search, null) },
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            singleLine = true,
        )

        val filtered = apps.filter {
            query.isBlank() || it.label.contains(query, true) || it.packageName.contains(query, true)
        }

        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("${selected.size} 已选", Modifier.weight(1f), fontWeight = FontWeight.Medium)
            TextButton(onClick = { vm.selectAll(filtered) }) { Text("全选") }
            TextButton(onClick = { vm.clearSelection() }) { Text("清空") }
            TextButton(onClick = { vm.refreshApps() }) { Text("刷新") }
        }

        if (progress != null) {
            val p = progress!!
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(12.dp))
            Text(
                "${p.currentApp} → ${p.currentDevice}  (${p.appIndex + 1}/${p.appTotal})",
                Modifier.padding(horizontal = 12.dp), fontSize = 12.sp,
            )
        }

        LazyColumn(Modifier.weight(1f)) {
            items(filtered, key = { it.packageName }) { app ->
                val checked = app.packageName in selected
                ListItem(
                    headlineContent = { Text(app.label, fontWeight = FontWeight.Medium) },
                    supportingContent = { Text("${app.versionName} (${app.versionCode})  ${app.packageName}", fontSize = 11.sp) },
                    leadingContent = {
                        Checkbox(checked, { vm.toggleSelect(app.packageName) })
                    },
                    modifier = Modifier.clickable { vm.toggleSelect(app.packageName) },
                )
            }
        }

        Button(
            onClick = { vm.startSync() },
            enabled = !busy && selected.isNotEmpty(),
            modifier = Modifier.fillMaxWidth().padding(12.dp),
        ) { Text(if (busy) "同步中…" else "开始同步 (${selected.size})") }
    }
}

@Composable
fun DevicesTab(vm: SyncViewModel) {
    val devices by vm.devices.collectAsState()
    val busy by vm.busy.collectAsState()
    var showDialog by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var host by remember { mutableStateOf("") }
    var port by remember { mutableStateOf("5555") }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        devices.forEach { d ->
            ListItem(
                headlineContent = { Text(d.name, fontWeight = FontWeight.Medium) },
                supportingContent = {
                    Text(
                        if (d.model.isNotBlank()) "${d.model}  Android ${d.androidVersion}\n${d.host}:${d.port}"
                        else "${d.host}:${d.port}（未测试）",
                        fontSize = 12.sp,
                    )
                },
                trailingContent = {
                    Row {
                        TextButton(onClick = { vm.testDevice(d.id) }, enabled = !busy) { Text("测试") }
                        IconButton(onClick = { vm.removeDevice(d.id) }) { Icon(Icons.Default.Delete, "删除") }
                    }
                },
            )
            HorizontalDivider()
        }

        Button(
            onClick = { showDialog = true },
            modifier = Modifier.fillMaxWidth().padding(12.dp),
        ) { Text("添加设备") }
    }

    if (showDialog) {
        AlertDialog(
            onDismissRequest = { showDialog = false },
            title = { Text("添加目标设备") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(name, { name = it }, label = { Text("名称") }, singleLine = true)
                    OutlinedTextField(host, { host = it }, label = { Text("IP 地址") }, singleLine = true)
                    OutlinedTextField(port, { port = it }, label = { Text("端口") }, singleLine = true)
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
}

@Composable
fun HistoryTab(vm: SyncViewModel) {
    val history by vm.history.collectAsState()
    val fmt = remember { SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()) }

    if (history.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("暂无同步记录") }
        return
    }

    LazyColumn(Modifier.fillMaxSize()) {
        items(history, key = { it.id }) { r ->
            ListItem(
                headlineContent = { Text("${r.appLabel}  ${r.versionName}", fontWeight = FontWeight.Medium) },
                supportingContent = { Text("${r.deviceName} · ${fmt.format(Date(r.timestamp))}\n${r.message}", fontSize = 12.sp) },
                leadingContent = {
                    Icon(
                        if (r.success) Icons.Default.CheckCircle else Icons.Default.Error,
                        null,
                        tint = if (r.success) Color(0xFF2E7D32) else Color(0xFFC62828),
                    )
                },
            )
            HorizontalDivider()
        }
    }
}
