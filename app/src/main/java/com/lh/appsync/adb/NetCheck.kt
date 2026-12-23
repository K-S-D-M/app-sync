package com.lh.appsync.adb

/** 纯 JVM 的网络判断工具（不依赖 Android 框架，便于单元测试） */
object NetCheck {

    /**
     * 判断是否为代理 TUN 常用的 fake-ip 假地址段。
     * Clash / FlClash / mihomo 等代理开启 TUN（虚拟网卡）模式时，默认把 198.18.0.0/15
     * 这个保留段当作 fake-ip 池，所有域名都会被解析成 198.18.x.x；
     * 局域网里的真实手机不会使用这个网段，扫到的 198.18.x.x 都不是真实设备。
     */
    fun isFakeIp(ip: String?): Boolean {
        val parts = ip?.trim()?.split('.') ?: return false
        if (parts.size != 4) return false
        val a = parts[0].toIntOrNull() ?: return false
        val b = parts[1].toIntOrNull() ?: return false
        return a == 198 && (b == 18 || b == 19)
    }
}
