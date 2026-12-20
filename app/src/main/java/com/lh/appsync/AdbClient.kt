package com.lh.appsync

import dadb.AdbKeyPair
import dadb.Dadb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 用 dadb（纯 Kotlin ADB 客户端）连局域网设备，不需要 adb 二进制，也不需要 root。
 *
 * dadb 1.2.9 的 install()：成功返回 Unit，失败抛 IOException。
 * 前提：目标设备已 `adb tcpip 5555` 且在同一个 WiFi。
 */
class AdbClient(private val keyPair: AdbKeyPair? = null) {

    // dadb 不传 keyPair 会读 ~/.android/adbkey（安卓上不可用）导致握手无响应，必须用内置密钥对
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

    /** 查询目标设备上某包的 versionCode（未安装返回 0） */
    suspend fun installedVersionCode(host: String, port: Int, packageName: String): Long =
        withContext(Dispatchers.IO) {
            val dadb = make(host, port, 8000, 15000)
            try {
                val out = dadb.shell("dumpsys package $packageName | grep versionCode").output
                Regex("versionCode=(\\d+)").find(out)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
            } finally {
                runCatching { dadb.close() }
            }
        }

    /**
     * 安装一组 APK（base + splits）。
     * dadb 1.2.9：成功返回 Unit，失败抛 IOException（response 不以 "Success" 开头）。
     */
    suspend fun install(host: String, port: Int, apks: List<java.io.File>, reinstall: Boolean = true) =
        withContext(Dispatchers.IO) {
            val dadb = make(host, port, 8000, 120000)
            try {
                val options: Array<String> = if (reinstall) arrayOf("-r") else emptyArray()
                if (apks.size == 1) dadb.install(apks[0], *options)
                else dadb.installMultiple(apks, *options)
            } finally {
                runCatching { dadb.close() }
            }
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
    suspend fun pullApks(host: String, port: Int, remotePaths: List<String>, localDir: java.io.File): List<java.io.File> =
        withContext(Dispatchers.IO) {
            if (remotePaths.isEmpty()) throw java.io.IOException("对方设备上找不到该应用的 APK")
            localDir.mkdirs()
            val dadb = make(host, port, 8000, 180000)
            try {
                remotePaths.mapIndexed { i, rp ->
                    val name = rp.substringAfterLast('/').ifBlank { "apk_$i.apk" }
                    // 多个文件同名（如 base.apk）时加序号避免覆盖
                    val local = java.io.File(localDir, if (i == 0) name else "${i}_$name")
                    dadb.pull(local, rp)
                    if (!local.exists() || local.length() == 0L) throw java.io.IOException("拉取失败：$rp")
                    local
                }
            } finally { runCatching { dadb.close() } }
        }

    /** 探活：设备是否可达且 adb 可用 */
    suspend fun ping(host: String, port: Int): Boolean = try {
        connect(host, port); true
    } catch (e: Exception) { false }
}
