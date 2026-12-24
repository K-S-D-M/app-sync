package com.lh.appsync.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lh.appsync.R
import com.lh.appsync.sync.SyncEngine

/** 同步进度卡：主页与对比页共用，显示字节进度、速度与剩余时间。 */
@Composable
fun SyncProgressCard(progress: SyncEngine.Progress, stopping: Boolean) {
    Card(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)
    ) {
        Column(Modifier.padding(12.dp)) {
            val bytes = progress.bytes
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
                    progress.transferLabel.ifBlank { "${progress.currentApp} → ${progress.currentDevice}" }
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
                stringResource(
                    R.string.apps_progress_summary,
                    progress.appIndex + 1,
                    progress.appTotal,
                    progress.deviceTotal
                ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** 独立订阅进度状态，避免进度高频更新时整页（含列表）重组影响滚动。 */
@Composable
fun SyncProgressCardHost(vm: SyncViewModel) {
    val progress by vm.progress.collectAsState()
    val stopping by vm.stopping.collectAsState()
    progress?.let { SyncProgressCard(it, stopping) }
}
