@file:OptIn(ExperimentalMaterial3Api::class)

package com.lh.appsync.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lh.appsync.R
import com.lh.appsync.data.AppEntry
import com.lh.appsync.sync.ByteProgress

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
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (pending.isEmpty()) stringResource(R.string.pending_inbox) else pluralStringResource(R.plurals.pending_count, pending.size, pending.size),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = { vm.refreshPending() }, enabled = !checking && !busy) {
                    Text(if (checking) stringResource(R.string.pending_checking) else stringResource(R.string.pending_check_pending))
                }
                if (pending.isNotEmpty()) {
                    Button(onClick = { vm.syncPending() }, enabled = !busy) { Text(stringResource(R.string.apps_sync_all_pending)) }
                }
            }
            if (pending.isEmpty() && !checking) {
                Text(
                    stringResource(R.string.pending_empty_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            pending.take(5).forEach { item ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    AppIcon(item.app.icon, size = 36)
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            item.app.label,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            item.targets.joinToString("、") { it.device.name } +
                                " · ${ByteProgress.formatBytes(item.app.totalBytes)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    TextButton(onClick = { vm.excludePending(item.app.packageName) }) { Text(stringResource(R.string.pending_exclude)) }
                }
            }
            if (pending.size > 5) {
                Text(
                    pluralStringResource(R.plurals.pending_more, pending.size - 5, pending.size - 5),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (excluded.isNotEmpty()) {
                TextButton(onClick = { vm.clearPendingExcluded() }) {
                    Text(stringResource(R.string.pending_excluded_clear, excluded.size))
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

    // 列表向上滑动时收起顶部控件，以扩大可视区域；向下滑动或返回顶部时展开
    val listState = rememberLazyListState()
    var headerExpanded by rememberSaveable { mutableStateOf(true) }
    val atTop by remember {
        derivedStateOf {
            listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0
        }
    }
    LaunchedEffect(atTop) { if (atTop) headerExpanded = true }
    val headerScrollConnection = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                when {
                    available.y < -12f -> headerExpanded = false
                    available.y > 12f -> headerExpanded = true
                }
                return Offset.Zero
            }
        }
    }

    val filtered = remember(apps, query) {
        apps.filter {
            query.isBlank() || it.label.contains(query, true) || it.packageName.contains(query, true)
        }
    }

    Column(Modifier.fillMaxSize().nestedScroll(headerScrollConnection)) {
        AnimatedVisibility(
            visible = headerExpanded,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut()
        ) {
            Column {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text(stringResource(R.string.apps_search_placeholder)) },
                    leadingIcon = { Icon(Icons.Default.Search, null) },
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconButton(onClick = { query = "" }) { Icon(Icons.Default.Clear, stringResource(R.string.common_clear)) }
                        }
                    },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).height(50.dp),
                    singleLine = true,
                    shape = RoundedCornerShape(28.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant
                    )
                )

                val filter by vm.filter.collectAsState()
                val scanning by vm.scanning.collectAsState()
                SingleChoiceSegmentedButtonRow(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(38.dp)
                ) {
                    val labels = listOf(stringResource(R.string.apps_filter_third_party) to AppFilter.THIRD_PARTY, stringResource(R.string.apps_filter_system) to AppFilter.SYSTEM, stringResource(R.string.common_all) to AppFilter.ALL)
                    labels.forEachIndexed { i, (label, f) ->
                        SegmentedButton(
                            selected = filter == f,
                            onClick = { vm.setFilter(f) },
                            shape = SegmentedButtonDefaults.itemShape(i, labels.size)
                        ) { Text(label) }
                    }
                }
                // 选择推送目标设备（未选择时为所有已启用设备）
                if (enabledDevices.isNotEmpty()) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp)
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(stringResource(R.string.apps_send_to), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        enabledDevices.forEach { d ->
                            FilterChip(
                                selected = d.id in selectedDeviceIds,
                                onClick = { vm.toggleDeviceSelected(d.id) },
                                label = { Text(d.name) }
                            )
                        }
                        if (selectedDeviceIds.isNotEmpty()) {
                            TextButton(onClick = { vm.clearDeviceSelection() }, contentPadding = PaddingValues(horizontal = 6.dp)) { Text(stringResource(R.string.common_all)) }
                        }
                    }
                }

                if (scanning) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))

                PendingInboxCard(vm)

                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(40.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        stringResource(R.string.apps_selected_count, selected.size, filtered.size),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = { vm.selectAll(filtered) }) { Text(stringResource(R.string.apps_select_all)) }
                    TextButton(onClick = { vm.clearSelection() }) { Text(stringResource(R.string.common_clear)) }
                    IconButton(onClick = { vm.refreshApps() }) { Icon(Icons.Default.Refresh, stringResource(R.string.apps_cd_refresh)) }
                }
            }
        }

        if (progress != null) {
            val p = progress!!
            Card(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)
            ) {
                Column(Modifier.padding(12.dp)) {
                    val bytes = p.bytes
                    if (bytes != null && bytes.totalBytes > 0) {
                        LinearProgressIndicator(
                            progress = { bytes.percent / 100f },
                            modifier = Modifier.fillMaxWidth(),
                            color = MaterialTheme.colorScheme.primary
                        )
                    } else {
                        LinearProgressIndicator(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.primary)
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        if (stopping) {
                            stringResource(R.string.apps_stopping_transfer)
                        } else {
                            p.transferLabel.ifBlank { "${p.currentApp} → ${p.currentDevice}" }
                        },
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (bytes != null) {
                        Text(
                            bytes.describe(),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Text(
                        stringResource(R.string.apps_progress_summary, p.appIndex + 1, p.appTotal, p.deviceTotal),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        LazyColumn(state = listState, modifier = Modifier.weight(1f).fillMaxWidth()) {
            items(filtered, key = { it.packageName }) { app ->
                val checked = app.packageName in selected
                val ignoredApps by vm.ignoredApps.collectAsState()
                AppRow(
                    app = app,
                    checked = checked,
                    ignored = app.packageName in ignoredApps,
                    onToggle = { vm.toggleSelect(app.packageName) },
                    onIgnore = { vm.ignoreApp(app.packageName) },
                    onRestore = { vm.unignoreApp(app.packageName) }
                )
            }
            item { Spacer(Modifier.height(8.dp)) }
        }

        Surface(
            color = MaterialTheme.colorScheme.surfaceContainer,
            tonalElevation = 0.dp,
            shadowElevation = 0.dp
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = { vm.startSync() },
                    enabled = !busy && selected.isNotEmpty(),
                    modifier = Modifier.weight(1f).height(40.dp),
                    shape = RoundedCornerShape(24.dp)
                ) {
                    if (busy) {
                        CircularProgressIndicator(
                            Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                    val picked = selectedDeviceIds.size
                    Text(
                        if (busy && stopping) {
                            stringResource(R.string.apps_stopping)
                        } else if (busy) {
                            stringResource(R.string.apps_syncing)
                        } else if (picked == 0) {
                            stringResource(R.string.apps_start_sync_count, selected.size)
                        } else {
                            stringResource(R.string.apps_start_sync_devices, selected.size, picked)
                        }
                    )
                }
                if (busy) {
                    OutlinedButton(
                        onClick = { vm.stopSync() },
                        enabled = !stopping,
                        modifier = Modifier.height(40.dp),
                        shape = RoundedCornerShape(24.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                    ) { Text(if (stopping) stringResource(R.string.apps_stopping) else stringResource(R.string.apps_stop)) }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AppRow(
    app: AppEntry,
    checked: Boolean,
    ignored: Boolean = false,
    onToggle: () -> Unit,
    onIgnore: () -> Unit = {},
    onRestore: () -> Unit = {}
) {
    var menuOpen by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier.fillMaxWidth()
                .combinedClickable(onClick = { if (!ignored) onToggle() }, onLongClick = { menuOpen = true })
                .padding(horizontal = 16.dp, vertical = 4.dp)
                .alpha(if (ignored) 0.45f else 1f),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AppIcon(app.icon, size = 36)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        app.label,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (ignored) {
                        Spacer(Modifier.width(6.dp))
                        Text(
                            stringResource(R.string.apps_ignored_badge),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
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
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (ignored) {
                TextButton(onClick = onRestore) { Text(stringResource(R.string.apps_restore)) }
            } else {
                Checkbox(checked = checked, onCheckedChange = { onToggle() })
            }
        }
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }, modifier = Modifier.widthIn(min = 180.dp)) {
            if (ignored) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.apps_restore)) },
                    onClick = {
                        menuOpen = false
                        onRestore()
                    }
                )
            } else {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.apps_ignore)) },
                    onClick = {
                        menuOpen = false
                        onIgnore()
                    }
                )
            }
        }
    }
}
