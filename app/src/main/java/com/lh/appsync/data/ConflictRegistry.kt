package com.lh.appsync.data

/** 记录已确认的签名冲突（包名与设备 ID），用于显示卸载目标设备应用后重新安装的确认对话框 */
object ConflictRegistry {
    private val set = mutableSetOf<String>()
    private fun key(packageName: String, deviceId: String) = packageName + "|" + deviceId

    @Synchronized fun put(packageName: String, deviceId: String) {
        set.add(key(packageName, deviceId))
    }

    @Synchronized fun has(packageName: String, deviceId: String): Boolean = set.contains(key(packageName, deviceId))

    @Synchronized fun remove(packageName: String, deviceId: String) {
        set.remove(key(packageName, deviceId))
    }
}
