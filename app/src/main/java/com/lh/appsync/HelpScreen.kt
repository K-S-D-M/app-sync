@file:OptIn(ExperimentalMaterial3Api::class)

package com.lh.appsync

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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** 全部功能的使用引导（设置页与顶栏帮助入口打开） */
@Composable
fun HelpScreen(onBack: () -> Unit) {
    BackHandler(enabled = true) { onBack() }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize()) {
            CenterAlignedTopAppBar(
                title = { Text("使用引导", fontWeight = FontWeight.SemiBold) },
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
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                GuideSection(
                    title = "1. 首页：选应用与发送目标",
                    items = listOf(
                        "搜索框可搜应用名或包名；「第三方 / 系统 / 全部」切换列表范围。",
                        "勾选要同步的应用（可「全选」或「清空」）；列表显示版本号与体积。",
                        "「发送到」一排芯片：点设备名可勾选多台（至少两台就是一次同步多台设备）；不选=推送给所有已启用设备。",
                        "底部按钮会显示「开始同步（应用数 → 设备数）」。同步中按钮变为「同步中…」，旁边出现红色「停止」。",
                    ),
                )
                GuideSection(
                    title = "2. 设备：添加对方手机",
                    items = listOf(
                        "对方手机需打开开发者选项里的「USB 调试」或「无线调试」；Android 11+ 建议用「无线调试」。",
                        "「扫描」：扫描同一 WiFi/热点网段下开着 ADB 端口的设备，并逐个做 ADB 实际连接验证，标出「✓ 可用」的真设备（含销售名/Android 版本），可「一键添加全部可用设备」；端口可改，支持多个和范围（如 5555,5000-5010）。",
                        "连的是对方手机热点时，网关地址就是对方手机的 IP。设备页顶部卡片会显示「本机 IP」和「对方热点手机（网关）IP」，可一键「把网关添加为设备」；也可以到 设置 → WLAN → 点当前热点 → 详情里看「网关」，再手动添加。",
                        "设备页提示「检测到虚拟网卡（VPN / 代理 TUN）」时：说明开着代理的 TUN/VPN 模式，本机地址会变成 198.18.x.x 假地址，扫出来的全是假设备。推荐先关闭代理再扫描；也可以点「仍然扫描（尝试绕过）」，App 会绑定真实 WiFi 网卡直接扫局域网（不是所有代理都放行，关闭代理最稳）。",
                        "「扫码配对」：Android 11+ 在对方「无线调试 → 使用配对码配对设备」页扫二维码，自动完成配对并连接。",
                        "「手动添加设备」：填名称、IP、端口（默认 5555）。",
                        "已添加设备右侧的铅笔图标可修改名称/IP/端口（对方换 IP 或想改名时用）。",
                        "「测试连接」验证 ADB 握手；连接成功会自动读取对方销售名（如 REDMI K90 Max / 23078RKD5C）并自动把设备名改成销售名。",
                        "「对比应用」进入本机 vs 对方对比页。",
                    ),
                )
                GuideSection(
                    title = "3. 多台设备同时推送",
                    items = listOf(
                        "先在「首页 → 发送到」勾选多台设备（或全部不勾=全部设备）。",
                        "勾选应用后点「开始同步」，App 会按设备依次推送同一批应用，每台都会单独显示进度和结果。",
                        "某台失败不会影响其他设备；失败项会在弹窗/通知栏里单独提示。",
                        "同步中会显示字节级进度（已发/总大小、百分比、速度、剩余时间，发完显示「对方安装中」）和常驻进度通知，并保持本机 WiFi 和屏幕唤醒；点「停止」会中断当前传输，已经完成的项仍会写入历史。同版或对方版本更高的应用会自动跳过。应用页顶部「待同步收件箱」可一键检查全部设备并只推更新的。",
                    ),
                )
                GuideSection(
                    title = "4. 对比页：双向同步",
                    items = listOf(
                        "「对比应用」会读取对方设备上的第三方应用版本，与本机逐项比较。",
                        "顶部搜索框可按应用名或包名过滤；搜索时下方芯片只勾选搜索结果里的对应项，右边 × 一键清空搜索。",
                        "芯片可一键勾选：一键全选可同步 / 同应用更新 / 仅本机独有 / 对方更新（拉回）/ 仅对方独有（拉回）。",
                        "一键勾选后，已勾选的应用会自动排到列表顶部，列表也会滚回顶部，方便直接看到刚勾上的项。",
                        "勾「本机更新/仅本机独有」→ 推送到对方；勾「对方更新/仅对方独有」→ 从对方拉回 APK 并用系统安装器安装。",
                        "推送与拉回可以混选，按钮会显示「推送 N 项 + 拉回 M 项」。",
                    ),
                )
                GuideSection(
                    title = "5. 失败处理与签名冲突",
                    items = listOf(
                        "安装失败会在通知栏提醒，并在页面弹窗里用中文显示原因（签名不一致、版本降级、空间不足、架构不兼容、连接中断等）。Android 13+ 首次启动请允许通知权限，否则通知栏提醒不会显示。",
                        "「签名不一致」说明对方手机上那个同名应用不是同一来源签的，Android 不允许覆盖。弹窗会提供红色「卸载对方并重装」按钮，确认后会卸载对方旧包并立即重装本机这份（对方该应用的数据会被清空）。若 ${SyncViewModel.REINSTALL_CONFIRM_TIMEOUT_SEC} 秒内未点确定，将默认跳过本次重装（对方旧包保持不变，不卡住其它设备安装），之后仍可单独重推该应用。",
                        "连接类失败会自动重试一次；其他类型不重试，直接提示。",
                    ),
                )
                GuideSection(
                    title = "6. 历史与设置",
                    items = listOf(
                        "「历史」记录每次推送、拉回的成功/失败与中文原因，最多保留 500 条。",
                        "「设置」可切换跟随系统 / 浅色 / 深色主题；关于里显示当前版本号。",
                        "「设置 → 关于」里有「项目主页」（打开 GitHub 仓库、更新日志与源码）和「检查更新」（联网对比最新版本，发现新版本可直接在 App 内下载安装，也可前往发布页手动下载；国内网络会自动尝试 GitHub 镜像加速）。",
                        "「设置」还有「运行日志」与「Agent 外部接口」；手机本地 Termux 中可用 appsync 命令行实现全部操作，详见项目内 CLI.md。",
                    ),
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
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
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
