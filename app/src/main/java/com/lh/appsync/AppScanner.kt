package com.lh.appsync

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build

/** 扫描主设备已安装的应用（仅第三方应用） */
class AppScanner(private val context: Context) {

    private val pm: PackageManager get() = context.packageManager

    fun scan(includeSystem: Boolean = false): List<AppEntry> {
        val result = mutableListOf<AppEntry>()
        val packages = pm.getInstalledApplications(PackageManager.GET_META_DATA)
        for (info in packages) {
            val isSystem = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            if (isSystem && !includeSystem) continue

            val pkgInfo = try {
                if (Build.VERSION.SDK_INT >= 33) {
                    pm.getPackageInfo(info.packageName, PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong()))
                } else {
                    pm.getPackageInfo(info.packageName, 0)
                }
            } catch (e: Exception) { null } ?: continue

            val versionName = pkgInfo.versionName ?: ""
            val versionCode = if (Build.VERSION.SDK_INT >= 28) pkgInfo.longVersionCode else @Suppress("DEPRECATION") pkgInfo.versionCode.toLong()
            val apkPaths = try { pm.getPackageInfo(info.packageName, 0).applicationInfo?.sourceDir?.let { listOf(it) } ?: emptyList() } catch (e: Exception) { emptyList() }

            result.add(AppEntry(
                packageName = info.packageName,
                label = info.loadLabel(pm).toString(),
                versionName = versionName,
                versionCode = versionCode,
                isSystem = isSystem,
                apkPaths = apkPaths,
                totalBytes = 0,
                icon = null,
                lastUpdated = pkgInfo.lastUpdateTime,
            ))
        }
        return result.sortedBy { it.label.lowercase() }
    }
}
