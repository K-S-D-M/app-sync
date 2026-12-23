package com.lh.appsync.data

/**
 * 对比本机与对方设备的应用版本。
 *
 * 对方版本数据来自一条命令：
 *   adb shell cmd package list packages -3 --show-versioncode
 *   输出形如：package:com.example versionCode:123
 */
object DeviceCompare {

    enum class DiffKind {
        LOCAL_NEWER, // 本机更新 -> 可推送
        REMOTE_NEWER, // 对方更新 -> 只显示，不反向拉
        SAME, // 版本相同
        ONLY_LOCAL, // 仅本机有
        ONLY_REMOTE // 仅对方有
    }

    data class CompareItem(
        val packageName: String,
        val label: String,
        val localVersionName: String,
        val localVersionCode: Long,
        val remoteVersionCode: Long,
        val kind: DiffKind,
        val icon: android.graphics.drawable.Drawable? = null
    )

    /** 解析 `package:xxx versionCode:nnn` 多行输出 */
    fun parseRemotePackages(raw: String): Map<String, Long> {
        val map = LinkedHashMap<String, Long>()
        raw.lineSequence().forEach { line ->
            val m = Regex("""package:(\S+)\s+versionCode:(\d+)""").find(line)
            if (m != null) map[m.groupValues[1]] = m.groupValues[2].toLong()
        }
        return map
    }

    /** 对比本机 apps（已过滤）与对方包名->版本映射 */
    fun compare(local: List<AppEntry>, remote: Map<String, Long>): List<CompareItem> {
        val localMap = local.associateBy { it.packageName }
        val out = mutableListOf<CompareItem>()

        local.forEach { app ->
            val rv = remote[app.packageName]
            val kind = when {
                rv == null -> DiffKind.ONLY_LOCAL
                app.versionCode > rv -> DiffKind.LOCAL_NEWER
                app.versionCode < rv -> DiffKind.REMOTE_NEWER
                else -> DiffKind.SAME
            }
            out.add(
                CompareItem(
                    app.packageName,
                    app.label,
                    app.versionName,
                    app.versionCode,
                    rv ?: -1L,
                    kind,
                    app.icon
                )
            )
        }
        remote.forEach { (pkg, rv) ->
            if (pkg !in localMap) out.add(CompareItem(pkg, pkg, "", -1L, rv, DiffKind.ONLY_REMOTE))
        }
        return out.sortedWith(compareBy({ it.kind.ordinal }, { it.label.lowercase() }))
    }
}
