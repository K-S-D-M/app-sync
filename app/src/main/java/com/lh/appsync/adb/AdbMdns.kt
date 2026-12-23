package com.lh.appsync.adb

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import com.lh.appsync.data.Context
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 用 Android 自带 NsdManager 找 adb 的 mDNS 服务：
 *   _adb-tls-pairing._tcp   -> 无线调试配对端口（随机）
 *   _adb-tls-connect._tcp   -> 无线调试连接端口（随机）
 *
 * 配对流程：扫码拿到 WIFI:T:ADB;S:<service>;P:<code>;;，
 * 然后找名字里带 <service> 的 _adb-tls-pairing 服务，拿到 ip:端口 去 pair。
 *
 * 注意：找到服务后必须调用 stopServiceDiscovery，否则监听器会一直挂着，
 * 多次配对/重试后系统会返回 FAILURE_ALREADY_ACTIVE（旧版本就漏了这一步）。
 */
object AdbMdns {

    data class Svc(val name: String, val host: String, val port: Int)

    /** 按名字匹配配对服务（带超时） */
    suspend fun findPairing(ctx: Context, serviceName: String, timeoutMs: Long = 20000): Svc? = withTimeoutOrNull(timeoutMs) {
        withContext(Dispatchers.IO) {
            suspendCancellableCoroutine<Svc?> { cont ->
                val nsd = ctx.getSystemService(Context.NSD_SERVICE) as NsdManager
                val stopped = AtomicBoolean(false)
                lateinit var listener: NsdManager.DiscoveryListener

                // 只停一次发现；stopServiceDiscovery 失败也不抛出
                fun stopDiscovery() {
                    if (stopped.compareAndSet(false, true)) runCatching { nsd.stopServiceDiscovery(listener) }
                }
                fun finish(v: Svc?) {
                    stopDiscovery()
                    if (cont.isActive) cont.resume(v)
                }

                listener = object : NsdManager.DiscoveryListener {
                    override fun onDiscoveryStarted(regType: String) {}
                    override fun onServiceFound(info: NsdServiceInfo) {
                        val name = info.serviceName ?: return
                        if (!name.contains(serviceName)) return
                        runCatching {
                            nsd.resolveService(
                                info,
                                object : NsdManager.ResolveListener {
                                    override fun onResolveFailed(si: NsdServiceInfo, code: Int) {}
                                    override fun onServiceResolved(si: NsdServiceInfo) {
                                        val host = si.host?.hostAddress ?: return
                                        if (cont.isActive) finish(Svc(name, host, si.port))
                                    }
                                }
                            )
                        }
                    }
                    override fun onServiceLost(info: NsdServiceInfo) {}
                    override fun onDiscoveryStopped(serviceType: String) {
                        stopped.set(true)
                    }
                    override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                        finish(null)
                    }
                    override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                        if (cont.isActive) cont.resume(null)
                    }
                }
                val started = runCatching {
                    nsd.discoverServices("_adb-tls-pairing._tcp", NsdManager.PROTOCOL_DNS_SD, listener)
                }.isSuccess
                if (!started) finish(null)
                cont.invokeOnCancellation { stopDiscovery() }
            }
        }
    }

    /** 扫描后的连接端口：用 _adb-tls-connect 服务 */
    suspend fun findConnect(ctx: Context, timeoutMs: Long = 15000): Svc? = withTimeoutOrNull(timeoutMs) { disco(ctx, "_adb-tls-connect._tcp") }

    /**
     * 收集窗口内发现的全部 _adb-tls-connect 服务（设备端口变化自动找回用）：
     * 逐个解析后汇总，超时返回已收集到的（可能为空）。
     */
    suspend fun findConnectAll(ctx: Context, timeoutMs: Long = 8000): List<Svc> = withContext(Dispatchers.IO) {
        suspendCancellableCoroutine { cont ->
            val nsd = ctx.getSystemService(Context.NSD_SERVICE) as NsdManager
            val found = java.util.concurrent.ConcurrentLinkedQueue<Svc>()
            val stopped = AtomicBoolean(false)
            lateinit var listener: NsdManager.DiscoveryListener
            fun stopDiscovery() {
                if (stopped.compareAndSet(false, true)) runCatching { nsd.stopServiceDiscovery(listener) }
            }
            listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(regType: String) {}
                override fun onServiceFound(info: NsdServiceInfo) {
                    runCatching {
                        nsd.resolveService(
                            info,
                            object : NsdManager.ResolveListener {
                                override fun onResolveFailed(si: NsdServiceInfo, code: Int) {}
                                override fun onServiceResolved(si: NsdServiceInfo) {
                                    val host = si.host?.hostAddress ?: return
                                    found.add(Svc(si.serviceName ?: "", host, si.port))
                                }
                            }
                        )
                    }
                }
                override fun onServiceLost(info: NsdServiceInfo) {}
                override fun onDiscoveryStopped(serviceType: String) {
                    stopped.set(true)
                }
                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                    stopDiscovery()
                    if (cont.isActive) cont.resume(emptyList())
                }
                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            }
            val started = runCatching {
                nsd.discoverServices("_adb-tls-connect._tcp", NsdManager.PROTOCOL_DNS_SD, listener)
            }.isSuccess
            if (!started) {
                if (cont.isActive) cont.resume(emptyList())
                return@suspendCancellableCoroutine
            }
            // 到时汇总返回（发现监听只停一次）
            Thread {
                Thread.sleep(timeoutMs)
                stopDiscovery()
                if (cont.isActive) cont.resume(found.distinctBy { it.host to it.port })
            }.apply {
                isDaemon = true
                start()
            }
            cont.invokeOnCancellation { stopDiscovery() }
        }
    }

    private suspend fun disco(ctx: Context, type: String): Svc? = withContext(Dispatchers.IO) {
        suspendCancellableCoroutine { cont ->
            val nsd = ctx.getSystemService(Context.NSD_SERVICE) as NsdManager
            val stopped = AtomicBoolean(false)
            lateinit var listener: NsdManager.DiscoveryListener

            fun stopDiscovery() {
                if (stopped.compareAndSet(false, true)) runCatching { nsd.stopServiceDiscovery(listener) }
            }
            fun finish(v: Svc?) {
                stopDiscovery()
                if (cont.isActive) cont.resume(v)
            }

            listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(regType: String) {}
                override fun onServiceFound(info: NsdServiceInfo) {
                    runCatching {
                        nsd.resolveService(
                            info,
                            object : NsdManager.ResolveListener {
                                override fun onResolveFailed(si: NsdServiceInfo, code: Int) {}
                                override fun onServiceResolved(si: NsdServiceInfo) {
                                    val host = si.host?.hostAddress ?: return
                                    if (cont.isActive) finish(Svc(si.serviceName ?: "", host, si.port))
                                }
                            }
                        )
                    }
                }
                override fun onServiceLost(info: NsdServiceInfo) {}
                override fun onDiscoveryStopped(serviceType: String) {
                    stopped.set(true)
                }
                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                    finish(null)
                }
                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                    if (cont.isActive) cont.resume(null)
                }
            }
            val started = runCatching {
                nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener)
            }.isSuccess
            if (!started) finish(null)
            cont.invokeOnCancellation { stopDiscovery() }
        }
    }
}
