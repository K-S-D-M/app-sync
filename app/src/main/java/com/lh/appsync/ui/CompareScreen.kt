@file:OptIn(ExperimentalMaterial3Api::class)

package com.lh.appsync.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lh.appsync.R
import com.lh.appsync.data.DeviceCompare
import com.lh.appsync.data.TargetDevice
import kotlinx.coroutines.launch

/** 对比页：本设备与某一台目标设备的对比 */
@Composable
fun CompareScreen(vm: SyncViewModel, device: TargetDevice, onBack: () -> Unit) {
    val items by vm.compareItems.collectAsState()
    val selected by vm.compareSelected.collectAsState()
    val comparing by vm.comparing.collectAsState()
    val hint by vm.compareHint.collectAsState()
    val busy by vm.busy.collectAsState()
    val stopping by vm.stopping.collectAsState()
    val progress by vm.progress.collectAsState()
    val ignoredApps by vm.ignoredApps.collectAsState()

    // 列表滚动状态：批量勾选后将列表滚动至顶部，使已勾选项立即显示在顶部
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    // 搜索关键字：按应用名称或包名过滤对比列表（使用 rememberSaveable 保存，旋转屏幕时不丢失）
    var query by rememberSaveable { mutableStateOf("") }
    // 去除首尾空格后的关键字；为空时表示不过滤
    val keyword = query.trim()
    // 搜索结果列表：顶部汇总仍显示全部统计，筛选标签与下方列表仅作用于命中项
    val filtered = remember(items, keyword) {
        if (keyword.isEmpty()) {
            items
        } else {
            items.filter {
                it.label.contains(keyword, ignoreCase = true) || it.packageName.contains(keyword, ignoreCase = true)
            }
        }
    }

    /** 批量勾选某几类差异（仅勾选当前搜索结果中的命中项，避免选中不可见的应用），随后将列表滚动至顶部（已勾选项将排列在最前方，见 displayed） */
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

    // 系统返回键：返回主界面，而非直接退出应用
    BackHandler(enabled = true) { onBack() }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize()) {
            // 与首页使用相同的居中顶栏与背景色，避免对比页呈现为另一应用的界面
            CenterAlignedTopAppBar(
                title = { Text(stringResource(R.string.compare_title, device.name), fontWeight = FontWeight.SemiBold) },
                colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    scrolledContainerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onBackground,
                    navigationIconContentColor = MaterialTheme.colorScheme.onSurfaceVariant
                ),
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, stringResource(R.string.common_back)) }
                }
            )

            if (comparing) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text(stringResource(R.string.compare_reading_peer)) }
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
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.compare_syncable_summary, pushable.size + pullable.size, pushable.size, pullable.size), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
                    Text(
                        stringResource(R.string.compare_diff_summary, items.count { it.kind == DeviceCompare.DiffKind.LOCAL_NEWER }, items.count { it.kind == DeviceCompare.DiffKind.ONLY_LOCAL }, items.count { it.kind == DeviceCompare.DiffKind.REMOTE_NEWER }, items.count { it.kind == DeviceCompare.DiffKind.ONLY_REMOTE }),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // 对比页搜索框：按应用名称或包名筛选，应用数量较多时无需逐个查找
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
                placeholder = { Text(stringResource(R.string.compare_search_placeholder), style = MaterialTheme.typography.bodyMedium) },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) { Icon(Icons.Default.Close, stringResource(R.string.compare_cd_clear_search)) }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(24.dp),
                textStyle = MaterialTheme.typography.bodyMedium
            )
            if (keyword.isNotEmpty()) {
                Text(
                    stringResource(R.string.compare_search_result_count, filtered.size, items.size),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp)
                )
            }

            // 筛选标签上的数量基于搜索结果（未搜索时等于全部数量），显示范围与可选范围一致
            val nNewer = filtered.count { it.kind == DeviceCompare.DiffKind.LOCAL_NEWER && it.packageName !in ignoredApps }
            val nOnlyLocal = filtered.count { it.kind == DeviceCompare.DiffKind.ONLY_LOCAL && it.packageName !in ignoredApps }
            val nRemoteNewer = filtered.count { it.kind == DeviceCompare.DiffKind.REMOTE_NEWER && it.packageName !in ignoredApps }
            val nOnlyRemote = filtered.count { it.kind == DeviceCompare.DiffKind.ONLY_REMOTE && it.packageName !in ignoredApps }
            val nSyncable = filtered.count { it.kind != DeviceCompare.DiffKind.SAME && it.packageName !in ignoredApps }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                AssistChip(
                    onClick = { selectByChip(setOf(DeviceCompare.DiffKind.LOCAL_NEWER, DeviceCompare.DiffKind.ONLY_LOCAL, DeviceCompare.DiffKind.REMOTE_NEWER, DeviceCompare.DiffKind.ONLY_REMOTE)) },
                    label = { Text(stringResource(R.string.compare_chip_select_all_syncable, nSyncable)) },
                    leadingIcon = { Icon(Icons.Default.DoneAll, null, Modifier.size(16.dp)) }
                )
                AssistChip(
                    onClick = { selectByChip(setOf(DeviceCompare.DiffKind.LOCAL_NEWER)) },
                    label = { Text(stringResource(R.string.compare_chip_local_newer, nNewer)) },
                    leadingIcon = { Icon(Icons.Default.ArrowUpward, null, Modifier.size(16.dp)) }
                )
                AssistChip(
                    onClick = { selectByChip(setOf(DeviceCompare.DiffKind.ONLY_LOCAL)) },
                    label = { Text(stringResource(R.string.compare_chip_only_local, nOnlyLocal)) },
                    leadingIcon = { Icon(Icons.Default.AddCircleOutline, null, Modifier.size(16.dp)) }
                )
                AssistChip(
                    onClick = { selectByChip(setOf(DeviceCompare.DiffKind.REMOTE_NEWER)) },
                    label = { Text(stringResource(R.string.compare_chip_remote_newer_pull, nRemoteNewer)) },
                    leadingIcon = { Icon(Icons.Default.ArrowDownward, null, Modifier.size(16.dp)) }
                )
                AssistChip(
                    onClick = { selectByChip(setOf(DeviceCompare.DiffKind.ONLY_REMOTE)) },
                    label = { Text(stringResource(R.string.compare_chip_only_remote, nOnlyRemote)) },
                    leadingIcon = { Icon(Icons.Default.AddCircleOutline, null, Modifier.size(16.dp)) }
                )
                TextButton(onClick = {
                    vm.clearCompareSelection()
                    scope.launch { listState.scrollToItem(0) }
                }) { Text(stringResource(R.string.common_clear)) }
            }
            if (selected.isNotEmpty()) {
                // 搜索时部分已勾选项可能被过滤，此处区分“总勾选数”与“当前结果中可见的勾选数”
                val shownSelected = if (keyword.isEmpty()) selected.size else selected.count { p -> filtered.any { it.packageName == p } }
                Text(
                    if (keyword.isEmpty()) {
                        stringResource(R.string.compare_selected_moved_top, selected.size)
                    } else {
                        stringResource(R.string.compare_selected_in_results, selected.size, shownSelected)
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp)
                )
            }

            if (progress != null) {
                val p = progress!!
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp))
                Text(
                    "${p.currentApp} → ${p.currentDevice}",
                    Modifier.padding(horizontal = 16.dp),
                    style = MaterialTheme.typography.bodySmall
                )
            }

            // 在搜索结果内将已勾选项排列至最前方（组内保持原有顺序），并配合 animateItem 实现平滑移动
            val displayed = remember(filtered, selected) {
                val (picked, rest) = filtered.partition { it.packageName in selected }
                picked + rest
            }
            // 关键字变化后滚动至顶部，避免停留在旧列表的底部位置
            LaunchedEffect(keyword) { listState.scrollToItem(0) }

            LazyColumn(state = listState, modifier = Modifier.weight(1f).fillMaxWidth()) {
                // 搜索无结果或列表为空时显示提示，而非呈现空白页面
                if (displayed.isEmpty()) {
                    item(key = "__empty__") {
                        Box(Modifier.fillMaxWidth().padding(top = 48.dp), contentAlignment = Alignment.Center) {
                            Text(
                                if (keyword.isNotEmpty()) stringResource(R.string.compare_no_match, keyword) else stringResource(R.string.compare_no_apps),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                items(displayed, key = { it.packageName }) { it ->
                    val checked = it.packageName in selected
                    val ignored = it.packageName in ignoredApps
                    val canSync = !ignored &&
                        (
                            it.kind == DeviceCompare.DiffKind.LOCAL_NEWER ||
                                it.kind == DeviceCompare.DiffKind.ONLY_LOCAL ||
                                it.kind == DeviceCompare.DiffKind.REMOTE_NEWER ||
                                it.kind == DeviceCompare.DiffKind.ONLY_REMOTE
                            )
                    Box(Modifier.animateItem()) {
                        CompareRow(it, checked, canSync, ignored) { if (canSync) vm.toggleCompare(it.packageName) }
                    }
                }
                item { Spacer(Modifier.height(80.dp)) }
            }

            Surface(color = MaterialTheme.colorScheme.surfaceContainer, tonalElevation = 0.dp) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        onClick = { vm.syncFromCompare() },
                        enabled = !busy && selected.isNotEmpty(),
                        modifier = Modifier.weight(1f).height(48.dp),
                        shape = RoundedCornerShape(24.dp)
                    ) {
                        val pushLabel = pluralStringResource(R.plurals.compare_push_count, pushSelected, pushSelected)
                        val pullLabel = pluralStringResource(R.plurals.compare_pull_count, pullSelected, pullSelected)
                        val syncLabel = stringResource(R.string.compare_sync)
                        val label = buildString {
                            if (pushSelected > 0) append(pushLabel)
                            if (pushSelected > 0 && pullSelected > 0) append(" + ")
                            if (pullSelected > 0) append(pullLabel)
                            if (pushSelected == 0 && pullSelected == 0) append(syncLabel)
                        }
                        Text(if (busy) (if (stopping) stringResource(R.string.apps_stopping) else stringResource(R.string.apps_syncing)) else label)
                    }
                    if (busy) {
                        OutlinedButton(
                            onClick = { vm.stopSync() },
                            enabled = !stopping,
                            modifier = Modifier.height(48.dp),
                            shape = RoundedCornerShape(24.dp),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                        ) { Text(if (stopping) stringResource(R.string.apps_stopping) else stringResource(R.string.apps_stop)) }
                    }
                }
            }
        }
    }
}

