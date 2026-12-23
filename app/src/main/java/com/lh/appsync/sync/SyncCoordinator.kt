package com.lh.appsync.sync

import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 全局同步协调器：UI、Agent HTTP、CLI（经 HTTP）共用同一把锁与停止标记。
 * 避免两个入口同时同步、共用缓存目录互相删除；停止请求可跨入口生效，
 * 并通过关闭当前 ADB 连接真正中断正在传输的一项。
 */
object SyncCoordinator {
    private val running = AtomicBoolean(false)

    @Volatile private var stopRequested = false
    private val activeConnections = ConcurrentHashMap.newKeySet<Closeable>()

    /** 尝试占用同步槽位；成功返回 true。占用时清除上一次的停止标记。 */
    fun tryStart(): Boolean {
        if (!running.compareAndSet(false, true)) return false
        stopRequested = false
        return true
    }

    fun finish() {
        activeConnections.clear()
        running.set(false)
    }

    fun isRunning(): Boolean = running.get()
    fun isStopRequested(): Boolean = stopRequested

    /** 请求停止：置标记并关闭当前 ADB 连接，中断阻塞中的传输。 */
    fun requestStop() {
        stopRequested = true
        activeConnections.forEach { runCatching { it.close() } }
    }

    fun clearStop() {
        stopRequested = false
    }

    /** 登记当前 ADB 连接，停止时会被关闭；用完必须 unregister。 */
    fun register(conn: Closeable) {
        activeConnections.add(conn)
        if (stopRequested) runCatching { conn.close() }
    }

    fun unregister(conn: Closeable) {
        activeConnections.remove(conn)
    }
}
