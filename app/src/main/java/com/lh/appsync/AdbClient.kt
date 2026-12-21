package com.lh.appsync

import dadb.AdbKeyPair
import dadb.AdbStream
import dadb.Dadb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.source
import java.io.File
import java.io.IOException

/**
 * 用 dadb（纯 Kotlin ADB 客户端）连局域网设备，不需要 adb 二进制，也不需要 root。
 *
 * dadb 1.2.9 的 install()：成功返回 Unit，失败抛 IOException。
 * 前提：目标设备已 `adb tcpip 5555`（或已通过无线调试配对并连上随机端口）且在同一 WiFi。
 */
class AdbClient(private val keyPair: AdbKeyPair? = null) {

    // dadb 不传 keyPair 会读 ~/.android/adbkey（安卓上不可用）导致握手无响应，必须用本机生成的密钥对
    private fun make(host: String, port: Int, connectTimeout: Int, socketTimeout: Int) =
        Dadb.create(host, port, keyPair = keyPair, connectTimeout = connectTimeout, socketTimeout = socketTimeout)


    data class DeviceInfo(val model: String, val marketName: String, val androidVersion: String, val sdk: Int)

    /** 连接并握手，返回设备信息；失败抛异常 */
    suspend fun connect(host: String, port: Int = 5555): DeviceInfo =
        withContext(Dispatchers.IO) {
            val dadb = make(host, port, 8000, 15000)
            try {
                val model = dadb.shell("getprop ro.product.model").output.trim()
                val ver = dadb.shell("getprop ro.build.version.release").output.trim()
                val sdk = dadb.shell("getprop ro.build.version.sdk").output.trim().toIntOrNull() ?: 0
                // 销售名：MIUI/HyperOS 用 ro.product.marketname，其它 ROM 可能有 ro.product.odm.marketname
                val market = dadb.shell("getprop ro.product.marketname").output.trim()
                    .ifBlank { dadb.shell("getprop ro.product.odm.marketname").output.trim() }
                    .ifBlank { dadb.shell("getprop ro.product.brand").output.trim() + " " + model }
                DeviceInfo(model, market, ver, sdk)
            } finally {
                runCatching { dadb.close() }
            }
        }

    /**
     * 安装一组 APK（base + splits）。
     *
     * 单 APK：直接用 dadb.install（失败时异常文本就是 pm 的原始响应，能正确归类失败原因）。
     * 多 APK（split）：dadb 1.2.9 的 installMultiple 在 install-commit 失败时，
     *   把异常写成了 "failed to finalize session: $commitStream"（流对象的 toString），
     *   真实报错（如 INSTALL_FAILED_UPDATE_INCOMPATIBLE）被丢掉，导致上层无法弹窗提示。
     *   所以这里自己按 `cmd package install-create / install-write / install-commit` 走一遍，
     *   并读取每条命令的响应文本作为异常信息。
     */
    suspend fun install(host: String, port: Int, apks: List<File>, reinstall: Boolean = true) =
        withContext(Dispatchers.IO) {
            val dadb = make(host, port, 8000, 120000)
            try {
                val options: Array<String> = if (reinstall) arrayOf("-r") else emptyArray()
                if (apks.size == 1) {
                    dadb.install(apks[0], *options)
                } else if (dadb.supportsFeature("cmd")) {
                    installMultipleWithRealError(dadb, apks, options)
                } else {
                    // 极老设备兜底（minSdk 26 实际不会走到）
                    dadb.installMultiple(apks, *options)
                }
            } finally {
                runCatching { dadb.close() }
            }
        }

