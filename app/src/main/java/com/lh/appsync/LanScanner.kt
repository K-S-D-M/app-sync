package com.lh.appsync

import android.content.Context
import android.net.ConnectivityManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.Inet4Address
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

    /**
     * 取本机当前网络的 IPv4 地址（不是 127.0.0.1）。
     * 不用已废弃的 WifiManager.connectionInfo.ipAddress（部分 Android 11+ 机型会返回 0，
     * 且旧 API 在系统限制下需要定位权限）；改用 ConnectivityManager.getLinkProperties，
     * 官方推荐、无需任何定位权限。
     */
    fun localIp(context: Context): String? {
        return runCatching {
            val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return null
            val network = cm.activeNetwork ?: return null
            val props = cm.getLinkProperties(network) ?: return null
            props.linkAddresses
                .map { it.address }
                .filterIsInstance<Inet4Address>()
                .firstOrNull { !it.isLoopbackAddress && !it.isLinkLocalAddress }
                ?.hostAddress
        }.getOrNull()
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
