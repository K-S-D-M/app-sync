package com.lh.appsync.adb

/**
 * Android 11 及以上版本的无线调试配对：
 *   1. 目标设备扫描二维码（WIFI:T:ADB;S:<service>;P:<password>;;）后，
 *      目标设备将通过 adb-tls-pairing._tcp 广播 mDNS 服务；
 *   2. 本设备与 [service]/[pairing_port] 建立 TLS 连接，并使用 SPAKE2 协商；
 *   3. 协商成功后，目标设备将广播 adb-tls-connect._tcp，其端口即普通 adb 连接端口。
 *
 * 注：本文件只负责解析二维码文本 `WIFI:T:ADB;S:<service>;P:<password>;;`；
 * 实际的配对握手位于 WirelessPairing.kt，SPAKE2 位于 Spake2.java（自行实现的纯 Java 版本，无 BouncyCastle 依赖）。
 */
object WirelessDebugQr {

    data class Payload(val serviceName: String, val password: String)

    /** 解析 `WIFI:T:ADB;S:xxx;P:yyy;;` */
    fun parse(qr: String): Payload? {
        if (!qr.startsWith("WIFI:")) return null
        val parts = qr.removePrefix("WIFI:").split(";").filter { it.contains(':') }
        val map = parts.associate { it.substringBefore(':') to it.substringAfter(':') }
        val t = map["T"] ?: return null
        if (t != "ADB") return null
        val s = map["S"] ?: return null
        val p = map["P"] ?: return null
        return Payload(s, p)
    }
}
