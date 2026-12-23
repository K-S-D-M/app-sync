package com.lh.appsync.data

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.util.LruCache
import com.lh.appsync.ui.AppFilter

/** 扫描本设备已安装应用，支持按系统应用、第三方应用或全部应用筛选 */
class AppScanner2(private val context: Context) {

    private val pm: PackageManager get() = context.packageManager
    private val iconCache = LruCache<String, android.graphics.drawable.Drawable>(128)

    fun scan(filter: AppFilter = AppFilter.THIRD_PARTY): List<AppEntry> {
        val result = mutableListOf<AppEntry>()
        val packages = pm.getInstalledApplications(PackageManager.GET_META_DATA)
        for (info in packages) {
            val isSystem = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0 ||
                (info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
            when (filter) {
                AppFilter.THIRD_PARTY -> if (isSystem) continue
                AppFilter.SYSTEM -> if (!isSystem) continue
                AppFilter.ALL -> { }
            }

            val pkgInfo = try {
                if (Build.VERSION.SDK_INT >= 33) {
                    pm.getPackageInfo(info.packageName, PackageManager.PackageInfoFlags.of(0))
                } else {
                    pm.getPackageInfo(info.packageName, 0)
                }
            } catch (e: Exception) {
                null
            } ?: continue

            val versionName = pkgInfo.versionName ?: ""
            val versionCode = if (Build.VERSION.SDK_INT >= 28) {
                pkgInfo.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                pkgInfo.versionCode.toLong()
            }
            val ai = pkgInfo.applicationInfo
            val paths = buildList {
                ai?.sourceDir?.let { add(it) }
                ai?.splitSourceDirs?.let { addAll(it) }
            }
            var totalBytes = 0L
            paths.forEach { p -> runCatching { java.io.File(p).length() }.getOrNull()?.let { totalBytes += it } }

            val icon = iconCache.get(info.packageName) ?: runCatching { info.loadIcon(pm) }.getOrNull()?.also {
                iconCache.put(info.packageName, it)
            }

            result.add(
                AppEntry(
                    packageName = info.packageName,
                    label = info.loadLabel(pm).toString(),
                    versionName = versionName,
                    versionCode = versionCode,
                    isSystem = isSystem,
                    apkPaths = paths,
                    totalBytes = totalBytes,
                    icon = icon,
                    lastUpdated = pkgInfo.lastUpdateTime
                )
            )
        }
        return result.sortedBy { it.label.lowercase() }
    }

    /**
     * 本设备同包名应用的标签与图标（供对比页中仅目标设备已安装的应用使用）：
     * 本设备已安装同包名应用（含系统应用）时，获取其图标；本设备未安装时返回 null，并保留默认图标。
     * 不为获取图标而拉回目标设备的 APK。
     */
    fun localLabelAndIcon(packageName: String): Pair<String, android.graphics.drawable.Drawable?>? {
        val info = runCatching { pm.getApplicationInfo(packageName, 0) }.getOrNull() ?: return null
        val label = runCatching { info.loadLabel(pm).toString() }.getOrDefault(packageName)
        val icon = iconCache.get(packageName)
            ?: runCatching { info.loadIcon(pm) }.getOrNull()?.also { iconCache.put(packageName, it) }
        return label to icon
    }
}
