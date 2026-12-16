package com.lh.appsync

import dadb.AdbKeyPair
import dadb.Dadb
import dadb.InstallResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 用 dadb（纯 Kotlin ADB 客户端）连局域网设备，不需要 adb 二进制。
 *
 * 前提：目标设备已 `adb tcpip 5555` 并在同一 WiFi。
 * 注意：Android 重启后 adbd 不再监听 TCP，需重新 `adb tcpip 5555`。
 */
class AdbClient {

    data class DeviceInfo(
        val model: String,
        val androidVersion: String,
        val sdk: Int,
    )

    /** 连接并握手，返回设备信息；失败抛异常 */
    suspend fun connect(host: String, port: Int = 5555, keyPair: AdbKeyPair? = null): DeviceInfo =
        withContext(Dispatchers.IO) {
            val dadb = Dadb.create(host, port, keyPair = keyPair, connectTimeout = 8000, socketTimeout = 15000)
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
            val dadb = Dadb.create(host, port, connectTimeout = 8000, socketTimeout = 15000)
            try {
                val out = dadb.shell("dumpsys package $packageName | grep versionCode").output
                Regex("versionCode=(\\d+)").find(out)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
            } finally { runCatching { dadb.close() } }
        }

    /** 安装一组 APK（base + splits）；成功返回 true */
    suspend fun install(host: String, port: Int, apks: List<File>, reinstall: Boolean = true): InstallResult =
        withContext(Dispatchers.IO) {
            val dadb = Dadb.create(host, port, connectTimeout = 8000, socketTimeout = 60000)
            try {
                val options: Array<String> = if (reinstall) arrayOf("-r") else emptyArray()
                if (apks.size == 1) {
                    dadb.install(apks[0], *options)
                } else {
                    dadb.installMultiple(apks, *options)
                }
            } finally { runCatching { dadb.close() } }
        }

    /** 探活：设备是否可达且 adb 可用 */
    suspend fun ping(host: String, port: Int): Boolean = try {
        connect(host, port); true
    } catch (e: Exception) { false }
}
