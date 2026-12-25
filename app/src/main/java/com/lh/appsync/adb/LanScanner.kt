package com.lh.appsync.adb

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import com.lh.appsync.data.AppLogger
import com.lh.appsync.sync.Subnet
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 局域网发现：按网卡 prefixLength 扫描当前 Wi-Fi 或以太网网段中开放指定 TCP 端口的设备（主机数量设有上限）。
 * 默认扫描 5555（adb tcpip 端口），亦可指定无线调试的高位端口。
 *
 * 针对代理 TUN（Clash、FlClash、mihomo 等）采取以下两项措施：
 * 1. 识别虚拟网卡：activeNetwork 包含 TRANSPORT_VPN，或地址位于 198.18.0.0/15 fake-ip 段时，标记 vpnActive，
 *    直接放弃普通扫描（否则扫描对象为 198.18.x.x 虚假地址），由界面显示对话框提醒用户关闭代理；
 * 2. 尝试绕过：枚举非 VPN 的 Wi-Fi 或以太网底层网络，使用其真实 IP + Network.socketFactory 创建 Socket，
 *    使连接经真实网卡直连局域网（是否生效取决于代理应用是否强制接管；关闭代理最为可靠）。
 */
object LanScanner {

    data class FoundDevice(
        val ip: String,
        val port: Int = 5555,
        val isSelf: Boolean = false,
        /** 是否为 Wi-Fi 默认网关：连接目标设备热点时，网关即目标设备本身 */
        val isGateway: Boolean = false,
        /** ADB 实际连接验证结果：null=未验证，true=可用，false=不可用 */
        val adbOk: Boolean? = null,
        /** 验证成功时读取的设备销售名称（优先）或型号，为空表示未获取到 */
        val deviceName: String = "",
        val model: String = "",
        val marketName: String = "",
        val androidVersion: String = "",
        /** 验证成功时读取的稳定身份标识，用于同一设备多地址去重 */
        val androidId: String = "",
        val serial: String = ""
    )

    /**
     * 当前网络环境快照（供设备页展示，并用于决定是否显示虚拟网卡提醒）。
     * @param activeIp activeNetwork 的 IPv4（VPN 开启时通常为 198.18.x.x 虚假地址）
     * @param vpnActive 是否存在 VPN / 代理虚拟网卡
     * @param wifiIp 非 VPN 的 Wi-Fi 或以太网底层网卡 IPv4（绕过时使用该地址扫描）；不存在时为 null
     * @param gateway 该 Wi-Fi 网卡的默认网关（连接目标设备热点时即目标设备 IP）
     * @param hasWifi 是否已找到可用的 Wi-Fi 或以太网底层网卡
     */
    data class NetInfo(
        val activeIp: String? = null,
        val vpnActive: Boolean = false,
        val wifiIp: String? = null,
        val gateway: String? = null,
        val hasWifi: Boolean = false
    ) {
        /** 仅当存在虚拟网卡且能够找到真实 Wi-Fi 或以太网网卡时，才提供“仍然扫描（尝试绕过）” */
        val canBypass: Boolean get() = vpnActive && wifiIp != null
    }

    /** 真实局域网底层网卡：网卡对象（接口枚举回退时为 null）+ IPv4 + 网关 + 接口名 */
    private data class LanNet(
        val network: Network?,
        val ip: String,
        val gateway: String?,
        val prefixLength: Int = 24,
        val interfaceName: String = ""
    )

    private fun cm(context: Context): ConnectivityManager? = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    /** 获取 LinkProperties 中的 IPv4；siteLocalOnly=true 时仅接受 10/8、172.16/12、192.168/16 等内网地址 */
    private fun ipv4Of(props: LinkProperties?, siteLocalOnly: Boolean): String? = props?.linkAddresses
        ?.map { it.address }
        ?.filterIsInstance<Inet4Address>()
        ?.firstOrNull { !it.isLoopbackAddress && !it.isLinkLocalAddress && (!siteLocalOnly || it.isSiteLocalAddress) }
        ?.hostAddress

