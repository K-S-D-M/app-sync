package com.lh.appsync.data

/**
 * 设备身份去重与同名区分。
 *
 * 同一台设备在不同网络下可能以不同地址被添加，产生多条记录。连接成功时记录的
 * Android ID 或序列号为稳定身份标识，据此合并重复记录；尚无稳定标识的旧记录
 * 不强行合并（避免误并同型号的不同设备），仅在界面标签上附地址尾段以便区分。
 */
object DeviceIdentity {

    /** 稳定身份键：优先 Android ID，其次序列号；两者皆为空时返回 null（无法判定同一设备） */
    fun identityKey(device: TargetDevice): String? = when {
        device.androidId.isNotBlank() -> "androidId:${device.androidId}"
        device.serial.isNotBlank() -> "serial:${device.serial}"
        else -> null
    }

    /** 两条记录是否可判定为同一台设备（稳定标识相同且非空） */
    fun isSameDevice(a: TargetDevice, b: TargetDevice): Boolean {
        val ka = identityKey(a) ?: return false
        return ka == identityKey(b)
    }

    /**
     * 合并同一设备的重复记录：保留最近连接的一条（地址最新），其余记录的非空
     * 元数据用于补齐保留项。无稳定标识的记录原样保留，顺序保持不变。
     */
    fun mergeDuplicates(devices: List<TargetDevice>): List<TargetDevice> {
        val groups = LinkedHashMap<String, MutableList<TargetDevice>>()
        val result = mutableListOf<TargetDevice>()
        for (device in devices) {
            val key = identityKey(device)
            if (key == null) {
                result.add(device)
            } else {
                groups.getOrPut(key) { mutableListOf() }.add(device)
            }
        }
        if (groups.values.all { it.size == 1 }) return devices
        val mergedByKey = groups.mapValues { (_, group) -> mergeGroup(group) }
        val emitted = mutableSetOf<String>()
        val out = mutableListOf<TargetDevice>()
        for (device in devices) {
            val key = identityKey(device)
            if (key == null) {
                out.add(device)
            } else if (emitted.add(key)) {
                out.add(mergedByKey.getValue(key))
            }
        }
        return out
    }

    private fun mergeGroup(group: List<TargetDevice>): TargetDevice {
        if (group.size == 1) return group.first()
        val keeper = group.maxWithOrNull(
            compareBy<TargetDevice> { it.lastConnected }.thenBy { it.lastSeen }
        ) ?: group.first()
        return keeper.copy(
            name = keeper.name.ifBlank { group.firstNotNullOfOrNull { it.name.takeIf { n -> n.isNotBlank() } } ?: keeper.name },
            model = keeper.model.ifBlank { group.firstNotNullOfOrNull { it.model.takeIf { m -> m.isNotBlank() } } ?: "" },
            marketName = keeper.marketName.ifBlank { group.firstNotNullOfOrNull { it.marketName.takeIf { m -> m.isNotBlank() } } ?: "" },
            androidVersion = keeper.androidVersion.ifBlank { group.firstNotNullOfOrNull { it.androidVersion.takeIf { v -> v.isNotBlank() } } ?: "" },
            androidId = keeper.androidId.ifBlank { group.firstNotNullOfOrNull { it.androidId.takeIf { v -> v.isNotBlank() } } ?: "" },
            serial = keeper.serial.ifBlank { group.firstNotNullOfOrNull { it.serial.takeIf { v -> v.isNotBlank() } } ?: "" },
            lastSeen = group.maxOf { it.lastSeen },
            lastConnected = group.maxOf { it.lastConnected },
            enabled = group.any { it.enabled }
        )
    }

    /**
     * 界面显示标签：名称在列表中唯一时直接使用名称；同名时附地址尾段区分
     * （例如「REDMI K90 Max · .105」），尾段仍相同则附末两段。
     */
    fun displayLabel(device: TargetDevice, all: List<TargetDevice>): String {
        val sameName = all.filter { it.name == device.name }
        if (sameName.size <= 1) return device.name
        val tail = addressTail(device.host, segments = 1)
        val sameTail = sameName.count { addressTail(it.host, segments = 1) == tail }
        val suffix = if (sameTail > 1) addressTail(device.host, segments = 2) else tail
        return "${device.name} · $suffix"
    }

    /** 取地址尾段：IPv4 取末段（segments=2 时取末两段）并以点号开头；非 IPv4 直接返回原地址 */
    private fun addressTail(host: String, segments: Int): String {
        val parts = host.trim().split('.')
        val isIpv4 = parts.size == 4 && parts.all { part -> part.toIntOrNull()?.let { it in 0..255 } == true }
        if (!isIpv4) return host
        return "." + parts.takeLast(segments).joinToString(".")
    }
}