    /**
     * split APK 安装：等价于 dadb.installMultiple 的 cmd 流程，但保留 pm 的原始错误文本。
     * 所有失败统一抛 IOException("Install failed: <pm 输出>")，与 dadb 单 APK 的格式一致。
     */
    private fun installMultipleWithRealError(dadb: Dadb, apks: List<File>, options: Array<String>) {
        val totalBytes = apks.sumOf { it.length() }

        // 1) 创建安装会话：pm install-create -S <总字节> [-r]
        val createOut = dadb.execCmd("package", "install-create", "-S", totalBytes.toString(), *options)
            .use { it.source.readUtf8() }
        if (!createOut.startsWith("Success")) throw IOException("Install failed: ${createOut.trim()}")
        val sessionId = Regex("""\[(\w+)]""").find(createOut)?.groupValues?.get(1)
            ?: throw IOException("Install failed: 无法解析安装会话（$createOut）")

        // 2) 逐个把 APK 流式写入会话：pm install-write -S <大小> <会话ID> <分片名> -
        //    注意：-r 等选项只属于 install-create，不能再传给 install-write（dadb 原实现会多传一遍）
        var writeError: String? = null
        for (apk in apks) {
            if (writeError != null) break
            val resp = dadb.execCmd("package", "install-write", "-S", apk.length().toString(), sessionId, apk.name, "-")
                .use { stream: AdbStream ->
                    stream.sink.writeAll(apk.source())
                    stream.sink.flush()
                    stream.source.readUtf8()
                }
            if (!resp.startsWith("Success")) writeError = resp.trim()
        }

        // 3) 提交（写入出错则放弃会话），并读取提交结果文本
        val finalCmd = if (writeError == null) "install-commit" else "install-abandon"
        val finalOut = dadb.execCmd("package", finalCmd, sessionId).use { it.source.readUtf8() }.trim()
        if (writeError != null) throw IOException("Install failed: $writeError")
        if (!finalOut.startsWith("Success")) throw IOException("Install failed: $finalOut")
    }


    /** 卸载对方设备上的指定包（签名冲突时先卸再装） */
    suspend fun uninstall(host: String, port: Int, packageName: String) = withContext(Dispatchers.IO) {
        val dadb = make(host, port, 8000, 30000)
        try {
            dadb.uninstall(packageName)
        } finally {
            runCatching { dadb.close() }
        }
    }

    /** 拉取设备上全部第三方包 + 版本号（一条命令搞定） */
    suspend fun remotePackages(host: String, port: Int): Map<String, Long> = withContext(Dispatchers.IO) {
        val dadb = make(host, port, 8000, 20000)
        try {
            val out = dadb.shell("cmd package list packages -3 --show-versioncode").output
            DeviceCompare.parseRemotePackages(out)
        } finally { runCatching { dadb.close() } }
    }

    /** 查询对方某包在设备上的 APK 路径（base.apk + split APKs），一条命令 */
    suspend fun remoteApkPaths(host: String, port: Int, packageName: String): List<String> = withContext(Dispatchers.IO) {
        val dadb = make(host, port, 8000, 20000)
        try {
            val out = dadb.shell("pm path $packageName").output
            out.lineSequence().map { it.trim() }.filter { it.startsWith("package:") }
                .map { it.removePrefix("package:").trim() }.filter { it.isNotEmpty() }.toList()
        } finally { runCatching { dadb.close() } }
    }

    /** 从对方设备把 APK 文件逐个拉回来；返回本地文件（按 remotePaths 顺序） */
    suspend fun pullApks(host: String, port: Int, remotePaths: List<String>, localDir: File): List<File> =
        withContext(Dispatchers.IO) {
            if (remotePaths.isEmpty()) throw IOException("对方设备上找不到该应用的 APK")
            localDir.mkdirs()
            val dadb = make(host, port, 8000, 180000)
            try {
                remotePaths.mapIndexed { i, rp ->
                    val name = rp.substringAfterLast('/').ifBlank { "apk_$i.apk" }
                    // 多个文件同名（如 base.apk）时加序号避免覆盖
                    val local = File(localDir, if (i == 0) name else "${i}_$name")
                    dadb.pull(local, rp)
                    if (!local.exists() || local.length() == 0L) throw IOException("拉取失败：$rp")
                    local
                }
            } finally { runCatching { dadb.close() } }
        }
}