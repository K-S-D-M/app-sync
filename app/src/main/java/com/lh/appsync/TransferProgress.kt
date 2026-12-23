package com.lh.appsync

import java.util.Locale

/** 传输阶段：发送字节中 / 已发完、对方安装中 */
enum class TransferPhase { SENDING, INSTALLING }

/**
 * 字节级传输进度（纯逻辑，可单测）。
 * 例：QQ → 设备：237.4 / 500.0 MB · 47% · 18.2 MB/s · 剩约 15 秒
 */
data class ByteProgress(
    val sentBytes: Long = 0,
    val totalBytes: Long = 0,
    val phase: TransferPhase = TransferPhase.SENDING,
    val startedAtMs: Long = 0,
    val updatedAtMs: Long = 0,
) {
    val percent: Int
        get() = if (totalBytes <= 0) 0 else ((sentBytes * 100) / totalBytes).toInt().coerceIn(0, 100)

    /** 平均速度（字节/秒）；刚开始样本太少时返回 0 */
    val speedBps: Long
        get() {
            val elapsed = updatedAtMs - startedAtMs
            if (elapsed < 300 || sentBytes <= 0) return 0
            return sentBytes * 1000 / elapsed
        }

    /** 预计剩余秒数；无法估计返回 -1 */
    val etaSec: Long
        get() {
            val speed = speedBps
            if (speed <= 0 || totalBytes <= sentBytes) return if (totalBytes in 1..sentBytes) 0 else -1
            return (totalBytes - sentBytes) / speed
        }

    fun describe(): String {
        if (phase == TransferPhase.INSTALLING) return "已发送 ${formatBytes(totalBytes)}，对方安装中…"
        val sb = StringBuilder()
        sb.append("${formatBytes(sentBytes)} / ${formatBytes(totalBytes)} · $percent%")
        if (speedBps > 0) sb.append(" · ${formatBytes(speedBps)}/s")
        if (etaSec > 0) sb.append(" · 剩约 ${formatEta(etaSec)}")
        return sb.toString()
    }

    companion object {
        fun formatBytes(bytes: Long): String = when {
            bytes < 1024 -> "$bytes B"
            bytes < 1024 * 1024 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
            bytes < 1024L * 1024 * 1024 -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024))
            else -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024 * 1024))
        }

        fun formatEta(sec: Long): String = when {
            sec < 60 -> "$sec 秒"
            sec < 3600 -> "${sec / 60} 分 ${sec % 60} 秒"
            else -> "${sec / 3600} 小时 ${(sec % 3600) / 60} 分"
        }
    }
}

/** 同步前预检结果（纯逻辑判定，可单测） */
object Preflight {
    enum class Decision { PROCEED, SKIP_UP_TO_DATE, SKIP_ABI, SKIP_SPACE }

    data class RemoteInfo(
        val packages: Map<String, Long> = emptyMap(),
        val abiList: List<String> = emptyList(),
        val densityDpi: Int = 0,
        val freeBytes: Long = -1,
        /** 包名 -> 对方签名摘要（尽力而为，查不到为空） */
        val signers: Map<String, String> = emptyMap(),
    )

    data class Result(
        val decision: Decision,
        val message: String,
        val warnings: List<String> = emptyList(),
    )

    private val ABI_SPLITS = mapOf(
        "arm64_v8a" to "arm64-v8a", "armeabi_v7a" to "armeabi-v7a",
        "x86_64" to "x86_64", "x86" to "x86",
    )
    private val DENSITY_SPLITS = mapOf(
        "ldpi" to 120, "mdpi" to 160, "hdpi" to 240, "xhdpi" to 320,
        "xxhdpi" to 480, "xxxhdpi" to 640, "tvdpi" to 213,
    )

    /**
     * 判定一个应用推到一台设备前是否值得推。
     * 查不到的信息（abi/空间/签名为空）一律不阻断，只在 warnings 里标注。
     */
    fun check(
        packageName: String,
        localVersionCode: Long,
        totalBytes: Long,
        splitNames: List<String>,
        localSigner: String?,
        remote: RemoteInfo?,
    ): Result {
        if (remote == null) return Result(Decision.PROCEED, "预检未取到对方信息，直接推送")
        val warnings = mutableListOf<String>()

        val remoteVersion = remote.packages[packageName]
        if (remoteVersion != null && remoteVersion >= localVersionCode) {
            return Result(
                Decision.SKIP_UP_TO_DATE,
                if (remoteVersion == localVersionCode) "对方已是同版（$remoteVersion），跳过"
                else "对方版本更高（$remoteVersion > $localVersionCode），跳过",
            )
        }

        // ABI 分包：本机带了某 ABI 的 split、对方不支持该 ABI 且没有其它 ABI split 可用时跳过
        val abiSplits = splitNames.mapNotNull { name ->
            ABI_SPLITS.entries.firstOrNull { name.contains(it.key) }?.value
        }.distinct()
        if (abiSplits.isNotEmpty() && remote.abiList.isNotEmpty() &&
            abiSplits.none { it in remote.abiList }
        ) {
            return Result(Decision.SKIP_ABI, "对方不支持本机分包 ABI（${abiSplits.joinToString()}），跳过")
        }

        if (remote.freeBytes in 0 until (totalBytes * 12 / 10)) {
            return Result(
                Decision.SKIP_SPACE,
                "对方剩余空间不足（剩 ${ByteProgress.formatBytes(remote.freeBytes)}，需约 ${ByteProgress.formatBytes(totalBytes)}），跳过",
            )
        }

        val densitySplits = splitNames.mapNotNull { name ->
            DENSITY_SPLITS.entries.firstOrNull { name.contains(it.key) }?.value
        }
        if (densitySplits.isNotEmpty() && remote.densityDpi > 0 &&
            densitySplits.none { kotlin.math.abs(it - remote.densityDpi) <= 80 }
        ) {
            warnings.add("密度分包与对方屏幕密度（${remote.densityDpi}dpi）不完全匹配，可能装不上")
        }

        val remoteSigner = remote.signers[packageName]
        if (!localSigner.isNullOrBlank() && !remoteSigner.isNullOrBlank() &&
            !localSigner.equals(remoteSigner, ignoreCase = true)
        ) {
            warnings.add("对方已有同名应用但签名不同，安装会冲突（可卸载对方后重装）")
        }

        return Result(Decision.PROCEED, "预检通过", warnings)
    }

