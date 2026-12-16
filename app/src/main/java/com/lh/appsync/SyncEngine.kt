package com.lh.appsync

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.UUID

/**
 * 同步编排层：扫应用 -> 拷 APK -> 逐设备 ADB 安装 -> 记历史。
 * 这是整个项目唯一「自研」的部分，底层全部用现成库。
 */
class SyncEngine(
    private val context: Context,
    private val adb: AdbClient = AdbClient(AdbKeyAssets.keyPair(context)),
) {

    data class Progress(
        val appIndex: Int = 0,
        val appTotal: Int = 0,
        val deviceIndex: Int = 0,
        val deviceTotal: Int = 0,
        val currentApp: String = "",
        val currentDevice: String = "",
        val statuses: Map<String, Map<String, DeviceInstallStatus>> = emptyMap(),
        val finished: Boolean = false,
    )

    suspend fun sync(
        apps: List<AppEntry>,
        devices: List<TargetDevice>,
        onProgress: (Progress) -> Unit = {},
    ): List<SyncRecord> = withContext(Dispatchers.IO) {
        val records = mutableListOf<SyncRecord>()
        val statuses = mutableMapOf<String, MutableMap<String, DeviceInstallStatus>>()
        apps.forEach { app ->
            statuses[app.packageName] = devices.associate { it.id to DeviceInstallStatus(it.id) }.toMutableMap()
        }

        apps.forEachIndexed { ai, app ->
            onProgress(Progress(ai, apps.size, 0, devices.size, app.label, "", statuses))

            // 1. 拷 APK（split 全拷）
            val extracted = try {
                ApkExtractor.extract(context, app.packageName)
            } catch (e: Exception) {
                devices.forEach { d ->
                    val msg = "提取 APK 失败: ${e.message ?: e.javaClass.simpleName}"
                    statuses[app.packageName]!![d.id] = DeviceInstallStatus(d.id, InstallState.FAILED, msg)
                    records.add(record(app, d, false, msg))
                }
                onProgress(Progress(ai, apps.size, 0, devices.size, app.label, "", statuses))
                return@forEachIndexed
            }

            // 2. 逐设备安装
            devices.forEachIndexed { di, device ->
                onProgress(Progress(ai, apps.size, di, devices.size, app.label, device.name, statuses))

                var ok = false
                var msg: String
                try {
                    adb.install(device.host, device.port, extracted.apkFiles)
                    ok = true
                    msg = "安装成功"
                } catch (e: IOException) {
                    msg = e.message ?: "安装失败"
                } catch (e: Exception) {
                    msg = "连接失败: ${e.message ?: e.javaClass.simpleName}"
                }

                statuses[app.packageName]!![device.id] = DeviceInstallStatus(
                    device.id,
                    if (ok) InstallState.SUCCESS else InstallState.FAILED,
                    msg,
                )
                records.add(record(app, device, ok, msg))
                onProgress(Progress(ai, apps.size, di, devices.size, app.label, device.name, statuses))
            }
        }
        onProgress(Progress(apps.size, apps.size, devices.size, devices.size, "", "", statuses, finished = true))
        records
    }

    private fun record(app: AppEntry, device: TargetDevice, ok: Boolean, msg: String) = SyncRecord(
        id = UUID.randomUUID().toString(),
        timestamp = System.currentTimeMillis(),
        deviceId = device.id,
        deviceName = device.name,
        packageName = app.packageName,
        appLabel = app.label,
        versionName = app.versionName,
        versionCode = app.versionCode,
        success = ok,
        message = msg,
    )
}
