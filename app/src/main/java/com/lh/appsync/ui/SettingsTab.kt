@file:OptIn(ExperimentalMaterial3Api::class)

package com.lh.appsync.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lh.appsync.BuildConfig
import com.lh.appsync.adb.LanScanner
import com.lh.appsync.R
import com.lh.appsync.data.AppLanguage
import com.lh.appsync.data.AppUpdate
import com.lh.appsync.data.L10n
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
                    tint = MaterialTheme.colorScheme.outlineVariant
                )
                Spacer(Modifier.height(10.dp))
                Text(stringResource(R.string.settings_history_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        return
    }

    LazyColumn(Modifier.fillMaxSize()) {
        items(history, key = { it.id }) { r ->
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    Modifier.size(36.dp).clip(CircleShape)
                        .background(
                            if (r.success) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.errorContainer
                            }
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        if (r.success) Icons.Default.Check else Icons.Default.Close,
                        null,
                        Modifier.size(20.dp),
                        tint = if (r.success) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onErrorContainer
                        }
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("${r.appLabel} ${r.versionName}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 1)
                    Text(
                        "${r.deviceName} · ${fmt.format(Date(r.timestamp))}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (!r.success && r.message.isNotBlank()) {
                        Text(
                            r.message,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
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
    val language by vm.language.collectAsState()
    val ignoredApps by vm.ignoredApps.collectAsState()
    val selfAdbEndpoint by vm.selfAdbEndpoint.collectAsState()
    val selfAdbBusy by vm.selfAdbBusy.collectAsState()
    var showSelfPairDialog by remember { mutableStateOf(false) }
    val allApps by vm.apps.collectAsState()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var updateResult by remember { mutableStateOf<AppUpdate.CheckResult?>(null) }
    var downloading by remember { mutableStateOf(false) }
    var downloadProgress by remember { mutableIntStateOf(0) }

    fun openUrl(url: String) {
        runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            .onFailure { vm.toastValue(L10n.get(R.string.settings_open_browser_failed, url)) }
    }

    fun downloadAndInstall(release: AppUpdate.Release) {
        if (downloading) return
        downloading = true
        downloadProgress = 0
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                AppUpdate.downloadApk(release) { p -> downloadProgress = p }
            }
            downloading = false
            when (r) {
                is AppUpdate.DownloadResult.Ready -> {
                    if (!AppUpdate.installApk(ctx, r.file)) {
                        vm.toastValue(L10n.get(R.string.settings_allow_unknown_install))
                    }
                }
                is AppUpdate.DownloadResult.Failed -> {
                    vm.toastValue(L10n.get(R.string.settings_download_failed, r.message))
                }
            }
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text(stringResource(R.string.settings_appearance), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(8.dp))
        Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
            Column(Modifier.padding(4.dp)) {
                ThemeMode.values().forEach { m ->
                    Row(
                        Modifier.fillMaxWidth().clickable { vm.setThemeMode(m) }.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            when (m) {
                                ThemeMode.SYSTEM -> Icons.Default.BrightnessAuto
                                ThemeMode.LIGHT -> Icons.Default.LightMode
                                ThemeMode.DARK -> Icons.Default.DarkMode
                            },
                            null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.width(14.dp))
                        Text(
                            when (m) {
                                ThemeMode.SYSTEM -> stringResource(R.string.settings_theme_system)
                                ThemeMode.LIGHT -> stringResource(R.string.settings_theme_light)
                                ThemeMode.DARK -> stringResource(R.string.settings_theme_dark)
                            },
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyLarge
                        )
                        RadioButton(selected = mode == m, onClick = { vm.setThemeMode(m) })
                    }
                }
            }
        }

        Spacer(Modifier.height(24.dp))
        Text(stringResource(R.string.settings_language), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(8.dp))
        Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
            Column(Modifier.padding(4.dp)) {
                AppLanguage.entries.forEach { lang ->
                    Row(
                        Modifier.fillMaxWidth().clickable {
                            if (lang != language) {
                                vm.setLanguage(lang) { (ctx as? Activity)?.recreate() }
                            }
                        }.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.Language, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.width(14.dp))
                        Text(
                            when (lang) {
                                AppLanguage.SYSTEM -> stringResource(R.string.settings_language_system)
                                AppLanguage.ZH_CN -> stringResource(R.string.settings_language_zh_cn)
                                AppLanguage.ZH_TW -> stringResource(R.string.settings_language_zh_tw)
                                AppLanguage.EN -> stringResource(R.string.settings_language_en)
                            },
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyLarge
                        )
                        RadioButton(
                            selected = language == lang,
                            onClick = {
                                if (lang != language) {
                                    vm.setLanguage(lang) { (ctx as? Activity)?.recreate() }
                                }
                            }
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(24.dp))
        Text(stringResource(R.string.settings_ignored_title), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(8.dp))
        Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
            Column(Modifier.padding(16.dp)) {
                Text(
                    stringResource(R.string.settings_ignored_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (ignoredApps.isEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Text(stringResource(R.string.settings_ignored_empty), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    ignoredApps.sorted().forEach { pkg ->
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    allApps.firstOrNull { it.packageName == pkg }?.label ?: pkg,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(pkg, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            TextButton(onClick = { vm.unignoreApp(pkg) }) { Text(stringResource(R.string.apps_restore)) }
                        }
                    }
                    TextButton(onClick = { vm.clearIgnoredApps() }) { Text(stringResource(R.string.settings_ignored_clear)) }
                }
            }
        }

        Spacer(Modifier.height(24.dp))
        Text(stringResource(R.string.settings_self_adb_title), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(8.dp))
        Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
            Column(Modifier.padding(16.dp)) {
                Text(
                    stringResource(R.string.settings_self_adb_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    if (selfAdbEndpoint != null) {
                        stringResource(R.string.settings_self_adb_status_paired, selfAdbEndpoint!!.host, selfAdbEndpoint!!.port)
                    } else {
                        stringResource(R.string.settings_self_adb_status_unpaired)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                Row {
                    Button(onClick = { showSelfPairDialog = true }, enabled = !selfAdbBusy) {
                        Text(stringResource(R.string.settings_self_adb_pair_button))
                    }
                    Spacer(Modifier.width(12.dp))
                    OutlinedButton(onClick = { vm.checkSelfAdb() }, enabled = !selfAdbBusy) {
                        Text(stringResource(R.string.settings_self_adb_check_button))
                    }
                }
            }
        }

        if (showSelfPairDialog) {
            val ownIp = remember { LanScanner.inspect(ctx).wifiIp.orEmpty() }
            var address by remember { mutableStateOf(if (ownIp.isNotBlank()) "$ownIp:" else "") }
            var code by remember { mutableStateOf("") }
            AlertDialog(
                onDismissRequest = { showSelfPairDialog = false },
                title = { Text(stringResource(R.string.settings_self_adb_dialog_title)) },
                text = {
                    Column {
                        OutlinedTextField(
                            value = address,
                            onValueChange = { address = it },
                            label = { Text(stringResource(R.string.settings_self_adb_address_label)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(12.dp))
                        OutlinedTextField(
                            value = code,
                            onValueChange = { code = it.filter { c -> c.isDigit() }.take(6) },
                            label = { Text(stringResource(R.string.settings_self_adb_code_label)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                },
                confirmButton = {
                    Column(horizontalAlignment = Alignment.End) {
                        TextButton(
                            onClick = {
                                showSelfPairDialog = false
                                vm.pairSelf(address, code)
                            },
                            enabled = code.length == 6 && address.isNotBlank()
                        ) { Text(stringResource(R.string.settings_self_adb_pair_button)) }
                        TextButton(onClick = { showSelfPairDialog = false }) {
                            Text(stringResource(R.string.common_cancel))
                        }
                    }
                },
                dismissButton = {}
            )
        }

        Spacer(Modifier.height(24.dp))
        Text(stringResource(R.string.settings_help), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(8.dp))
        Card(
            Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
        ) {
            Row(
                Modifier.fillMaxWidth().clickable { onHelp() }
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.HelpOutline, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.settings_guide_title), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                    Text(stringResource(R.string.settings_guide_subtitle), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Icon(Icons.Default.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        Spacer(Modifier.height(24.dp))
        Text(stringResource(R.string.settings_diagnostics), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(8.dp))
        Card(
            Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
        ) {
            Row(
                Modifier.fillMaxWidth().clickable { onLogs() }.padding(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.Article, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.settings_logs_title), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                    Text(stringResource(R.string.settings_logs_subtitle), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Icon(Icons.Default.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        Spacer(Modifier.height(24.dp))
        AgentApiSection()

        Spacer(Modifier.height(24.dp))
        Text(stringResource(R.string.settings_about), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(8.dp))
        Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
            Column(Modifier.padding(16.dp)) {
                Text(stringResource(R.string.settings_app_name), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(R.string.settings_about_description),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                Text("v" + BuildConfig.VERSION_NAME, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
            Row(
                Modifier.fillMaxWidth().clickable { openUrl(AppUpdate.PROJECT_URL) }.padding(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.Language, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.settings_project_home), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                    Text(stringResource(R.string.settings_project_home_subtitle), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.SystemUpdate, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(if (checking) stringResource(R.string.settings_checking_update) else stringResource(R.string.settings_check_update), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                    Text(stringResource(R.string.settings_check_update_subtitle), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                        is AppUpdate.CheckResult.Update -> stringResource(R.string.settings_update_found_title, upd.release.version)
                        is AppUpdate.CheckResult.UpToDate -> stringResource(R.string.settings_up_to_date_title)
                        is AppUpdate.CheckResult.Error -> stringResource(R.string.settings_check_update_failed_title)
                    }
                )
            },
            text = {
                when (upd) {
                    is AppUpdate.CheckResult.Update -> Column(
                        Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(stringResource(R.string.settings_update_available_body, BuildConfig.VERSION_NAME, upd.release.version))
                        if (upd.release.notes.isNotBlank()) {
                            Text(
                                stringResource(R.string.settings_release_notes, upd.release.notes.take(500)),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 10,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (downloading) {
                            Spacer(Modifier.height(4.dp))
                            Text(stringResource(R.string.settings_downloading_progress, downloadProgress), style = MaterialTheme.typography.bodySmall)
                            LinearProgressIndicator(progress = { downloadProgress / 100f }, modifier = Modifier.fillMaxWidth())
                        }
                    }
                    is AppUpdate.CheckResult.UpToDate -> Text(stringResource(R.string.settings_up_to_date_body, BuildConfig.VERSION_NAME))
                    is AppUpdate.CheckResult.Error -> Text(stringResource(R.string.settings_check_update_error_body, upd.message))
                }
            },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (upd is AppUpdate.CheckResult.Update) {
                        // F-Droid 版本不提供应用内下载更新（遵循商店政策），仅引导用户前往发布页或商店
                        if (BuildConfig.SELF_UPDATE) {
                            TextButton(enabled = !downloading, onClick = { downloadAndInstall(upd.release) }) {
                                Text(if (downloading) stringResource(R.string.settings_downloading) else stringResource(R.string.settings_download_and_install))
                            }
                        }
                        TextButton(enabled = !downloading, onClick = {
                            updateResult = null
                            openUrl(upd.release.url)
                        }) { Text(stringResource(R.string.settings_open_release_page)) }
                    } else {
                        TextButton(onClick = {
                            updateResult = null
                            openUrl(AppUpdate.RELEASES_URL)
                        }) { Text(stringResource(R.string.settings_open_release_page)) }
                    }
                    TextButton(enabled = !downloading, onClick = { updateResult = null }) { Text(stringResource(R.string.settings_close)) }
                }
            }
        )
    }
}