@Composable
fun CompareRow(item: DeviceCompare.CompareItem, checked: Boolean, canSync: Boolean, ignored: Boolean = false, onToggle: () -> Unit) {
    val (icon, tint, color) = when (item.kind) {
        DeviceCompare.DiffKind.LOCAL_NEWER -> Triple(Icons.Default.ArrowUpward, MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.primary)
        DeviceCompare.DiffKind.ONLY_LOCAL -> Triple(Icons.Default.AddCircleOutline, MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.primary)
        DeviceCompare.DiffKind.REMOTE_NEWER -> Triple(Icons.Default.ArrowDownward, MaterialTheme.colorScheme.tertiary, MaterialTheme.colorScheme.tertiary)
        DeviceCompare.DiffKind.ONLY_REMOTE -> Triple(Icons.Default.AddCircleOutline, MaterialTheme.colorScheme.tertiary, MaterialTheme.colorScheme.tertiary)
        DeviceCompare.DiffKind.SAME -> Triple(Icons.Default.Check, MaterialTheme.colorScheme.outline, MaterialTheme.colorScheme.outline)
    }
    Row(
        Modifier.fillMaxWidth().clickable(enabled = canSync, onClick = onToggle)
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .alpha(if (ignored) 0.45f else 1f),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AppIcon(item.icon, size = 40)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                item.label,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (ignored) {
                Text(
                    stringResource(R.string.apps_ignored_badge),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                when (item.kind) {
                    DeviceCompare.DiffKind.LOCAL_NEWER -> stringResource(R.string.compare_row_local_newer, item.localVersionName, item.localVersionCode, item.remoteVersionCode)
                    DeviceCompare.DiffKind.REMOTE_NEWER -> stringResource(R.string.compare_row_remote_newer, item.remoteVersionCode, item.localVersionName, item.localVersionCode)
                    DeviceCompare.DiffKind.ONLY_LOCAL -> stringResource(R.string.compare_row_only_local, item.localVersionName)
                    DeviceCompare.DiffKind.ONLY_REMOTE -> stringResource(R.string.compare_row_only_remote, item.remoteVersionCode)
                    else -> stringResource(R.string.compare_row_same, item.localVersionName)
                },
                style = MaterialTheme.typography.bodySmall,
                color = color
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

/** 连接失败引导：说明无法连接的原因及处理方法 */
@Composable
fun ConnectGuideDialog(guide: SyncViewModel.ConnectGuide, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Default.HelpOutline, null) },
        title = { Text(stringResource(R.string.compare_guide_title, guide.host, guide.port)) },
        text = {
            Column(
                Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(stringResource(R.string.compare_guide_reason, guide.reason), style = MaterialTheme.typography.bodySmall)
                Text(stringResource(R.string.compare_guide_common_title), style = MaterialTheme.typography.labelLarge)
                Text(stringResource(R.string.compare_guide_step1), style = MaterialTheme.typography.bodySmall)
                Text("adb tcpip 5555", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
                Text(stringResource(R.string.compare_guide_step2), style = MaterialTheme.typography.bodySmall)
                Text(stringResource(R.string.compare_guide_step3), style = MaterialTheme.typography.bodySmall)
                Text(stringResource(R.string.compare_guide_step4), style = MaterialTheme.typography.bodySmall)
                Text(stringResource(R.string.compare_guide_step5), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_got_it)) } }
    )
}
