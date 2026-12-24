package com.lh.appsync.adb

import android.content.Context
import com.lh.appsync.data.AppLogger
import com.lh.appsync.data.TargetDevice
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * 本机自连 ADB：拉回应用后经本机无线调试静默安装，避免逐个弹出系统安装确认对话框。
 *
 * 前提（满足其一即可）：本机已开启无线调试并与本应用完成配对（设置页「配对本机」，
 * 使用系统无线调试的配对码），或本机 ADB 已监听 5555 端口且已授权本应用的密钥。
 * 无法自连时返回 null，上层回退至系统安装器手动确认。
 *
 * 安全边界：仅连接地址为本机网卡 IP 或回环地址的端点，绝不把其他设备误认为本机。
 */
object SelfAdb {

    data class Endpoint(val host: String, val port: Int)

    private val LOOPBACK = setOf("127.0.0.1", "localhost", "::1")

    /** 本机全部非回环 IPv4 地址（Wi-Fi、以太网等网卡），含 LanScanner 识别的真实局域网地址 */
    fun ownIps(ctx: Context): Set<String> {
        val ips = mutableSetOf<String>()
        runCatching {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                .filter { it.isUp && !it.isLoopback }
                .forEach { iface ->
                    iface.inetAddresses.toList()
                        .filterIsInstance<Inet4Address>()
                        .filter { !it.isLoopbackAddress && !it.isLinkLocalAddress }
                        .forEach { addr -> addr.hostAddress?.let { ips.add(it) } }
                }
        }
        LanScanner.inspect(ctx).wifiIp?.let { ips.add(it) }
        return ips
    }

    fun isSelfHost(host: String, ownIps: Set<String>): Boolean = host in LOOPBACK || host in ownIps

    /**
     * 组装候选端点（按优先级排序、去重，仅保留本机地址）：
     * 已保存的本机端点 -> 设备列表中地址为本机的条目 -> mDNS 发现的本机连接服务 -> 5555 传统端口。
     */
    fun candidates(
        saved: Endpoint?,
        devices: List<TargetDevice>,
        mdnsServices: List<AdbMdns.Svc>,
        ownIps: Set<String>
    ): List<Endpoint> {
        val list = mutableListOf<Endpoint>()
        saved?.let { list.add(it) }
        devices.forEach { list.add(Endpoint(it.host, it.port)) }
        mdnsServices.forEach { list.add(Endpoint(it.host, it.port)) }
        list.add(Endpoint("127.0.0.1", 5555))
        ownIps.forEach { list.add(Endpoint(it, 5555)) }
        return list.filter { isSelfHost(it.host, ownIps) && it.port in 1..65535 }.distinct()
    }

    /**
     * 解析可用的本机 ADB 端点：先逐个验证已知候选（已保存端点、设备列表、5555），
     * 均不可用时再经 mDNS 发现本机无线调试连接服务（端口随机，重启或开关无线调试后会变化）。
     * 验证方式为真实 ADB 连接握手；全部失败返回 null。
     */
    suspend fun resolve(
        ctx: Context,
        adb: AdbClient,
        saved: Endpoint?,
        devices: List<TargetDevice>
    ): Endpoint? {
        val own = ownIps(ctx)
        for (ep in candidates(saved, devices, emptyList(), own)) {
            if (tryConnect(adb, ep)) return ep
        }
        val services = runCatching { AdbMdns.findConnectAll(ctx, 6000) }.getOrDefault(emptyList())
        for (ep in candidates(null, emptyList(), services, own)) {
            if (tryConnect(adb, ep)) {
                AppLogger.i("SelfAdb", "已通过 mDNS 发现本机无线调试端点 ${ep.host}:${ep.port}")
                return ep
            }
        }
        return null
    }

    private suspend fun tryConnect(adb: AdbClient, ep: Endpoint): Boolean =
        runCatching { adb.connect(ep.host, ep.port, connectTimeoutMs = 2500) }.isSuccess
}
