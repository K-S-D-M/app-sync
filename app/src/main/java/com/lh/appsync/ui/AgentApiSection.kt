package com.lh.appsync.ui

import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.lh.appsync.R
import com.lh.appsync.agent.AgentApiConfig
import com.lh.appsync.agent.AgentApiService
import com.lh.appsync.data.L10n

/** 设置页“Agent 外部接口”管理区域：开关、地址、Bearer token 的查看、复制与重置，以及端口设置 */
@Composable
fun AgentApiSection() {
    val ctx = LocalContext.current
    fun toast(msg: String) {
        android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_SHORT).show()
    }
    var running by remember { mutableStateOf(AgentApiService.running) }
    var token by remember { mutableStateOf(AgentApiConfig.token(ctx)) }
    var portText by remember { mutableStateOf(AgentApiConfig.port(ctx).toString()) }
    var ip by remember { mutableStateOf(AgentApiConfig.localIp(ctx)) }
    var confirmReset by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                running = intent?.getBooleanExtra("active", false) ?: false
            }
        }
        ContextCompat.registerReceiver(
            ctx,
            receiver,
            IntentFilter(AgentApiService.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        onDispose { runCatching { ctx.unregisterReceiver(receiver) } }
    }

    val clipboard = remember { ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager }
    fun copy(text: String, label: String) {
        clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
        toast(L10n.get(R.string.agent_copied, label))
    }

    Card(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Cloud, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.agent_title), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                    Text(stringResource(R.string.agent_subtitle), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(
                    checked = running,
                    onCheckedChange = { on ->
                        if (on) {
                            val p = portText.toIntOrNull()?.takeIf { it in 1024..65535 }
                            if (p == null) {
                                toast(L10n.get(R.string.agent_port_invalid))
                                return@Switch
                            }
                            AgentApiConfig.setPort(ctx, p)
                            AgentApiConfig.setEnabled(ctx, true)
                            AgentApiService.start(ctx)
                        } else {
                            AgentApiConfig.setEnabled(ctx, false)
                            AgentApiService.stop(ctx)
                        }
                    }
                )
            }

            if (running) {
                val addr = "http://${ip ?: stringResource(R.string.agent_local_ip_placeholder)}:${AgentApiConfig.port(ctx)}"
                Text(stringResource(R.string.agent_address_heading), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(addr, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f))
                    IconButton(onClick = { copy(addr, L10n.get(R.string.agent_address_label)) }) { Icon(Icons.Default.ContentCopy, stringResource(R.string.agent_copy_address), Modifier.size(18.dp)) }
                }
                Text(stringResource(R.string.agent_token_heading), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(token, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, maxLines = 1, modifier = Modifier.weight(1f))
                    IconButton(onClick = { copy(token, "Token") }) { Icon(Icons.Default.ContentCopy, stringResource(R.string.agent_copy_token), Modifier.size(18.dp)) }
                    IconButton(onClick = { confirmReset = true }) { Icon(Icons.Default.Refresh, stringResource(R.string.agent_reset_token_desc), Modifier.size(18.dp)) }
                }
                Text(
                    stringResource(R.string.agent_curl_example, token, addr),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            OutlinedTextField(
                value = portText,
                onValueChange = { portText = it },
                label = { Text(stringResource(R.string.agent_port_label)) },
                isError = portText.toIntOrNull()?.let { it !in 1024..65535 } ?: portText.isNotEmpty(),
                supportingText = if (portText.toIntOrNull()?.let { it !in 1024..65535 } ?: portText.isNotEmpty()) {
                    { Text(stringResource(R.string.agent_port_invalid)) }
                } else {
                    null
                },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
                enabled = !running
            )
            Text(
                stringResource(R.string.agent_description),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text(stringResource(R.string.agent_reset_title)) },
            text = { Text(stringResource(R.string.agent_reset_body)) },
            confirmButton = {
                TextButton(onClick = {
                    token = AgentApiConfig.rotateToken(ctx)
                    if (running) {
                        AgentApiService.stop(ctx)
                        AgentApiService.start(ctx)
                    }
                    confirmReset = false
                    toast(L10n.get(R.string.agent_token_reset))
                }) { Text(stringResource(R.string.agent_reset), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmReset = false }) { Text(stringResource(R.string.common_cancel)) } }
        )
    }
}
