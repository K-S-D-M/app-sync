package com.lh.appsync.sync

import android.content.Context
import com.lh.appsync.R
import com.lh.appsync.adb.AdbClient
import com.lh.appsync.adb.AdbKeyAssets
import com.lh.appsync.data.AppEntry
import com.lh.appsync.data.AppLogger
import com.lh.appsync.data.ConflictRegistry
import com.lh.appsync.data.DeviceInstallStatus
import com.lh.appsync.data.InstallFailures
import com.lh.appsync.data.InstallState
import com.lh.appsync.data.L10n
import com.lh.appsync.data.SyncRecord
import com.lh.appsync.data.TargetDevice
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * 同步编排层：预检 -> 获取 APK（优先免复制直传）-> 多设备并发安装（2 路）-> 记录历史。
 * 与 UI、Agent 共用 SyncCoordinator 全局锁；停止操作将关闭当前 ADB 连接以中断传输，
 * 已完成记录正常返回。
 */
class SyncEngine(
    private val context: Context,
    private val adb: AdbClient = AdbClient(AdbKeyAssets.keyPairOrNull(context))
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
        /** 当前传输的字节进度（并发时显示最近更新的一路传输进度） */
        val bytes: ByteProgress? = null,
        val transferLabel: String = ""
    )

    /** 一条需要通过对话框或通知提示的安装失败记录 */
    data class FailureNotice(
        val appLabel: String,
        val packageName: String,
        val deviceId: String,
        val deviceName: String,
        val rawMessage: String,
        val info: InstallFailures.Info,
        /** true 表示拉回至本机时安装失败（冲突处理为卸载本机版本）；false 表示推送至目标设备 */
        val isPull: Boolean = false
    )

    fun needsNotice(kind: InstallFailures.Kind): Boolean = kind != InstallFailures.Kind.CONNECTION && kind != InstallFailures.Kind.OTHER

    // 停止标记与全局锁统一由 SyncCoordinator 管理，UI 或 Agent 任一入口发起停止均可生效
    fun requestStop() = SyncCoordinator.requestStop()
    fun clearStop() = SyncCoordinator.clearStop()
    fun isStopRequested(): Boolean = SyncCoordinator.isStopRequested()
    private val stopRequested: Boolean get() = SyncCoordinator.isStopRequested()

    /**
     * @param deviceApps 可选：每台设备仅推送指定包名集合中的应用（供待同步功能使用）；为 null 时，向全部设备推送全部应用
     */
    suspend fun sync(
        apps: List<AppEntry>,
        devices: List<TargetDevice>,
        deviceApps: Map<String, Set<String>>? = null,
        onProgress: (Progress) -> Unit = {},
        onFailure: (FailureNotice) -> Unit = {}
    ): List<SyncRecord> = withContext(Dispatchers.IO) {
        if (!SyncCoordinator.tryStart()) throw IllegalStateException(L10n.get(R.string.sync_sync_already_running))
        try {
            syncLocked(apps, devices, deviceApps, onProgress, onFailure)
        } finally {
            SyncCoordinator.finish()
        }
    }

    private suspend fun syncLocked(
        apps: List<AppEntry>,
        devices: List<TargetDevice>,
        deviceApps: Map<String, Set<String>>?,
        onProgress: (Progress) -> Unit,
        onFailure: (FailureNotice) -> Unit
    ): List<SyncRecord> {
        AppLogger.i("Sync", "同步已开始：${apps.size} 个应用 → ${devices.size} 台设备")
        val records = java.util.Collections.synchronizedList(mutableListOf<SyncRecord>())
        val statuses = mutableMapOf<String, MutableMap<String, DeviceInstallStatus>>()
        apps.forEach { app ->
            statuses[app.packageName] = devices.associate { it.id to DeviceInstallStatus(it.id) }.toMutableMap()
        }
        val lock = Any()
        fun snapshot(): Map<String, Map<String, DeviceInstallStatus>> = synchronized(lock) { statuses.mapValues { it.value.toMap() } }
        fun setStatus(pkg: String, st: DeviceInstallStatus) {
            synchronized(lock) { statuses[pkg]?.set(st.deviceId, st) }
        }

        // 预检：并行获取每台设备的版本表、ABI、剩余空间与签名；失败时不阻断（remote 为 null 时直接推送）
        val pkgNames = apps.map { it.packageName }
        val remotes: Map<String, Preflight.RemoteInfo?> = coroutineScope {
            devices.map { d -> async { d.id to adb.preflight(d.host, d.port, pkgNames) } }.awaitAll().toMap()
        }
        val localSigners = apps.associate { it.packageName to ApkExtractor.localSignerDigest(context, it.packageName) }

        var lastByteEmit = 0L
        fun emitBytes(ai: Int, app: AppEntry, device: TargetDevice, bytes: ByteProgress) {
            val now = System.currentTimeMillis()
            synchronized(lock) {
                if (now - lastByteEmit < 200 && bytes.phase == TransferPhase.SENDING) return
                lastByteEmit = now
            }
            onProgress(
                Progress(
                    ai, apps.size, 0, devices.size, app.label, device.name, snapshot(),
                    bytes = bytes, transferLabel = "${app.label} → ${device.name}"
                )
            )
        }

        apps.forEachIndexed { ai, app ->
            if (stopRequested) return@forEachIndexed
            val targets = devices.filter { d ->
                deviceApps == null || app.packageName in (deviceApps[d.id] ?: emptySet())
            }
            if (targets.isEmpty()) return@forEachIndexed
            onProgress(Progress(ai, apps.size, 0, devices.size, app.label, "", snapshot()))

            // 预检判定：版本相同或更高、ABI 不符或空间不足的设备直接跳过并标注原因
            val toInstall = mutableListOf<TargetDevice>()
            for (device in targets) {
                val splitNames = app.apkPaths.map { it.substringAfterLast('/') }
                val result = Preflight.check(
                    app.packageName,
                    app.versionCode,
                    app.totalBytes,
                    splitNames,
                    localSigners[app.packageName],
                    remotes[device.id]
                )
                if (result.decision == Preflight.Decision.PROCEED) {
                    result.warnings.forEach { AppLogger.w("Preflight", "${app.label} → ${device.name}：$it") }
                    toInstall.add(device)
                } else {
                    setStatus(app.packageName, DeviceInstallStatus(device.id, InstallState.SKIPPED, result.message))
                    AppLogger.i("Preflight", "${app.label} → ${device.name}：${result.message}")
                }
            }
            onProgress(Progress(ai, apps.size, 0, devices.size, app.label, "", snapshot()))
            if (toInstall.isEmpty()) return@forEachIndexed

            val extracted = try {
                ApkExtractor.extract(context, app.packageName)
            } catch (e: Exception) {
                toInstall.forEach { d ->
                    val msg = L10n.get(R.string.sync_extract_apk_failed, e.message ?: e.javaClass.simpleName)
                    setStatus(app.packageName, DeviceInstallStatus(d.id, InstallState.FAILED, msg))
                    records.add(record(app, d, false, msg))
                }
                onProgress(Progress(ai, apps.size, 0, devices.size, app.label, "", snapshot()))
                return@forEachIndexed
            }

            // 以 2 路并发向多台设备安装
            try {
                coroutineScope {
                    val sem = Semaphore(2)
                    toInstall.map { device ->
                        async(Dispatchers.IO) {
                            sem.withPermit {
                                if (stopRequested) return@withPermit
                                setStatus(app.packageName, DeviceInstallStatus(device.id, InstallState.INSTALLING))
                                onProgress(Progress(ai, apps.size, 0, devices.size, app.label, device.name, snapshot()))
                                var ok = false
                                var msg: String
                                var raw: String? = null
                                try {
                                    ok = installWithRetry(device, extracted.apkFiles) { bytes ->
                                        emitBytes(ai, app, device, bytes)
                                    }
                                    msg = if (ok) L10n.get(R.string.sync_install_success) else L10n.get(R.string.sync_install_failed)
                                } catch (e: IOException) {
                                    raw = e.message ?: L10n.get(R.string.sync_install_failed)
                                    msg = if (stopRequested) L10n.get(R.string.sync_stopped) else InstallFailures.shortText(raw)
                                } catch (e: Exception) {
                                    raw = e.message ?: e.javaClass.simpleName
                                    msg = if (stopRequested) L10n.get(R.string.sync_stopped) else L10n.get(R.string.sync_connection_failed_detail, raw)
                                }
                                if (!ok && !stopRequested) {
                                    val info = InstallFailures.classify(raw)
                                    if (needsNotice(info.kind)) {
                                        if (info.kind == InstallFailures.Kind.SIGNATURE_MISMATCH) {
                                            ConflictRegistry.put(app.packageName, device.id)
                                        }
                                        onFailure(
                                            FailureNotice(
                                                app.label,
                                                app.packageName,
                                                device.id,
                                                device.name,
                                                raw.orEmpty(),
                                                info
                                            )
                                        )
                                    }
                                }
                                setStatus(
                                    app.packageName,
                                    DeviceInstallStatus(
                                        device.id,
                                        if (ok) InstallState.SUCCESS else InstallState.FAILED,
                                        msg
                                    )
                                )
                                records.add(record(app, device, ok, msg))
                                if (ok) {
                                    AppLogger.i("Install", "${app.label} → ${device.name}：安装成功")
                                } else {
                                    AppLogger.w("Install", "${app.label} → ${device.name}：$msg")
                                }
                                onProgress(Progress(ai, apps.size, 0, devices.size, app.label, device.name, snapshot()))
                            }
                        }
                    }.awaitAll()
                }
            } finally {
                extracted.cleanup()
            }
        }
        val okCount = records.count { it.success }
        AppLogger.i("Sync", "同步已结束：成功 $okCount / ${records.size}" + if (stopRequested) "（已请求停止）" else "")
        onProgress(Progress(apps.size, apps.size, devices.size, devices.size, "", "", snapshot(), finished = true))
        return records.toList()
    }

    /** 连接类错误重试一次；停止后不再重试 */
    private suspend fun installWithRetry(
        device: TargetDevice,
        files: List<java.io.File>,
        onBytes: (ByteProgress) -> Unit
    ): Boolean {
        var last: Exception? = null
        repeat(2) { attempt ->
            try {
                adb.install(device.host, device.port, files, onProgress = onBytes)
                return true
            } catch (e: IOException) {
                last = e
                val kind = InstallFailures.classify(e.message).kind
                if (attempt == 0 &&
                    !stopRequested &&
                    (kind == InstallFailures.Kind.CONNECTION || kind == InstallFailures.Kind.OTHER)
                ) {
                    Thread.sleep(600)
                } else {
                    throw e
                }
            }
        }
        throw last ?: IOException(L10n.get(R.string.sync_install_failed))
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
        message = msg
    )
}
