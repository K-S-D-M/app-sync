package com.lh.appsync.data

/**
 * 对比本设备与目标设备的应用版本。
 *
 * 目标设备版本数据通过一条命令获取：
 *   adb shell cmd package list packages -3 --user <id> --show-versioncode（逐个用户查询，含工作资料与双开）
 *   输出形如：package:com.example versionCode:123
 */
object DeviceCompare {

    enum class DiffKind {
        LOCAL_NEWER, // 本设备版本较新 -> 可推送
        REMOTE_NEWER, // 目标设备版本较新 -> 仅显示，不执行拉回
        SAME, // 版本相同
        ONLY_LOCAL, // 仅本设备已安装
        ONLY_REMOTE // 仅目标设备已安装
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

    /** 解析 `pm list users` 输出中的用户 ID（含工作资料、双开等次要用户）；解析失败时仅返回主用户 0 */
    fun parseUsers(raw: String): List<Int> {
        val ids = Regex("""UserInfo\{(\d+):""").findAll(raw).map { it.groupValues[1].toInt() }.distinct().toList()
        return if (0 in ids) ids else listOf(0) + ids
    }

    /** 对比本设备应用列表（已过滤）与目标设备的包名至版本映射 */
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
