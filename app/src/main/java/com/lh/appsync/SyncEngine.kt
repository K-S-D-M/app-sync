package com.lh.appsync

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.UUID

/**
 * 同步编排层：扫应用 -> 拷 APK -> 逐设备 ADB 安装 -> 记历史。
 * 底层全部用现成库（dadb），这里只负责编排。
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

    /**
     * 停止标记。
     * 之前用“抛 CancellationException”来中止，但阻塞的 ADB socket 读写打断不了，
     * 而且异常会把已经装好的记录一起丢掉。现在改为：置位后在每个应用/设备开始前检查，
     * 跳出循环并把【已经完成的记录】正常返回给调用方写入历史。
     */
    // 停止标记与全局锁统一走 SyncCoordinator，UI / Agent 任一入口停止都生效
    fun requestStop() = SyncCoordinator.requestStop()
    fun clearStop() = SyncCoordinator.clearStop()
    fun isStopRequested(): Boolean = SyncCoordinator.isStopRequested()
    private val stopRequested: Boolean get() = SyncCoordinator.isStopRequested()

    suspend fun sync(
        apps: List<AppEntry>,
        devices: List<TargetDevice>,
        onProgress: (Progress) -> Unit = {},
        onFailure: (FailureNotice) -> Unit = {},
    ): List<SyncRecord> = withContext(Dispatchers.IO) {
        if (!SyncCoordinator.tryStart()) throw IllegalStateException("已有同步任务在进行中（UI 或 Agent）")
        try {
            syncLocked(apps, devices, onProgress, onFailure)
        } finally {
            SyncCoordinator.finish()
        }
    }

    private suspend fun syncLocked(
        apps: List<AppEntry>,
        devices: List<TargetDevice>,
        onProgress: (Progress) -> Unit,
        onFailure: (FailureNotice) -> Unit,
    ): List<SyncRecord> {
        AppLogger.i("Sync", "开始同步：${apps.size} 个应用 → ${devices.size} 台设备（${devices.joinToString { "${it.name} ${it.host}:${it.port}" }}）")
        val records = mutableListOf<SyncRecord>()
        val statuses = mutableMapOf<String, MutableMap<String, DeviceInstallStatus>>()
        apps.forEach { app ->
            statuses[app.packageName] = devices.associate { it.id to DeviceInstallStatus(it.id) }.toMutableMap()
        }

        // 每次都发射一份深拷贝快照：Progress 是 data class，如果多个 Progress 共享同一个可变 Map，
        // StateFlow 的判等会认为“没变化”而丢弃更新。
        fun snapshot(): Map<String, Map<String, DeviceInstallStatus>> = statuses.mapValues { it.value.toMap() }

        apps.forEachIndexed { ai, app ->
            if (stopRequested) return@forEachIndexed
            onProgress(Progress(ai, apps.size, 0, devices.size, app.label, "", snapshot()))

            // 1. 拷 APK（split 全拷）
            val extracted = try {
                ApkExtractor.extract(context, app.packageName)
            } catch (e: Exception) {
                devices.forEach { d ->
                    val msg = "提取 APK 失败: ${e.message ?: e.javaClass.simpleName}"
                    statuses[app.packageName]!![d.id] = DeviceInstallStatus(d.id, InstallState.FAILED, msg)
                    records.add(record(app, d, false, msg))
                }
                onProgress(Progress(ai, apps.size, 0, devices.size, app.label, "", snapshot()))
                return@forEachIndexed
            }

            // 2. 逐设备安装（每次安装前检查停止标记；当前正在装的这一项不会被打断，装完即停）
            devices.forEachIndexed { di, device ->
                if (stopRequested) return@forEachIndexed
                statuses[app.packageName]!![device.id] = DeviceInstallStatus(device.id, InstallState.INSTALLING)
                onProgress(Progress(ai, apps.size, di, devices.size, app.label, device.name, snapshot()))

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
                if (ok) AppLogger.i("Install", "${app.label}(${app.packageName}) → ${device.name}: 成功")
                else AppLogger.w("Install", "${app.label}(${app.packageName}) → ${device.name}: $msg" + (raw?.let { " [$it]" } ?: ""))
                onProgress(Progress(ai, apps.size, di, devices.size, app.label, device.name, snapshot()))
            }
            // 该应用在所有目标设备上已处理完：删掉 cacheDir/apk_export 下的临时拷贝，避免缓存长期累积
            runCatching { extracted.dir.deleteRecursively() }
            if (stopRequested) return@forEachIndexed
        }
        val okCount = records.count { it.success }
        AppLogger.i("Sync", "同步结束：成功 $okCount / ${records.size}" + if (stopRequested) "（已请求停止）" else "")
        onProgress(Progress(apps.size, apps.size, devices.size, devices.size, "", "", snapshot(), finished = true))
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