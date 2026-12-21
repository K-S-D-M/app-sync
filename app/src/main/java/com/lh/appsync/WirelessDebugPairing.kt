package com.lh.appsync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.net.Socket
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * Android 11+ 的无线调试配对：
 *   1. 对方扫 QR（WIFI:T:ADB;S:<service>;P:<password>;;）后，
 *      对方会广播 mDNS 服务压缩在 adb-tls-pairing._tcp 里；
 *   2. 我们做 TLS 连接到 [service]/[pairing_port]，用 SPAKE2 协商；
 *   3. 协商成功后对方会广播 adb-tls-connect._tcp，端口即普通 adb 端口。
 *
 * 注：本文件只负责解析二维码文本 `WIFI:T:ADB;S:<service>;P:<password>;;`；
 * 真正的配对握手在 WirelessPairing.kt，SPAKE2 在 Spake2.java（自研纯 Java 实现，无 BouncyCastle 依赖）。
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
