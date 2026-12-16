package com.lh.appsync

import android.content.Context
import android.net.wifi.WifiManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * 局域网发现：扫描当前网段里开着 5555 的设备。
 * 只需 /24 段（Android 手机默认子网掩码就是 /24）。
 */
object LanScanner {

    data class FoundDevice(
        val ip: String,
        val port: Int = 5555,
        val isSelf: Boolean = false,
    )

    /** 取本机当前 WiFi 的 IPv4（不是 127.0.0.1） */
    fun localIp(context: Context): String? {
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return null
        @Suppress("DEPRECATION")
        val ip = wm.connectionInfo?.ipAddress ?: 0
        if (ip == 0) return null
        return "${ip and 0xff}.${(ip shr 8) and 0xff}.${(ip shr 16) and 0xff}.${(ip shr 24) and 0xff}"
    }

    /** 扫 /24：只探 TCP 5555，超时 350ms，线程池 64 并行 */
    suspend fun scan(context: Context, timeoutMs: Int = 350): List<FoundDevice> = withContext(Dispatchers.IO) {
        val me = localIp(context) ?: return@withContext emptyList()
        val prefix = me.substringBeforeLast('.')
        val found = ConcurrentLinkedQueue<FoundDevice>()
        val pool = java.util.concurrent.Executors.newFixedThreadPool(64)
        try {
            val latch = java.util.concurrent.CountDownLatch(254)
            for (i in 1..254) {
                pool.execute {
                    val ip = "$prefix.$i"
                    try {
                        Socket().use { s ->
                            s.soTimeout = timeoutMs
                            s.connect(InetSocketAddress(InetAddress.getByName(ip), 5555), timeoutMs)
                            found.add(FoundDevice(ip, 5555, ip == me))
                        }
                    } catch (_: Exception) { }
                    finally { latch.countDown() }
                }
            }
            latch.await()
        } finally {
            pool.shutdownNow()
        }
        found.sortedBy { it.ip }
    }
}