    /** 解析 `dumpsys package <pkg>` 里的签名摘要（尽力而为，格式因 ROM 而异） */
    fun parseRemoteSigner(dumpsys: String): String? {
        val m = Regex("""signatures:\[([0-9a-fA-F]{16,})]""").find(dumpsys)
            ?: Regex("""signingDetails.*?\b([0-9a-fA-F]{64})\b""").find(dumpsys)
            ?: return null
        return m.groupValues[1].lowercase()
    }

    /** 解析 `df -k /data` 输出的可用字节数；解析不到返回 -1 */
    fun parseDfFreeBytes(df: String): Long {
        val lines = df.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        for (line in lines.drop(1)) {
            val cols = line.split(Regex("\\s+"))
            // Filesystem 1K-blocks Used Available Use% Mounted
            if (cols.size >= 4) {
                val availKb = cols[3].toLongOrNull()
                if (availKb != null) return availKb * 1024
            }
        }
        return -1
    }
}

/** 局域网扫描网段计算（纯逻辑，可单测）：按 prefixLength 算，主机数设上限防扫爆 */
object Subnet {
    const val MAX_HOSTS = 1024

    /**
     * 返回要扫描的主机 IP 列表（不含网络地址与广播地址）。
     * 网段过大（如 /16）时只扫本机所在的那一段（以本机为中心截取 MAX_HOSTS 个），避免扫爆。
     */
    fun hosts(ip: String, prefixLength: Int, maxHosts: Int = MAX_HOSTS): List<String> {
        val ipLong = parseIpv4(ip) ?: return emptyList()
        val prefix = prefixLength.coerceIn(0, 32)
        val mask = if (prefix == 0) 0L else (0xFFFFFFFFL shl (32 - prefix)) and 0xFFFFFFFFL
        val network = ipLong and mask
        val broadcast = network or (mask.inv() and 0xFFFFFFFFL)
        var start = network + 1
        var end = broadcast - 1
        if (end - start + 1 > maxHosts) {
            // 以本机 IP 为中心截取一段
            start = maxOf(network + 1, ipLong - maxHosts / 2)
            end = minOf(broadcast - 1, start + maxHosts - 1)
            start = maxOf(network + 1, end - maxHosts + 1)
        }
        if (end < start) return emptyList()
        return (start..end).map { formatIpv4(it) }
    }

    fun parseIpv4(ip: String): Long? {
        val parts = ip.split('.')
        if (parts.size != 4) return null
        var v = 0L
        for (p in parts) {
            val n = p.toIntOrNull() ?: return null
            if (n !in 0..255) return null
            v = (v shl 8) or n.toLong()
        }
        return v
    }

    fun formatIpv4(v: Long): String =
        "${(v shr 24) and 0xFF}.${(v shr 16) and 0xFF}.${(v shr 8) and 0xFF}.${v and 0xFF}"
}

/** 端口输入解析（UI 与 Agent 共用）：逗号/空格/分号分隔，支持范围 5000-5010，范围长度设上限防扫爆 */
object PortParser {
    fun parse(text: String): List<Int> {
        val out = LinkedHashSet<Int>()
        text.split(',', ' ', '，', ';', '\n').forEach { part ->
            val t = part.trim()
            if (t.isEmpty()) return@forEach
            val dash = t.indexOf('-')
            if (dash > 0) {
                val a = t.substring(0, dash).trim().toIntOrNull()
                val b = t.substring(dash + 1).trim().toIntOrNull()
                if (a != null && b != null && a in 1..65535 && b >= a) {
                    for (p in a..minOf(b, a + 1000, 65535)) out.add(p)
                }
            } else {
                t.toIntOrNull()?.takeIf { it in 1..65535 }?.let { out.add(it) }
            }
        }
        return out.sorted()
    }
}
