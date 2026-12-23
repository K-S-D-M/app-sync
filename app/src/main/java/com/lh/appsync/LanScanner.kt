package com.lh.appsync

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * 局域网发现：按网卡 prefixLength 扫当前 WiFi/以太网网段里开着指定 TCP 端口的设备（主机数设上限）。
 * 默认扫 5555（adb tcpip 端口），也可以指定无线调试的高位端口。
 *
 * 针对代理 TUN（Clash / FlClash / mihomo 等）做了两件事：
 * 1. 识别虚拟网卡：activeNetwork 带 TRANSPORT_VPN 或地址落在 198.18.0.0/15 fake-ip 段时标记 vpnActive，
 *    普通扫描直接放弃（否则扫的是 198.18.x.x 假地址），由界面弹窗提醒用户关闭代理；
 * 2. 尝试绕过：枚举非 VPN 的 WiFi/以太网底层网络，用它的真实 IP + Network.socketFactory 创建 Socket，
 *    让连接走真实网卡直连局域网（是否生效取决于代理 App 是否强制接管，关闭代理最稳）。
 */
object LanScanner {

    data class FoundDevice(
        val ip: String,
        val port: Int = 5555,
        val isSelf: Boolean = false,
        /** 是否为 WiFi 默认网关：连着对方手机热点时，网关就是对方手机本身 */
        val isGateway: Boolean = false,
        /** ADB 实际连接验证结果：null=未验证，true=可用，false=不可用 */
        val adbOk: Boolean? = null,
        /** 验证成功时读到的设备销售名（优先）或型号，空表示未取到 */
        val deviceName: String = "",
        val model: String = "",
        val marketName: String = "",
        val androidVersion: String = "",
    )

    /**
     * 当前网络环境快照（给设备页展示 + 决定是否弹出虚拟网卡提醒）。
     * @param activeIp activeNetwork 的 IPv4（开着 VPN 时通常是 198.18.x.x 假地址）
     * @param vpnActive 是否存在 VPN / 代理虚拟网卡
     * @param wifiIp 非 VPN 的 WiFi / 以太网底层网卡 IPv4（绕过时用它扫描）；没有则为 null
     * @param gateway 该 WiFi 网卡的默认网关（连接对方手机热点时 = 对方手机 IP）
     * @param hasWifi 是否找到了可用的 WiFi / 以太网底层网卡
     */
    data class NetInfo(
        val activeIp: String? = null,
        val vpnActive: Boolean = false,
        val wifiIp: String? = null,
        val gateway: String? = null,
        val hasWifi: Boolean = false,
    ) {
        /** 只有存在虚拟网卡、同时又能找到真实 WiFi/以太网网卡时，才提供“仍然扫描（尝试绕过）” */
        val canBypass: Boolean get() = vpnActive && wifiIp != null
    }

    /** 真实局域网底层网卡：网卡对象 + IPv4 + 网关 */
    private data class LanNet(val network: Network, val ip: String, val gateway: String?, val prefixLength: Int = 24)

    private fun cm(context: Context): ConnectivityManager? =
        context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    /** 取 LinkProperties 里的 IPv4；siteLocalOnly=true 时只接受 10/8、172.16/12、192.168/16 这类内网地址 */
    private fun ipv4Of(props: LinkProperties?, siteLocalOnly: Boolean): String? =
        props?.linkAddresses
            ?.map { it.address }
            ?.filterIsInstance<Inet4Address>()
            ?.firstOrNull { !it.isLoopbackAddress && !it.isLinkLocalAddress && (!siteLocalOnly || it.isSiteLocalAddress) }
            ?.hostAddress

    /** 真实网卡 IPv4 的前缀长度（子网掩码位数）；取不到默认 /24 */
    private fun prefixLengthOf(props: LinkProperties?): Int =
        props?.linkAddresses
            ?.firstOrNull {
                val a = it.address
                a is Inet4Address && !a.isLoopbackAddress && !a.isLinkLocalAddress && a.isSiteLocalAddress
            }?.prefixLength ?: 24

