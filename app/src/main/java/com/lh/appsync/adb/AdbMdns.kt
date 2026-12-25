package com.lh.appsync.adb

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 使用 Android 内置 NsdManager 查找 adb 的 mDNS 服务：
 *   _adb-tls-pairing._tcp   -> 无线调试配对端口（随机）
 *   _adb-tls-connect._tcp   -> 无线调试连接端口（随机）
 *
 * 配对流程：扫码获取 WIFI:T:ADB;S:<service>;P:<code>;;，
 * 随后查找名称包含 <service> 的 _adb-tls-pairing 服务，获取 IP 地址与端口后执行配对。
 *
 * 注意：找到服务后须调用 stopServiceDiscovery，否则监听器将持续存在，
 * 多次配对或重试后系统将返回 FAILURE_ALREADY_ACTIVE（旧版本遗漏了此步骤）。
 */
object AdbMdns {

    data class Svc(val name: String, val host: String, val port: Int)

    /** 按名称匹配配对服务（含超时控制） */
    suspend fun findPairing(ctx: Context, serviceName: String, timeoutMs: Long = 20000): Svc? = withTimeoutOrNull(timeoutMs) {
        withContext(Dispatchers.IO) {
            suspendCancellableCoroutine<Svc?> { cont ->
                val nsd = ctx.getSystemService(Context.NSD_SERVICE) as NsdManager
                val stopped = AtomicBoolean(false)
                lateinit var listener: NsdManager.DiscoveryListener

                // 仅停止一次服务发现；stopServiceDiscovery 失败时亦不抛出异常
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

    /** 扫描后获取连接端口：使用 _adb-tls-connect 服务 */
    suspend fun findConnect(ctx: Context, timeoutMs: Long = 15000): Svc? = withTimeoutOrNull(timeoutMs) { disco(ctx, "_adb-tls-connect._tcp") }

    /**
     * 收集窗口期内发现的全部 _adb-tls-connect 服务（用于在设备端口变化时自动恢复连接）：
     * 逐个解析后汇总；超时后返回已收集结果（可能为空）。
     */
    suspend fun findConnectAll(ctx: Context, timeoutMs: Long = 8000): List<Svc> = withContext(Dispatchers.IO) {
        // 多播锁：未持有时部分 ROM 会过滤 mDNS 多播包，导致发现不到无线调试设备
        val multicastLock = runCatching {
            (ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
                .createMulticastLock("appsync-mdns").apply {
                    setReferenceCounted(false)
                    acquire()
                }
        }.getOrNull()
        try {
            findConnectAllLocked(ctx, timeoutMs)
        } finally {
            runCatching { multicastLock?.release() }
        }
    }

    private suspend fun findConnectAllLocked(ctx: Context, timeoutMs: Long): List<Svc> = withContext(Dispatchers.IO) {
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
            // 到达时限后汇总并返回（服务发现监听仅停止一次）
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
