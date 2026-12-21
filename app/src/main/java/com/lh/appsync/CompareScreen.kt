@file:OptIn(ExperimentalMaterial3Api::class)

package com.lh.appsync

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

/** 对比页：本机 vs 某台目标设备 */
@Composable
fun CompareScreen(vm: SyncViewModel, device: TargetDevice, onBack: () -> Unit) {
    val items by vm.compareItems.collectAsState()
    val selected by vm.compareSelected.collectAsState()
    val comparing by vm.comparing.collectAsState()
    val hint by vm.compareHint.collectAsState()
    val busy by vm.busy.collectAsState()
    val stopping by vm.stopping.collectAsState()
    val progress by vm.progress.collectAsState()

    // 列表滚动状态：一键勾选后把列表滚回顶部，让“被拉到顶部的已勾选项”立刻出现在眼前
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    // 搜索关键字：按应用名或包名过滤对比列表（用 rememberSaveable 保存，旋转屏幕不丢）
    var query by rememberSaveable { mutableStateOf("") }
    // 去掉首尾空格后的关键字；为空表示不过滤
    val keyword = query.trim()
    // 搜索命中的列表：顶部汇总仍显示全量统计，芯片和下方列表只作用于命中项
    val filtered = remember(items, keyword) {
        if (keyword.isEmpty()) items
        else items.filter {
            it.label.contains(keyword, ignoreCase = true) || it.packageName.contains(keyword, ignoreCase = true)
        }
    }

    /** 一键勾选某几类差异（只勾当前搜索结果里命中的项，避免选中看不见的应用），然后把列表滚到顶部（勾选项会被排到最前面，见 displayed） */
    val selectByChip: (Set<DeviceCompare.DiffKind>) -> Unit = { kinds ->
        vm.selectCompareByKinds(filtered, kinds)
        scope.launch { listState.scrollToItem(0) }
    }

    val pushable = remember(items) {
        items.filter { it.kind == DeviceCompare.DiffKind.LOCAL_NEWER || it.kind == DeviceCompare.DiffKind.ONLY_LOCAL }
    }
    val pullable = remember(items) {
        items.filter { it.kind == DeviceCompare.DiffKind.REMOTE_NEWER || it.kind == DeviceCompare.DiffKind.ONLY_REMOTE }
    }
    val pushSelected = remember(selected, items) {
        selected.count { p -> items.any { it.packageName == p && (it.kind == DeviceCompare.DiffKind.LOCAL_NEWER || it.kind == DeviceCompare.DiffKind.ONLY_LOCAL) } }
    }
    val pullSelected = remember(selected, items) {
        selected.count { p -> items.any { it.packageName == p && (it.kind == DeviceCompare.DiffKind.REMOTE_NEWER || it.kind == DeviceCompare.DiffKind.ONLY_REMOTE) } }
    }

    // 系统返回键：回到主界面，而不是直接退出 App
    BackHandler(enabled = true) { onBack() }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
    Column(Modifier.fillMaxSize()) {
        // 与首页使用同一种居中顶栏 + 同背景色，避免“对比页像另一个 App”
        CenterAlignedTopAppBar(
            title = { Text("对比 ${device.name}", fontWeight = FontWeight.SemiBold) },
            colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                containerColor = MaterialTheme.colorScheme.background,
                scrolledContainerColor = MaterialTheme.colorScheme.background,
                titleContentColor = MaterialTheme.colorScheme.onBackground,
                navigationIconContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            ),
            navigationIcon = {
                IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "返回") }
            },
        )

        if (comparing) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("正在读取对方应用列表…") }
            return@Column
        }

        if (hint != null && items.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(hint ?: "", color = MaterialTheme.colorScheme.error)
            }
            return@Column
        }

        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("可同步 ${pushable.size + pullable.size} 项（推送 ${pushable.size} · 拉回 ${pullable.size}）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
                Text(
                    "本机更新 ${items.count { it.kind == DeviceCompare.DiffKind.LOCAL_NEWER }} · " +
                        "仅本机 ${items.count { it.kind == DeviceCompare.DiffKind.ONLY_LOCAL }} · " +
                        "对方更新 ${items.count { it.kind == DeviceCompare.DiffKind.REMOTE_NEWER }} · " +
                        "仅对方 ${items.count { it.kind == DeviceCompare.DiffKind.ONLY_REMOTE }}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // 对比页搜索框：按应用名/包名筛选，应用多的时候不用再逐个翻找
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
            placeholder = { Text("搜索应用名或包名", style = MaterialTheme.typography.bodyMedium) },
            leadingIcon = { Icon(Icons.Default.Search, null) },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = { query = "" }) { Icon(Icons.Default.Close, "清空搜索") }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(24.dp),
            textStyle = MaterialTheme.typography.bodyMedium,
        )
        if (keyword.isNotEmpty()) {
            Text(
                "搜索到 ${filtered.size} 项（共 ${items.size} 项）；下方芯片只勾选搜索结果",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
            )
        }

        // 芯片上的数量基于搜索结果（没搜索时等于全量），所见即所选
        val nNewer = filtered.count { it.kind == DeviceCompare.DiffKind.LOCAL_NEWER }
        val nOnlyLocal = filtered.count { it.kind == DeviceCompare.DiffKind.ONLY_LOCAL }
        val nRemoteNewer = filtered.count { it.kind == DeviceCompare.DiffKind.REMOTE_NEWER }
        val nOnlyRemote = filtered.count { it.kind == DeviceCompare.DiffKind.ONLY_REMOTE }
        val nSyncable = filtered.count { it.kind != DeviceCompare.DiffKind.SAME }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp)
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AssistChip(
                onClick = { selectByChip(setOf(DeviceCompare.DiffKind.LOCAL_NEWER, DeviceCompare.DiffKind.ONLY_LOCAL, DeviceCompare.DiffKind.REMOTE_NEWER, DeviceCompare.DiffKind.ONLY_REMOTE)) },
                label = { Text("一键全选可同步 $nSyncable") },
                leadingIcon = { Icon(Icons.Default.DoneAll, null, Modifier.size(16.dp)) },
            )
            AssistChip(
                onClick = { selectByChip(setOf(DeviceCompare.DiffKind.LOCAL_NEWER)) },
                label = { Text("同应用更新 $nNewer") },
                leadingIcon = { Icon(Icons.Default.ArrowUpward, null, Modifier.size(16.dp)) },
            )
            AssistChip(
                onClick = { selectByChip(setOf(DeviceCompare.DiffKind.ONLY_LOCAL)) },
                label = { Text("仅本机独有 $nOnlyLocal") },
                leadingIcon = { Icon(Icons.Default.AddCircleOutline, null, Modifier.size(16.dp)) },
            )
            AssistChip(
                onClick = { selectByChip(setOf(DeviceCompare.DiffKind.REMOTE_NEWER)) },
                label = { Text("对方更新 拉回 $nRemoteNewer") },
                leadingIcon = { Icon(Icons.Default.ArrowDownward, null, Modifier.size(16.dp)) },
            )
            AssistChip(
                onClick = { selectByChip(setOf(DeviceCompare.DiffKind.ONLY_REMOTE)) },
                label = { Text("仅对方独有 $nOnlyRemote") },
                leadingIcon = { Icon(Icons.Default.AddCircleOutline, null, Modifier.size(16.dp)) },
            )
            TextButton(onClick = { vm.clearCompareSelection(); scope.launch { listState.scrollToItem(0) } }) { Text("清空") }
        }
        if (selected.isNotEmpty()) {
            // 搜索时部分已勾选项可能被过滤掉，这里区分“总勾选数”和“当前结果里可见的勾选数”
            val shownSelected = if (keyword.isEmpty()) selected.size else selected.count { p -> filtered.any { it.packageName == p } }
            Text(
                if (keyword.isEmpty()) "已勾选 ${selected.size} 项已自动排到列表顶部"
                else "已勾选 ${selected.size} 项，其中 $shownSelected 项在当前搜索结果中并排到顶部",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
            )
        }

        if (progress != null) {
            val p = progress!!
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp))
            Text(
                "${p.currentApp} → ${p.currentDevice}",
                Modifier.padding(horizontal = 16.dp),
                style = MaterialTheme.typography.bodySmall,
            )
        }

        // 在搜索结果内把已勾选的项排到最前面（组内保持原有顺序），配合 animateItem 平滑移动
        val displayed = remember(filtered, selected) {
            val (picked, rest) = filtered.partition { it.packageName in selected }
            picked + rest
        }
        // 关键字变化后滚回顶部，避免停留在旧列表的底部位置
        LaunchedEffect(keyword) { listState.scrollToItem(0) }

        LazyColumn(state = listState, modifier = Modifier.weight(1f).fillMaxWidth()) {
            // 搜索无结果或列表为空时给出提示，而不是一片空白
            if (displayed.isEmpty()) {
                item(key = "__empty__") {
                    Box(Modifier.fillMaxWidth().padding(top = 48.dp), contentAlignment = Alignment.Center) {
                        Text(
                            if (keyword.isNotEmpty()) "没有匹配“$keyword”的应用" else "没有可显示的应用",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            items(displayed, key = { it.packageName }) { it ->
                val checked = it.packageName in selected
                val canSync = it.kind == DeviceCompare.DiffKind.LOCAL_NEWER || it.kind == DeviceCompare.DiffKind.ONLY_LOCAL ||
                    it.kind == DeviceCompare.DiffKind.REMOTE_NEWER || it.kind == DeviceCompare.DiffKind.ONLY_REMOTE
                Box(Modifier.animateItem()) {
                    CompareRow(it, checked, canSync) { if (canSync) vm.toggleCompare(it.packageName) }
                }
            }
            item { Spacer(Modifier.height(80.dp)) }
        }

        Surface(color = MaterialTheme.colorScheme.surfaceContainer, tonalElevation = 0.dp) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = { vm.syncFromCompare() },
                    enabled = !busy && selected.isNotEmpty(),
                    modifier = Modifier.weight(1f).height(48.dp),
                    shape = RoundedCornerShape(24.dp),
                ) {
                    val label = buildString {
                        if (pushSelected > 0) append("推送 $pushSelected 项")
                        if (pushSelected > 0 && pullSelected > 0) append(" + ")
                        if (pullSelected > 0) append("拉回 $pullSelected 项")
                        if (pushSelected == 0 && pullSelected == 0) append("同步")
                    }
                    Text(if (busy) (if (stopping) "正在停止…" else "同步中…") else label)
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
}

@Composable
fun CompareRow(item: DeviceCompare.CompareItem, checked: Boolean, canSync: Boolean, onToggle: () -> Unit) {
    val (icon, tint, color) = when (item.kind) {
        DeviceCompare.DiffKind.LOCAL_NEWER -> Triple(Icons.Default.ArrowUpward, MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.primary)
        DeviceCompare.DiffKind.ONLY_LOCAL -> Triple(Icons.Default.AddCircleOutline, MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.primary)
        DeviceCompare.DiffKind.REMOTE_NEWER -> Triple(Icons.Default.ArrowDownward, MaterialTheme.colorScheme.tertiary, MaterialTheme.colorScheme.tertiary)
        DeviceCompare.DiffKind.ONLY_REMOTE -> Triple(Icons.Default.AddCircleOutline, MaterialTheme.colorScheme.tertiary, MaterialTheme.colorScheme.tertiary)
        DeviceCompare.DiffKind.SAME -> Triple(Icons.Default.Check, MaterialTheme.colorScheme.outline, MaterialTheme.colorScheme.outline)
    }
    Row(
        Modifier.fillMaxWidth().clickable(enabled = canSync, onClick = onToggle)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppIcon(item.icon, size = 40)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                item.label,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                when (item.kind) {
                    DeviceCompare.DiffKind.LOCAL_NEWER -> "本机 ${item.localVersionName} (${item.localVersionCode}) · 对方 ${item.remoteVersionCode}"
                    DeviceCompare.DiffKind.REMOTE_NEWER -> "对方版本 ${item.remoteVersionCode} 更高 · 本机 ${item.localVersionName} (${item.localVersionCode}) · 勾选可拉回本机"
                    DeviceCompare.DiffKind.ONLY_LOCAL -> "本机 ${item.localVersionName} · 对方未安装"
                    DeviceCompare.DiffKind.ONLY_REMOTE -> "仅对方已有（版本 ${item.remoteVersionCode}）· 勾选可拉回本机"
                    else -> "版本相同 ${item.localVersionName}"
                },
                style = MaterialTheme.typography.bodySmall,
                color = color,
            )
        }
        if (canSync) {
            Icon(icon, null, tint = tint, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(4.dp))
            Checkbox(checked = checked, onCheckedChange = { onToggle() })
        } else {
            Icon(icon, null, tint = tint, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(14.dp))
        }
    }
}

/** 连接失败引导（P1）：告诉用户为什么连不上 + 怎么办 */
@Composable
fun ConnectGuideDialog(guide: SyncViewModel.ConnectGuide, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Default.HelpOutline, null) },
        title = { Text("连不上 ${guide.host}:${guide.port}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("原因：${guide.reason}", style = MaterialTheme.typography.bodySmall)
                Text("常见原因和解决办法：", style = MaterialTheme.typography.labelLarge)
                Text("1. 对方手机重启过 → adbd 不再监听端口。需在电脑上重新执行：", style = MaterialTheme.typography.bodySmall)
                Text("adb tcpip 5555", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
                Text("2. 对方型号是 Android 10（如 SP300）→ 没有无线调试配对，只能按上面那条走。", style = MaterialTheme.typography.bodySmall)
                Text("3. 对方开了开发者选项里的「无线调试」→ 如果它显示的不是 5555，把你看到的端口填进来。", style = MaterialTheme.typography.bodySmall)
                Text("4. 双方的 WiFi 不在同一个网段 → 确认两台手机连的是同一个热点/WiFi。", style = MaterialTheme.typography.bodySmall)
                Text("5. 手机上弹出「允许 USB 调试吗？」→ 点允许，再重试。", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("知道了") } },
    )
}
