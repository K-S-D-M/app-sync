package com.lh.appsync.sync

import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 全局同步协调器：UI、Agent HTTP 与 CLI（经 HTTP）共用同一锁与停止标记。
 * 避免两个入口同时同步并因共用缓存目录而相互删除文件；停止请求可跨入口生效，
 * 并通过关闭当前 ADB 连接，实际中断正在传输的项目。
 */
object SyncCoordinator {
    private val running = AtomicBoolean(false)

    @Volatile private var stopRequested = false
    private val activeConnections = ConcurrentHashMap.newKeySet<Closeable>()

    /** 尝试占用同步执行槽位；成功时返回 true。占用成功后清除上一次的停止标记。 */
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

    /** 请求停止：设置停止标记并关闭当前 ADB 连接，以中断阻塞中的传输。 */
    fun requestStop() {
        stopRequested = true
        activeConnections.forEach { runCatching { it.close() } }
    }

    fun clearStop() {
        stopRequested = false
    }

    /** 登记当前 ADB 连接，停止时该连接将被关闭；使用后须调用 unregister。 */
    fun register(conn: Closeable) {
        activeConnections.add(conn)
        if (stopRequested) runCatching { conn.close() }
    }

    fun unregister(conn: Closeable) {
        activeConnections.remove(conn)
    }
}
