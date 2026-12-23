package com.lh.appsync.data

/** 记录已确认的签名冲突（包名|设备ID），用于弹窗给「卸载对方后重装」按钮 */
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
