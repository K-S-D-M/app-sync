package com.lh.appsync.ui

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lh.appsync.BuildConfig
import com.lh.appsync.R
import com.lh.appsync.data.AppLogger
import com.lh.appsync.data.L10n
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 运行日志查看页：按级别筛选、清空、分享导出文本 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LogScreen(onBack: () -> Unit) {
    BackHandler(enabled = true) { onBack() }
    val ctx = LocalContext.current
    var refresh by remember { mutableIntStateOf(0) }
    var filter by remember { mutableStateOf<AppLogger.Level?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    val fmt = remember { SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()) }
    val all by remember(refresh) { mutableStateOf(AppLogger.snapshot()) }
    val shown = remember(all, filter) {
        if (filter == null) all else all.filter { it.level == filter }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_logs_title), fontWeight = FontWeight.SemiBold) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, stringResource(R.string.common_back)) } },
                actions = {
                    IconButton(onClick = {
                        val text = AppLogger.exportText()
                        if (text.isBlank()) {
                            android.widget.Toast.makeText(
                                ctx,
                                L10n.get(R.string.settings_log_empty),
                                android.widget.Toast.LENGTH_SHORT
                            ).show()
                            return@IconButton
                        }
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, text)
                            putExtra(Intent.EXTRA_SUBJECT, L10n.get(R.string.settings_log_share_subject, BuildConfig.VERSION_NAME))
                        }
                        runCatching {
                            ctx.startActivity(Intent.createChooser(send, L10n.get(R.string.settings_log_share_chooser_title)))
                        }.onFailure {
                            android.widget.Toast.makeText(
                                ctx,
                                L10n.get(R.string.settings_log_share_failed),
                                android.widget.Toast.LENGTH_SHORT
                            ).show()
                        }
                    }) { Icon(Icons.Default.Share, stringResource(R.string.settings_log_share)) }
                    IconButton(onClick = { confirmClear = true }) { Icon(Icons.Default.DeleteOutline, stringResource(R.string.settings_log_clear_title)) }
                }
            )
        }
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            // 级别筛选
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf<AppLogger.Level?>(null, AppLogger.Level.I, AppLogger.Level.W, AppLogger.Level.E).forEach { lv ->
                    FilterChip(
                        selected = filter == lv,
                        onClick = { filter = lv },
                        label = { Text(if (lv == null) stringResource(R.string.common_all) else lv.name) }
                    )
                }
            }
            Text(
                stringResource(R.string.settings_log_count, shown.size, AppLogger.MAX_ENTRIES),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
            )
            if (shown.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Default.Article, null, Modifier.size(52.dp), tint = MaterialTheme.colorScheme.outlineVariant)
                        Spacer(Modifier.height(8.dp))
                        Text(stringResource(R.string.settings_log_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            } else {
                LazyColumn(Modifier.fillMaxSize()) {
                    items(shown) { e ->
                        val color = when (e.level) {
                            AppLogger.Level.E -> MaterialTheme.colorScheme.error
                            AppLogger.Level.W -> Color(0xFFFF9800)
                            AppLogger.Level.I -> MaterialTheme.colorScheme.primary
                            AppLogger.Level.D -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)) {
                            Text(
                                "${fmt.format(Date(e.time))}  ${e.level.name}/${e.tag}",
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                color = color
                            )
                            Text(e.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
                    }
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text(stringResource(R.string.settings_log_clear_title)) },
            text = { Text(stringResource(R.string.settings_log_clear_confirm)) },
            confirmButton = {
                TextButton(onClick = {
                    AppLogger.clear()
                    confirmClear = false
                    refresh++
                }) { Text(stringResource(R.string.common_clear), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text(stringResource(R.string.common_cancel)) } }
        )
    }
}
