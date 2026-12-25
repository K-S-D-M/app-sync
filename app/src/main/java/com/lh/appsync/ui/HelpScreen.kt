@file:OptIn(ExperimentalMaterial3Api::class)

package com.lh.appsync.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.lh.appsync.R

/** 全部功能的使用引导（可从设置页与顶栏帮助入口打开） */
@Composable
fun HelpScreen(onBack: () -> Unit) {
    BackHandler(enabled = true) { onBack() }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize()) {
            CenterAlignedTopAppBar(
                title = { Text(stringResource(R.string.tab_cd_help), fontWeight = FontWeight.SemiBold) },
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
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                GuideSection(
                    title = stringResource(R.string.settings_help_home_title),
                    items = listOf(
                        stringResource(R.string.settings_help_home_search),
                        stringResource(R.string.settings_help_home_select),
                        stringResource(R.string.settings_help_home_send_to),
                        stringResource(R.string.settings_help_home_start_button)
                    )
                )
                GuideSection(
                    title = stringResource(R.string.settings_help_devices_title),
                    items = listOf(
                        stringResource(R.string.settings_help_devices_requirements),
                        stringResource(R.string.settings_help_devices_scan),
                        stringResource(R.string.settings_help_devices_hotspot_gateway),
                        stringResource(R.string.settings_help_devices_vpn_warning),
                        stringResource(R.string.settings_help_devices_qr_pairing),
                        stringResource(R.string.settings_help_devices_manual_add),
                        stringResource(R.string.settings_help_devices_edit),
                        stringResource(R.string.settings_help_devices_test_connection),
                        stringResource(R.string.settings_help_devices_compare)
                    )
                )
                GuideSection(
                    title = stringResource(R.string.settings_help_multi_push_title),
                    items = listOf(
                        stringResource(R.string.settings_help_multi_push_select),
                        stringResource(R.string.settings_help_multi_push_flow),
                        stringResource(R.string.settings_help_multi_push_failure),
                        stringResource(R.string.settings_help_multi_push_progress)
                    )
                )
                GuideSection(
                    title = stringResource(R.string.settings_help_compare_title),
                    items = listOf(
                        stringResource(R.string.settings_help_compare_intro),
                        stringResource(R.string.settings_help_compare_search),
                        stringResource(R.string.settings_help_compare_chips),
                        stringResource(R.string.settings_help_compare_reorder),
                        stringResource(R.string.settings_help_compare_direction),
                        stringResource(R.string.settings_help_compare_silent_install),
                        stringResource(R.string.settings_help_compare_mixed)
                    )
                )
                GuideSection(
                    title = stringResource(R.string.settings_help_pending_title),
                    items = listOf(
                        stringResource(R.string.settings_help_pending_purpose),
                        stringResource(R.string.settings_help_pending_how),
                        stringResource(R.string.settings_help_pending_exclude),
                        stringResource(R.string.settings_help_pending_requirements)
                    )
                )
                GuideSection(
                    title = stringResource(R.string.settings_help_ignored_title),
                    items = listOf(
                        stringResource(R.string.settings_help_ignored_what),
                        stringResource(R.string.settings_help_ignored_effect),
                        stringResource(R.string.settings_help_ignored_restore)
                    )
                )
                GuideSection(
                    title = stringResource(R.string.settings_help_failures_title),
                    items = listOf(
                        stringResource(R.string.settings_help_failures_reasons),
                        stringResource(R.string.settings_help_failures_signature, SyncViewModel.REINSTALL_CONFIRM_TIMEOUT_SEC),
                        stringResource(R.string.settings_help_failures_signature_pull),
                        stringResource(R.string.settings_help_failures_retry)
                    )
                )
                GuideSection(
                    title = stringResource(R.string.settings_help_history_settings_title),
                    items = listOf(
                        stringResource(R.string.settings_help_history_records),
                        stringResource(R.string.settings_help_settings_theme),
                        stringResource(R.string.settings_help_settings_about_update),
                        stringResource(R.string.settings_help_settings_logs_agent)
                    )
                )
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun GuideSection(title: String, items: List<String>) {
    Card(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Lightbulb, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            }
            items.forEach { line ->
                Row {
                    Text("· ", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}
