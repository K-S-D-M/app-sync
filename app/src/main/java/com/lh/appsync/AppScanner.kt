package com.lh.appsync

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.util.LruCache

/** 扫描主设备已安装的应用（默认仅第三方） */
class AppScanner(private val context: Context) {

    private val pm: PackageManager get() = context.packageManager
    private val iconCache = LruCache<String, android.graphics.drawable.Drawable>(64)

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

            // APK 路径与体积（size 用于 UI 显示）
            val ai = pkgInfo.applicationInfo
            val paths = buildList {
                ai?.sourceDir?.let { add(it) }
                ai?.splitSourceDirs?.let { addAll(it) }
            }
            var totalBytes = 0L
            paths.forEach { p -> runCatching { java.io.File(p).length() }.getOrNull()?.let { totalBytes += it } }

            // 图标：优先从缓存取，加载失败不阻塞列表
            val icon = iconCache.get(info.packageName) ?: runCatching { info.loadIcon(pm) }.getOrNull()?.also {
                iconCache.put(info.packageName, it)
            }

            result.add(AppEntry(
                packageName = info.packageName,
                label = info.loadLabel(pm).toString(),
                versionName = versionName,
                versionCode = versionCode,
                isSystem = isSystem,
                apkPaths = paths,
                totalBytes = totalBytes,
                icon = icon,
                lastUpdated = pkgInfo.lastUpdateTime,
            ))
        }
        return result.sortedBy { it.label.lowercase() }
    }
}
