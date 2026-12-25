@file:OptIn(ExperimentalMaterial3Api::class)

package com.lh.appsync.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.viewmodel.compose.viewModel
import com.lh.appsync.R
import com.lh.appsync.data.InstallFailures
import com.lh.appsync.data.LocaleHelper
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.wrap(newBase))
    }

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
        toast?.let {
            snackbar.showSnackbar(it)
            vm.consumeToast()
        }
    }

    // Android 13 及以上版本的通知权限：未申请时，“安装失败通知”与同步进度通知均将被系统静默丢弃
    val appCtx = LocalContext.current
    val notifPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33) {
            val granted = ContextCompat.checkSelfPermission(
                appCtx,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    // 同步或拉回期间保持本设备屏幕常亮（前台服务中另有 WakeLock 与 Wi-Fi 锁作为保障）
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
                Column(
                    Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        if (f.isPull) "${f.appLabel} ← ${f.deviceName}" else "${f.appLabel} → ${f.deviceName}",
                        style = MaterialTheme.typography.titleSmall
                    )
                    Text(f.info.detail, style = MaterialTheme.typography.bodySmall)
                    if (f.info.kind == InstallFailures.Kind.SIGNATURE_MISMATCH) {
                        // 明确提醒用户数据将被清空：推送时卸载目标设备版本，拉回时卸载本机版本
                        Text(
                            stringResource(
                                if (f.isPull) R.string.sync_uninstall_local_warning else R.string.sync_uninstall_peer_warning
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                        if (reinstallCountdown > 0) {
                            Text(
                                stringResource(R.string.sync_reinstall_countdown, reinstallCountdown),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    if (f.rawMessage.isNotBlank()) {
                        Text(
                            stringResource(R.string.sync_raw_error, f.rawMessage.trim().take(180)),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (f.info.kind == InstallFailures.Kind.SIGNATURE_MISMATCH) {
                        Button(
                            onClick = { vm.resolveConflictAndInstall(f) },
                            enabled = !busyGlobal,
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                        ) { Text(stringResource(R.string.sync_uninstall_peer_reinstall)) }
                    }
                    TextButton(onClick = { vm.dismissFailureNotice() }) {
                        Text(
                            stringResource(
                                if (f.isPull && f.info.kind == InstallFailures.Kind.SIGNATURE_MISMATCH) {
                                    R.string.sync_keep_local_version
                                } else {
                                    R.string.common_got_it
                                }
                            )
                        )
                    }
                }
            }
        )
    }
    pairMessage?.let { msg ->
        AlertDialog(
            onDismissRequest = { vm.dismissPairMessage() },
            title = { Text(if (pairing) stringResource(R.string.sync_pairing) else stringResource(R.string.sync_pairing_result)) },
            text = {
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    if (pairing) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                    }
                    Text(msg, Modifier.weight(1f))
                }
            },
            confirmButton = { TextButton(onClick = { vm.dismissPairMessage() }) { Text(stringResource(R.string.sync_ok)) } }
        )
    }

    // 统一处理：任一全屏子页面（日志、引导、扫码或对比）打开时，系统返回键均返回应用主页，
    // 不直接退出 Activity 并返回桌面。子页面自身亦注册了 BackHandler，两处处理保持幂等。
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
                expandedHeight = 52.dp,
                title = { Text(stringResource(R.string.tab_title_app_sync), fontWeight = FontWeight.SemiBold) },
                colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                    containerColor = scheme.background,
                    scrolledContainerColor = scheme.background,
                    titleContentColor = scheme.onBackground,
                    actionIconContentColor = scheme.onSurfaceVariant
                ),
                actions = {
                    IconButton(onClick = { showHelp = true }) { Icon(Icons.Default.HelpOutline, stringResource(R.string.tab_cd_help)) }
                    IconButton(onClick = { tab = 3 }) { Icon(Icons.Default.Settings, stringResource(R.string.tab_cd_settings)) }
                }
            )
        },
        bottomBar = {
            NavigationBar(modifier = Modifier.height(80.dp), containerColor = scheme.surfaceContainer, tonalElevation = 0.dp) {
                NavigationBarItem(
                    selected = tab == 0,
                    onClick = { tab = 0 },
                    icon = { Icon(Icons.Default.Apps, null) },
                    label = { Text(stringResource(R.string.tab_apps)) }
                )
                NavigationBarItem(
                    selected = tab == 1,
                    onClick = { tab = 1 },
                    icon = { Icon(Icons.Default.Devices, null) },
                    label = { Text(stringResource(R.string.tab_devices)) }
                )
                NavigationBarItem(
                    selected = tab == 2,
                    onClick = { tab = 2 },
                    icon = { Icon(Icons.Default.History, null) },
                    label = { Text(stringResource(R.string.tab_history)) }
                )
            }
        }
    ) { pad ->
        // 底部页签不退出应用：不在首页时，按系统返回键返回首页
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

/** 应用原始图标（包含圆角容器） */
@Composable
fun AppIcon(icon: android.graphics.drawable.Drawable?, size: Int = 44) {
    val bmp: ImageBitmap? = remember(icon) {
        icon?.let { runCatching { it.toBitmap(96, 96).asImageBitmap() }.getOrNull() }
    }
    Box(
        Modifier.size(size.dp).clip(RoundedCornerShape(12.dp)),
        contentAlignment = Alignment.Center
    ) {
        if (bmp != null) {
            androidx.compose.foundation.Image(
                bitmap = bmp,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Fit
            )
        } else {
            Icon(
                Icons.Default.Android,
                null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size((size * 0.6f).dp)
            )
        }
    }
}

/** 待同步：自动对比已启用设备，汇总待更新应用，并批量推送需要更新的应用 */
