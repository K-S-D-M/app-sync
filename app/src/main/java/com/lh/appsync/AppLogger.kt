package com.lh.appsync

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 应用运行日志：内存环形缓冲 + 落盘到 filesDir/logs/applog.txt，方便排查连接/安装/签名冲突等问题。
 * - 纯 JVM 逻辑（不依赖 Android 运行时），可单元测试；
 * - 落盘失败不影响主流程，全部静默兜底；
 * - 最多保留 [MAX_ENTRIES] 条，避免长期占用空间。
 */
object AppLogger {

    enum class Level { D, I, W, E }

    data class Entry(
        val time: Long,
        val level: Level,
        val tag: String,
        val message: String,
    ) {
        fun format(fmt: SimpleDateFormat): String =
            "[${fmt.format(Date(time))}] ${level.name}/$tag $message"
    }

    const val MAX_ENTRIES = 500
    private const val FILE_NAME = "applog.txt"

    private val fmt = SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault())
    private val entries = ArrayDeque<Entry>(MAX_ENTRIES)
    private var file: File? = null

    /** 由 Application 初始化一次，指定落盘目录 */
    fun init(context: Context) {
        runCatching {
            val dir = File(context.filesDir, "logs")
            if (!dir.exists()) dir.mkdirs()
            file = File(dir, FILE_NAME)
        }
    }

    /** 写一条日志（线程安全），同时输出到 logcat 与文件 */
    @Synchronized
    fun log(level: Level, tag: String, message: String) {
        val msg = message.replace('\n', ' ').trim()
        val e = Entry(System.currentTimeMillis(), level, tag, msg)
        if (entries.size >= MAX_ENTRIES) entries.removeFirst()
        entries.addLast(e)
        runCatching {
            val f = file ?: return@runCatching
            if (!f.exists()) f.writeText("")
            f.appendText(e.format(fmt) + "\n")
            // 文件超过约 500 条时截断为最近 MAX_ENTRIES 条
            if (f.length() > 64 * 1024) {
                val lines = f.readLines().takeLast(MAX_ENTRIES)
                f.writeText(lines.joinToString("\n") + "\n")
            }
        }
    }

    fun d(tag: String, message: String) = log(Level.D, tag, message)
    fun i(tag: String, message: String) = log(Level.I, tag, message)
    fun w(tag: String, message: String) = log(Level.W, tag, message)
    fun e(tag: String, message: String) = log(Level.E, tag, message)

    /** 返回最新的日志（倒序，最新的在前），供界面展示 */
    @Synchronized
    fun snapshot(): List<Entry> = entries.toList().asReversed()

    /** 导出为纯文本（时间正序，最新的在后），供分享/复制 */
    @Synchronized
    fun exportText(): String = entries.joinToString("\n") { it.format(fmt) }

    /** 清空内存与文件 */
    @Synchronized
    fun clear() {
        entries.clear()
        runCatching { file?.writeText("") }
    }
}
