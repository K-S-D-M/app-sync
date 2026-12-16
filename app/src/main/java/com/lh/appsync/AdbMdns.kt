package com.lh.appsync

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * 用 Android 自带 NsdManager 找 adb 的 mDNS 服务：
 *   _adb-tls-pairing._tcp   -> 无线调试配对端口（随机）
 *   _adb-tls-connect._tcp   -> 无线调试连接端口（随机）
 *
 * 配对流程：扫码拿到 WIFI:T:ADB;S:<service>;P:<code>;;，
 * 然后找名字里带 <service> 的 _adb-tls-pairing 服务，拿到 ip:端口 去 pair。
 */
object AdbMdns {

    data class Svc(val name: String, val host: String, val port: Int)

    /** 按名字匹配配对服务（带超时） */
    suspend fun findPairing(ctx: Context, serviceName: String, timeoutMs: Long = 20000): Svc? =
        withTimeoutOrNull(timeoutMs) {
            withContext(Dispatchers.IO) {
                suspendCancellableCoroutine<Svc?> { cont ->
                    val nsd = ctx.getSystemService(Context.NSD_SERVICE) as NsdManager
                    val listener = object : NsdManager.DiscoveryListener {
                        override fun onDiscoveryStarted(regType: String) {}
                        override fun onServiceFound(info: NsdServiceInfo) {
                            val name = info.serviceName ?: return
                            if (name.contains(serviceName)) {
                                nsd.resolveService(info, object : NsdManager.ResolveListener {
                                    override fun onResolveFailed(si: NsdServiceInfo, code: Int) {}
                                    override fun onServiceResolved(si: NsdServiceInfo) {
                                        val host = si.host?.hostAddress ?: return
                                        if (cont.isActive) cont.resume(Svc(name, host, si.port))
                                    }
                                })
                            }
                        }
                        override fun onServiceLost(info: NsdServiceInfo) {}
                        override fun onDiscoveryStopped(serviceType: String) {}
                        override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                            runCatching { nsd.stopServiceDiscovery(this) }
                            if (cont.isActive) cont.resume(null)
                        }
                        override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                            if (cont.isActive) cont.resume(null)
                        }
                    }
                    runCatching { nsd.discoverServices("_adb-tls-pairing._tcp", NsdManager.PROTOCOL_DNS_SD, listener) }
                    cont.invokeOnCancellation { runCatching { nsd.stopServiceDiscovery(listener) } }
                }
            }
        }

    /** 扫描后的连接端口：用 _adb-tls-connect 服务 */
    suspend fun findConnect(ctx: Context, timeoutMs: Long = 8000): Svc? =
        withTimeoutOrNull(timeoutMs) { disco(ctx, "_adb-tls-connect._tcp") }

    private suspend fun disco(ctx: Context, type: String): Svc? =
        withContext(Dispatchers.IO) {
            suspendCancellableCoroutine { cont ->
                val nsd = ctx.getSystemService(Context.NSD_SERVICE) as NsdManager
                val listener = object : NsdManager.DiscoveryListener {
                    override fun onDiscoveryStarted(regType: String) {}
                    override fun onServiceFound(info: NsdServiceInfo) {
                        nsd.resolveService(info, object : NsdManager.ResolveListener {
                            override fun onResolveFailed(si: NsdServiceInfo, code: Int) {}
                            override fun onServiceResolved(si: NsdServiceInfo) {
                                val host = si.host?.hostAddress ?: return
                                if (cont.isActive) cont.resume(Svc(si.serviceName ?: "", host, si.port))
                            }
                        })
                    }
                    override fun onServiceLost(info: NsdServiceInfo) {}
                    override fun onDiscoveryStopped(serviceType: String) {}
                    override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                        if (cont.isActive) cont.resume(null)
                    }
                    override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                        if (cont.isActive) cont.resume(null)
                    }
                }
                runCatching { nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener) }
                cont.invokeOnCancellation { runCatching { nsd.stopServiceDiscovery(listener) } }
            }
        }
}
