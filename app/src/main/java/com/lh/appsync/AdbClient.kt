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


    data class DeviceInfo(val model: String, val androidVersion: String, val sdk: Int)

    /** 连接并握手，返回设备信息；失败抛异常 */
    suspend fun connect(host: String, port: Int = 5555): DeviceInfo =
        withContext(Dispatchers.IO) {
            val dadb = make(host, port, 8000, 15000)
            try {
                val model = dadb.shell("getprop ro.product.model").output.trim()
                val ver = dadb.shell("getprop ro.build.version.release").output.trim()
                val sdk = dadb.shell("getprop ro.build.version.sdk").output.trim().toIntOrNull() ?: 0
                DeviceInfo(model, ver, sdk)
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


    /** 拉取设备上全部第三方包 + 版本号（一条命令搞定） */
    suspend fun remotePackages(host: String, port: Int): Map<String, Long> = withContext(Dispatchers.IO) {
        val dadb = make(host, port, 8000, 20000)
        try {
            val out = dadb.shell("cmd package list packages -3 --show-versioncode").output
            DeviceCompare.parseRemotePackages(out)
        } finally { runCatching { dadb.close() } }
    }

    /** 探活：设备是否可达且 adb 可用 */
    suspend fun ping(host: String, port: Int): Boolean = try {
        connect(host, port); true
    } catch (e: Exception) { false }
}
