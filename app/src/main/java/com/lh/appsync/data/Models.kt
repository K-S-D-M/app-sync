package com.lh.appsync.data

import android.graphics.drawable.Drawable

/** 一台目标设备 */
data class TargetDevice(
    val id: String,
    val name: String,
    val host: String,
    val port: Int = 5555,
    val model: String = "",
    val marketName: String = "",
    val androidVersion: String = "",
    val lastSeen: Long = 0L,
    val lastConnected: Long = 0L,
    val enabled: Boolean = true,
    /** 稳定身份标识（连接成功时记录）：无线调试端口变化后，据此自动恢复连接 */
    val androidId: String = "",
    val serial: String = ""
)

/** 本设备上已安装的一个应用 */
data class AppEntry(
    val packageName: String,
    val label: String,
    val versionName: String,
    val versionCode: Long,
    val isSystem: Boolean,
    val apkPaths: List<String>,
    val totalBytes: Long,
    val icon: Drawable? = null,
    val lastUpdated: Long = 0L
)

/** 目标设备上的安装状态 */
enum class InstallState { PENDING, INSTALLING, SUCCESS, FAILED, SKIPPED }

data class DeviceInstallStatus(
    val deviceId: String,
    val state: InstallState = InstallState.PENDING,
    val message: String = "",
    val installedVersionCode: Long = 0L
)

/** 一次同步任务中的单个项目 */
data class SyncItem(
    val app: AppEntry,
    val statuses: Map<String, DeviceInstallStatus> = emptyMap()
)

/** 同步历史记录 */
data class SyncRecord(
    val id: String,
    val timestamp: Long,
    val deviceId: String,
    val deviceName: String,
    val packageName: String,
    val appLabel: String,
    val versionName: String,
    val versionCode: Long,
    val success: Boolean,
    val message: String
)

/** 同步会话 */
data class SyncSession(
    val id: String,
    val startedAt: Long,
    val items: List<SyncItem>,
    val deviceIds: List<String>
)
