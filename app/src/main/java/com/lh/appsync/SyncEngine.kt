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

    /** 一条需要弹窗/通知的安装失败记录 */
    data class FailureNotice(
        val appLabel: String,
        val packageName: String,
        val deviceId: String,
        val deviceName: String,
        val rawMessage: String,
        val info: InstallFailures.Info,
    )

    /** 是否需要向用户弹窗/发通知的失败类型（连接类只重试，不打扰） */
    fun needsNotice(kind: InstallFailures.Kind): Boolean =
        kind != InstallFailures.Kind.CONNECTION && kind != InstallFailures.Kind.OTHER

    /** 停止标记：onProgress 里收到停止后可抛出取消 */
    @Volatile
    private var stopRequested = false

    fun requestStop() { stopRequested = true }
    fun clearStop() { stopRequested = false }
    fun isStopRequested(): Boolean = stopRequested

    suspend fun sync(
        apps: List<AppEntry>,
        devices: List<TargetDevice>,
        onProgress: (Progress) -> Unit = {},
        onFailure: (FailureNotice) -> Unit = {},
    ): List<SyncRecord> = withContext(Dispatchers.IO) {
        stopRequested = false
        fun checkStop() {
            if (stopRequested) throw kotlinx.coroutines.CancellationException("已停止同步")
        }
        val records = mutableListOf<SyncRecord>()
        val statuses = mutableMapOf<String, MutableMap<String, DeviceInstallStatus>>()
        apps.forEach { app ->
            statuses[app.packageName] = devices.associate { it.id to DeviceInstallStatus(it.id) }.toMutableMap()
        }

        apps.forEachIndexed { ai, app ->
            onProgress(Progress(ai, apps.size, 0, devices.size, app.label, "", statuses)); checkStop()

            // 1. 拷 APK（split 全拷）
            val extracted = try {
                ApkExtractor.extract(context, app.packageName)
            } catch (e: Exception) {
                devices.forEach { d ->
                    val msg = "提取 APK 失败: ${e.message ?: e.javaClass.simpleName}"
                    statuses[app.packageName]!![d.id] = DeviceInstallStatus(d.id, InstallState.FAILED, msg)
                    records.add(record(app, d, false, msg))
                }
                onProgress(Progress(ai, apps.size, 0, devices.size, app.label, "", statuses)); checkStop()
                return@forEachIndexed
            }

            // 2. 逐设备安装
            devices.forEachIndexed { di, device ->
                onProgress(Progress(ai, apps.size, di, devices.size, app.label, device.name, statuses)); checkStop()

                var ok = false
                var msg: String
                var raw: String? = null
                try {
                    ok = installWithRetry(device.host, device.port, extracted.apkFiles)
                    msg = if (ok) "安装成功" else "安装失败"
                } catch (e: IOException) {
                    raw = e.message ?: "安装失败"
                    msg = InstallFailures.shortText(raw)
                } catch (e: Exception) {
                    raw = e.message ?: e.javaClass.simpleName
                    msg = "连接失败：" + raw
                }

                if (!ok) {
                    val info = InstallFailures.classify(raw)
                    if (needsNotice(info.kind)) {
                        android.util.Log.w("AppSync", "notice ${app.packageName} -> ${device.name}: ${info.title}")
                        if (info.kind == InstallFailures.Kind.SIGNATURE_MISMATCH) {
                            ConflictRegistry.put(app.packageName, device.id)
                        }
                        onFailure(
                            FailureNotice(
                                appLabel = app.label, packageName = app.packageName, deviceId = device.id,
                                deviceName = device.name, rawMessage = raw.orEmpty(), info = info,
                            )
                        )
                    }
                }

                statuses[app.packageName]!![device.id] = DeviceInstallStatus(
                    device.id,
                    if (ok) InstallState.SUCCESS else InstallState.FAILED,
                    msg,
                )
                records.add(record(app, device, ok, msg))
                onProgress(Progress(ai, apps.size, di, devices.size, app.label, device.name, statuses)); checkStop()
            }
        }
        onProgress(Progress(apps.size, apps.size, devices.size, devices.size, "", "", statuses, finished = true))
        records
    }

    /** 安装失败且属于连接类错误时重试一次（Broken pipe 多为上一条 adb 连接被对方关掉） */
    private suspend fun installWithRetry(host: String, port: Int, files: List<java.io.File>): Boolean {
        var last: Exception? = null
        repeat(2) { attempt ->
            try {
                adb.install(host, port, files)
                return true
            } catch (e: IOException) {
                last = e
                val kind = InstallFailures.classify(e.message).kind
                if (attempt == 0 && (kind == InstallFailures.Kind.CONNECTION || kind == InstallFailures.Kind.OTHER)) {
                    Thread.sleep(600)
                } else {
                    throw e
                }
            }
        }
        throw last ?: IOException("安装失败")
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