    /** 真实网卡 IPv4 的前缀长度（子网掩码位数）；无法获取时默认为 /24 */
    private fun prefixLengthOf(props: LinkProperties?): Int = props?.linkAddresses
        ?.firstOrNull {
            val a = it.address
            a is Inet4Address && !a.isLoopbackAddress && !a.isLinkLocalAddress && a.isSiteLocalAddress
        }?.prefixLength ?: 24

    /** 获取默认路由的网关地址：连接目标设备热点时，该地址即目标设备（热点主机）的 IP */
    private fun gatewayOf(props: LinkProperties?): String? = props?.routes
        ?.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }
        ?.gateway
        ?.hostAddress

    /**
     * 在所有网络中查找非 VPN 的 Wi-Fi（优先）或以太网网卡；不存在时返回 null。
     * 说明：VPN 开启时 cm.allNetworks 仍包含底层 Wi-Fi 网卡，因此可获取真实局域网地址与网关。
     */
    @Suppress("DEPRECATION") // allNetworks 在 API 35 中标记为已废弃，但仍为枚举底层网络（包括 VPN 之后的真实 Wi-Fi 网络）最简单可靠的方式
    private fun findLanNetwork(context: Context): LanNet? {
        return runCatching {
            val c = cm(context) ?: return null
            c.allNetworks
                .mapNotNull { n ->
                    val caps = c.getNetworkCapabilities(n) ?: return@mapNotNull null
                    // VPN 虚拟网卡不作为扫描目标
                    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return@mapNotNull null
                    val isWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    val isEth = caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                    if (!isWifi && !isEth) return@mapNotNull null
                    val props = c.getLinkProperties(n) ?: return@mapNotNull null
                    // 仅接受内网私有地址，排除其他非局域网 IPv4 地址
                    val ip = ipv4Of(props, siteLocalOnly = true) ?: return@mapNotNull null
                    LanNet(n, ip, gatewayOf(props), prefixLengthOf(props), props.interfaceName ?: "") to (if (isWifi) 1 else 0)
                }
                .sortedByDescending { it.second } // Wi-Fi 排在以太网之前
                .firstOrNull()
                ?.first
        }.getOrNull() ?: fallbackLanInterface()
    }

    /**
     * ConnectivityManager 找不到底层网卡时的回退：直接枚举系统网络接口，
     * 仅接受 wlan/eth 开头、已启用、非虚拟接口上的内网 IPv4（跳过 tun/ppp 等虚拟接口）。
     */
    private fun fallbackLanInterface(): LanNet? = runCatching {
        java.net.NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback && !it.isVirtual }
            .filter { it.name.startsWith("wlan") || it.name.startsWith("eth") }
            .sortedByDescending { it.name.startsWith("wlan") }
            .firstNotNullOfOrNull { ni ->
                ni.interfaceAddresses.firstNotNullOfOrNull { ia ->
                    val a = ia.address
                    if (a is Inet4Address && a.isSiteLocalAddress && !a.isLoopbackAddress) {
                        LanNet(null, a.hostAddress ?: return@firstNotNullOfOrNull null, null, ia.networkPrefixLength.toInt(), ni.name)
                    } else {
                        null
                    }
                }
            }
    }.getOrNull()

    /**
     * 读取当前网络环境：
     * - activeNetwork 带 VPN transport，或其 IPv4 落在 198.18.0.0/15 fake-ip 段 → vpnActive = true
     * - 额外枚举 Wi-Fi 或以太网底层网卡，获取真实的本设备 IP 与默认网关（热点主机 IP）
     * 不读取 SSID / BSSID，因此不需要任何定位权限。
     */
    fun inspect(context: Context): NetInfo = runCatching {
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
            hasWifi = lan != null
        )
    }.getOrElse { NetInfo() }

    suspend fun scan(
        context: Context,
        ports: List<Int> = listOf(5555),
        timeoutMs: Int = 800,
        bypassVpn: Boolean = false
    ): List<FoundDevice> = withContext(Dispatchers.IO) {
        val info = inspect(context)
        // 虚拟网卡仍处于开启状态且用户未选择“仍然扫描（绕过）”时：不执行扫描，由界面显示对话框引导用户关闭代理
        if (info.vpnActive && !bypassVpn) {
            AppLogger.w("Scan", "检测到虚拟网卡（activeIp=${info.activeIp}），未选择绕过，跳过子网扫描")
            return@withContext emptyList()
        }
        // 仅扫描真实 Wi-Fi 或以太网网卡；使用移动数据或未连接热点时，不存在可扫描的局域网
        val lan = findLanNetwork(context)
        if (lan == null) {
            AppLogger.w("Scan", "未找到物理 Wi-Fi/以太网接口（activeIp=${info.activeIp}，vpn=${info.vpnActive}），无法扫描局域网")
            return@withContext emptyList()
        }
        val me = lan.ip
        // 按网卡实际 prefixLength 计算网段（不再固定为 /24），并设置主机数量上限，避免大网段扫描范围过大
        val hosts = Subnet.hosts(me, lan.prefixLength)
        val cleanPorts = ports.filter { it in 1..65535 }.distinct().ifEmpty { listOf(5555) }
        AppLogger.i(
            "Scan",
            "子网扫描开始：接口=${lan.interfaceName.ifBlank { "未知" }} 本机=${lan.ip}/${lan.prefixLength} " +
                "网关=${lan.gateway ?: "无"} 主机数=${hosts.size} 端口=$cleanPorts vpn=${info.vpnActive} 绕过=$bypassVpn"
        )
        val found = ConcurrentLinkedQueue<FoundDevice>()
        val pool = java.util.concurrent.Executors.newFixedThreadPool(96)
        try {
            val total = hosts.size * cleanPorts.size
            val latch = java.util.concurrent.CountDownLatch(total)
            for (ip in hosts) {
                for (p in cleanPorts) {
                    pool.execute {
                        try {
                            // 始终绑定物理网卡：经 Wi-Fi 网卡自身的 socketFactory 创建并绑定本机地址，
                            // 使连接经 wlan0 直连局域网，而非经 VPN 的 TUN 虚拟网卡
                            val socket: Socket = lan.network?.socketFactory?.createSocket() ?: Socket()
                            socket.use { s ->
                                runCatching { lan.network?.bindSocket(s) }
                                runCatching { s.bind(InetSocketAddress(InetAddress.getByAddress(parseIpv4(me)), 0)) }
                                s.soTimeout = timeoutMs
                                // 使用字节数组构造 InetAddress：纯 IP 字面量不会触发 DNS，避免被代理解析为 fake-ip
                                s.connect(InetSocketAddress(InetAddress.getByAddress(parseIpv4(ip)), p), timeoutMs)
                                found.add(FoundDevice(ip, p, ip == me, ip == lan.gateway))
                            }
                        } catch (_: Exception) { } finally {
                            latch.countDown()
                        }
                    }
                }
            }
            latch.await()
        } finally {
            pool.shutdownNow()
        }
        val result = found.sortedWith(compareBy({ it.ip }, { it.port }))
        AppLogger.i("Scan", "子网扫描结束：接口=${lan.interfaceName.ifBlank { "未知" }} 网段=${lan.ip}/${lan.prefixLength}，候选 ${result.size} 台")
        result
    }

    /** 将 "192.168.43.1" 形式的点分十进制 IPv4 转换为 4 字节数组 */
    private fun parseIpv4(ip: String): ByteArray = ip.split('.').map { it.toInt().toByte() }.toByteArray()

    /** 仅保留经 ADB 验证可用的设备（供「一键添加全部可用」与单元测试复用） */
    fun availableDevices(devices: List<FoundDevice>): List<FoundDevice> = devices.filter { it.adbOk == true && !it.isSelf }
}
