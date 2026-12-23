package com.lh.appsync

import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat

/** 设置页「Agent 外部接口」管理区：开关、地址、Bearer token 查看/复制/重置、端口设置 */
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
            ctx, receiver, IntentFilter(AgentApiService.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        onDispose { runCatching { ctx.unregisterReceiver(receiver) } }
    }

    val clipboard = remember { ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager }
    fun copy(text: String, label: String) {
        clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
        toast("已复制$label")
    }

    Card(
        Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Cloud, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("Agent 外部接口", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                    Text("局域网 HTTP 服务，供外部 Agent 调用同步能力", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(
                    checked = running,
                    onCheckedChange = { on ->
                        if (on) {
                            val p = portText.toIntOrNull()?.coerceIn(1024, 65535)
                            if (p == null) { toast("端口需为 1024-65535 的数字"); return@Switch }
                            AgentApiConfig.setPort(ctx, p)
                            AgentApiConfig.setEnabled(ctx, true)
                            AgentApiService.start(ctx)
                        } else {
                            AgentApiConfig.setEnabled(ctx, false)
                            AgentApiService.stop(ctx)
                        }
                    },
                )
            }

            if (running) {
                val addr = "http://${ip ?: "<本机IP>"}:${AgentApiConfig.port(ctx)}"
                Text("访问地址（同一 WiFi / 热点）", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(addr, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f))
                    IconButton(onClick = { copy(addr, "访问地址") }) { Icon(Icons.Default.ContentCopy, "复制地址", Modifier.size(18.dp)) }
                }
                Text("Bearer Token（调用接口时必需）", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(token, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, maxLines = 1, modifier = Modifier.weight(1f))
                    IconButton(onClick = { copy(token, "Token") }) { Icon(Icons.Default.ContentCopy, "复制 Token", Modifier.size(18.dp)) }
                    IconButton(onClick = { confirmReset = true }) { Icon(Icons.Default.Refresh, "重置 Token", Modifier.size(18.dp)) }
                }
                Text(
                    "例：curl -H \"Authorization: Bearer $token\" -X POST $addr/command -H \"Content-Type: application/json\" -d '{\"action\":\"sync_apps\",\"confirmAll\":true}'",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            OutlinedTextField(
                value = portText,
                onValueChange = { portText = it },
                label = { Text("监听端口（默认 1145）") },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
                enabled = !running,
            )
            Text(
                "开启后同一局域网内的 Agent 可调用扫描/连接/同步/日志等接口；所有调用（含本机 CLI）都必须带 token，CLI 请把 token 存到 ~/.appsync_token（chmod 600）。重置后旧 token 立即失效。详见项目 AGENT_API.md。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text("重置 Bearer Token") },
            text = { Text("重置后旧 token 立即失效，需要用新 token 调用接口。确定继续？") },
            confirmButton = {
                TextButton(onClick = {
                    token = AgentApiConfig.rotateToken(ctx)
                    if (running) { AgentApiService.stop(ctx); AgentApiService.start(ctx) }
                    confirmReset = false
                    toast("Token 已重置")
                }) { Text("重置", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("取消") } },
        )
    }
}