    /** 取默认路由的网关地址：连着对方热点时，它就是对方手机（热点主机）的 IP */
    private fun gatewayOf(props: LinkProperties?): String? =
        props?.routes
            ?.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }
            ?.gateway
            ?.hostAddress

    /**
     * 在所有网络里找非 VPN 的 WiFi（优先）/以太网网卡；没有则返回 null。
     * 说明：VPN 开启时 cm.allNetworks 仍会包含底层 WiFi 网卡，所以能拿到真实局域网地址与网关。
     */
    @Suppress("DEPRECATION") // allNetworks 在 API 35 标记为废弃，但仍是枚举底层网络（含 VPN 后面的真实 WiFi）最简单可靠的方式
    private fun findLanNetwork(context: Context): LanNet? {
        return runCatching {
            val c = cm(context) ?: return null
            c.allNetworks
                .mapNotNull { n ->
                    val caps = c.getNetworkCapabilities(n) ?: return@mapNotNull null
                    // VPN 虚拟网卡永远不作为扫描目标
                    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return@mapNotNull null
                    val isWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    val isEth = caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                    if (!isWifi && !isEth) return@mapNotNull null
                    val props = c.getLinkProperties(n) ?: return@mapNotNull null
                    // 只认内网私有地址，排除其它非局域网的 IPv4
                    val ip = ipv4Of(props, siteLocalOnly = true) ?: return@mapNotNull null
                    LanNet(n, ip, gatewayOf(props), prefixLengthOf(props)) to (if (isWifi) 1 else 0)
                }
                .sortedByDescending { it.second } // WiFi 排在以太网前面
                .firstOrNull()
                ?.first
        }.getOrNull()
    }

    /**
     * 读取当前网络环境：
     * - activeNetwork 带 VPN transport，或其 IPv4 落在 198.18.0.0/15 fake-ip 段 → vpnActive = true
     * - 额外枚举 WiFi/以太网底层网卡，拿到真实本机 IP 与默认网关（热点主机 IP）
     * 不读取 SSID / BSSID，因此不需要任何定位权限。
     */
    fun inspect(context: Context): NetInfo {
        return runCatching {
            val c = cm(context)
            val active = c?.activeNetwork
            val activeCaps = if (c != null && active != null) c.getNetworkCapabilities(active) else null
            val activeProps = if (c != null && active != null) c.getLinkProperties(active) else null
            val activeIp = ipv4Of(activeProps, siteLocalOnly = false)
            val activeIsVpn = activeCaps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
            val lan = findLanNetwork(context)
            NetInfo(
                activeIp = activeIp,
                vpnActive = activeIsVpn || NetCheck.isFakeIp(activeIp),
                wifiIp = lan?.ip,
                gateway = lan?.gateway,
                hasWifi = lan != null,
            )
        }.getOrElse { NetInfo() }
    }

    suspend fun scan(
        context: Context,
        ports: List<Int> = listOf(5555),
        timeoutMs: Int = 350,
        bypassVpn: Boolean = false,
    ): List<FoundDevice> = withContext(Dispatchers.IO) {
        val info = inspect(context)
        // 虚拟网卡还开着且用户没选“仍然扫描（绕过）”：直接不扫，由界面弹窗引导关闭代理
        if (info.vpnActive && !bypassVpn) return@withContext emptyList()
        // 只扫真实 WiFi/以太网网卡；移动数据或没连热点时没有可扫的局域网
        val lan = findLanNetwork(context) ?: return@withContext emptyList()
        val me = lan.ip
        // 按网卡真实 prefixLength 算网段（不再写死 /24），主机数上限防大网段扫爆
        val hosts = Subnet.hosts(me, lan.prefixLength)
        val cleanPorts = ports.filter { it in 1..65535 }.distinct().ifEmpty { listOf(5555) }
        val found = ConcurrentLinkedQueue<FoundDevice>()
        val pool = java.util.concurrent.Executors.newFixedThreadPool(96)
        try {
            val total = hosts.size * cleanPorts.size
            val latch = java.util.concurrent.CountDownLatch(total)
            for (ip in hosts) {
                for (p in cleanPorts) {
                    pool.execute {
                        try {
                            // 绕过关键：用 WiFi 网卡自己的 socketFactory 创建 Socket，让它走 wlan0 直连，
                            // 而不是走 VPN 的 TUN 虚拟网卡（不开 VPN 时普通 Socket 也一样）
                            val socket: Socket = if (bypassVpn || info.vpnActive) {
                                lan.network.socketFactory.createSocket()
                            } else Socket()
                            socket.use { s ->
                                s.soTimeout = timeoutMs
                                // 用字节数组构造 InetAddress：纯 IP 字面量不触发 DNS，避免被代理解析成 fake-ip
                                s.connect(InetSocketAddress(InetAddress.getByAddress(parseIpv4(ip)), p), timeoutMs)
                                found.add(FoundDevice(ip, p, ip == me, ip == lan.gateway))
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

    /** 把 "192.168.43.1" 这样的点分 IPv4 转成 4 字节数组 */
    private fun parseIpv4(ip: String): ByteArray =
        ip.split('.').map { it.toInt().toByte() }.toByteArray()

    /** 只保留 ADB 验证为可用的设备（供「一键添加全部可用」与单元测试复用） */
    fun availableDevices(devices: List<FoundDevice>): List<FoundDevice> =
        devices.filter { it.adbOk == true && !it.isSelf }
}