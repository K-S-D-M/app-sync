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
 * 局域网发现：扫当前 /24 网段里开着指定 TCP 端口的设备。
 * 默认扫 5555（adb tcpip 端口），也可以指定无线调试的高位端口。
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

    suspend fun scan(
        context: Context,
        ports: List<Int> = listOf(5555),
        timeoutMs: Int = 350,
    ): List<FoundDevice> = withContext(Dispatchers.IO) {
        val me = localIp(context) ?: return@withContext emptyList()
        val prefix = me.substringBeforeLast('.')
        val cleanPorts = ports.filter { it in 1..65535 }.distinct().ifEmpty { listOf(5555) }
        val found = ConcurrentLinkedQueue<FoundDevice>()
        val pool = java.util.concurrent.Executors.newFixedThreadPool(96)
        try {
            val total = 254 * cleanPorts.size
            val latch = java.util.concurrent.CountDownLatch(total)
            for (ipSuffix in 1..254) {
                val ip = "$prefix.$ipSuffix"
                for (p in cleanPorts) {
                    pool.execute {
                        try {
                            Socket().use { s ->
                                s.soTimeout = timeoutMs
                                s.connect(InetSocketAddress(InetAddress.getByName(ip), p), timeoutMs)
                                found.add(FoundDevice(ip, p, ip == me))
                            }
                        } catch (_: Exception) { }
                        finally { latch.countDown() }
                    }
                }
            }
            latch.await()
        } finally {
            pool.shutdownNow()
        }
        found.sortedWith(compareBy({ it.ip }, { it.port }))
    }
}
