package com.lh.appsync.adb

import com.lh.appsync.R
import com.lh.appsync.data.AppLogger
import com.lh.appsync.data.DeviceCompare
import com.lh.appsync.data.L10n
import com.lh.appsync.sync.ByteProgress
import com.lh.appsync.sync.Preflight
import com.lh.appsync.sync.SyncCoordinator
import com.lh.appsync.sync.TransferPhase
import dadb.AdbKeyPair
import dadb.AdbStream
import dadb.Dadb
import java.io.Closeable
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.source

/**
 * 使用 dadb（纯 Kotlin ADB 客户端）连接局域网设备，无需 adb 二进制文件，亦无需 root。
 *
 * dadb 1.2.9 的 install()：成功时返回 Unit，失败时抛出 IOException。
 * 前提：目标设备已 `adb tcpip 5555`（或已通过无线调试配对并连接至随机端口）且位于同一 Wi-Fi 网络。
 */
class AdbClient(private val keyPair: AdbKeyPair? = null) {

    // dadb 未传入 keyPair 时会读取 ~/.android/adbkey（在 Android 上不可用），导致握手无响应；须使用本设备生成的密钥对
    private fun make(host: String, port: Int, connectTimeout: Int, socketTimeout: Int) = Dadb.create(host, port, keyPair = keyPair, connectTimeout = connectTimeout, socketTimeout = socketTimeout)

    data class DeviceInfo(
        val model: String,
        val marketName: String,
        val androidVersion: String,
        val sdk: Int,
        /** 稳定身份标识：无线调试端口变化后，据此识别同一台设备 */
        val androidId: String = "",
        val serial: String = ""
    )

    /** 连接并完成握手，返回设备信息；失败时抛出异常 */
    suspend fun connect(host: String, port: Int = 5555, connectTimeoutMs: Int = 8000): DeviceInfo = withContext(Dispatchers.IO) {
        val dadb = make(host, port, connectTimeoutMs, 15000)
        try {
            val model = dadb.shell("getprop ro.product.model").output.trim()
            val ver = dadb.shell("getprop ro.build.version.release").output.trim()
            val sdk = dadb.shell("getprop ro.build.version.sdk").output.trim().toIntOrNull() ?: 0
            // 销售名：MIUI/HyperOS 用 ro.product.marketname，其他 ROM 可能有 ro.product.odm.marketname
            val market = dadb.shell("getprop ro.product.marketname").output.trim()
                .ifBlank { dadb.shell("getprop ro.product.odm.marketname").output.trim() }
                .ifBlank { dadb.shell("getprop ro.product.brand").output.trim() + " " + model }
            val androidId = runCatching {
                dadb.shell("settings get secure android_id").output.trim()
            }.getOrDefault("").takeUnless { it == "null" } ?: ""
            val serial = runCatching {
                dadb.shell("getprop ro.serialno").output.trim()
            }.getOrDefault("")
            DeviceInfo(model, market, ver, sdk, androidId, serial)
        } finally {
            runCatching { dadb.close() }
        }
    }

    /**
     * 安装一组 APK（base + splits）。
     *
     * 单 APK：直接使用 dadb.install（失败时异常文本即 pm 的原始响应，可据此准确归类失败原因）。
     * 多 APK（split）：dadb 1.2.9 的 installMultiple 在 install-commit 失败时，
     *   把异常写成了 "failed to finalize session: $commitStream"（流对象的 toString），
     *   真实错误信息（如 INSTALL_FAILED_UPDATE_INCOMPATIBLE）被丢弃，导致上层无法显示提示对话框。
     *   因此此处自行按 `cmd package install-create / install-write / install-commit` 执行完整流程，
     *   并读取每条命令的响应文本作为异常信息。
     */
    /**
     * 安装一组 APK（base + splits），统一采用 install-create/write/commit 会话流程，
     * 分块写入并回调字节进度；写入完成后切换至 INSTALLING 阶段（目标设备安装中）。
     * 失败时统一抛出 IOException("Install failed: <pm 原始输出>")，保留原始错误信息以供归类。
     * 不支持 cmd 特性的较旧设备（如 Android 10）改走 installLegacySession：
     * 先以计数 Source 推送至临时目录，再经 pm 会话安装，同样回调字节进度。
     */
    suspend fun install(
        host: String,
        port: Int,
        apks: List<File>,
        reinstall: Boolean = true,
        onProgress: (ByteProgress) -> Unit = {}
    ) = withContext(Dispatchers.IO) {
        val dadb = make(host, port, 8000, 120000)
        val conn = Closeable { runCatching { dadb.close() } }
        SyncCoordinator.register(conn)
        try {
            val options: Array<String> = if (reinstall) arrayOf("-r") else emptyArray()
            if (dadb.supportsFeature("cmd")) {
                installSession(dadb, apks, options, onProgress)
            } else {
                installLegacySession(dadb, apks, options, onProgress)
            }
        } finally {
            SyncCoordinator.unregister(conn)
            runCatching { dadb.close() }
        }
    }

    private fun installSession(
        dadb: Dadb,
        apks: List<File>,
        options: Array<String>,
        onProgress: (ByteProgress) -> Unit
    ) {
        val totalBytes = apks.sumOf { it.length() }
        val startedAt = System.currentTimeMillis()
        fun emit(sent: Long, phase: TransferPhase) = onProgress(ByteProgress(sent, totalBytes, phase, startedAt, System.currentTimeMillis()))
        emit(0, TransferPhase.SENDING)

        val createOut = dadb.execCmd("package", "install-create", "-S", totalBytes.toString(), *options)
            .use { it.source.readUtf8() }
        if (!createOut.startsWith("Success")) throw IOException("Install failed: ${createOut.trim()}")
        val sessionId = Regex("""\[(\w+)]""").find(createOut)?.groupValues?.get(1)
            ?: throw IOException(L10n.get(R.string.devices_adb_install_session_parse_failed, createOut))

        var sent = 0L
        var lastEmit = 0L
        var writeError: String? = null
        for (apk in apks) {
            if (writeError != null) break
            if (SyncCoordinator.isStopRequested()) {
                writeError = L10n.get(R.string.sync_stopped)
                break
            }
            val resp = dadb.execCmd("package", "install-write", "-S", apk.length().toString(), sessionId, apk.name, "-")
                .use { stream: AdbStream ->
                    // 分块写入并计数：每块 256KB，进度回调间隔限制为约 200ms 一次
                    apk.inputStream().use { input ->
                        val buf = ByteArray(256 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            stream.sink.write(Buffer().write(buf, 0, n), n.toLong())
                            sent += n
                            val now = System.currentTimeMillis()
                            if (now - lastEmit >= 200 || sent >= totalBytes) {
                                lastEmit = now
                                emit(sent, TransferPhase.SENDING)
                            }
                            if (SyncCoordinator.isStopRequested()) throw IOException(L10n.get(R.string.devices_adb_stopped_sending))
                        }
                    }
                    stream.sink.flush()
                    stream.source.readUtf8()
                }
            if (!resp.startsWith("Success")) writeError = resp.trim()
        }

        if (writeError == null) emit(totalBytes, TransferPhase.INSTALLING)
        val finalCmd = if (writeError == null) "install-commit" else "install-abandon"
        val finalOut = dadb.execCmd("package", finalCmd, sessionId).use { it.source.readUtf8() }.trim()
        if (writeError != null) throw IOException("Install failed: $writeError")
        if (!finalOut.startsWith("Success")) throw IOException("Install failed: $finalOut")
    }

    /**
     * 不支持 cmd 特性的设备（如 Android 10，adbd 未声明 cmd）的安装流程：
     * dadb.install / installMultiple 在此类设备上为不透明传输、无字节回调，
     * 主页进度卡只能显示不确定进度条。因此改为先把 APK 以计数 Source 推送至
     * /data/local/tmp 临时目录（推送字节数即进度），再经 pm install-create /
     * install-write（文件路径）/ install-commit 会话安装，最后清理临时文件。
     */
    private fun installLegacySession(
        dadb: Dadb,
        apks: List<File>,
        options: Array<String>,
        onProgress: (ByteProgress) -> Unit
    ) {
        val totalBytes = apks.sumOf { it.length() }
        val startedAt = System.currentTimeMillis()
        fun emit(sent: Long, phase: TransferPhase) = onProgress(ByteProgress(sent, totalBytes, phase, startedAt, System.currentTimeMillis()))
        emit(0, TransferPhase.SENDING)

        val remoteDir = "/data/local/tmp/appsync-${System.currentTimeMillis()}"
        val remotePaths = apks.map { "$remoteDir/${it.name}" }
        var sentBase = 0L
        var lastEmit = 0L
        try {
            dadb.shell("mkdir -p $remoteDir")
            apks.forEachIndexed { index, apk ->
                if (SyncCoordinator.isStopRequested()) throw IOException(L10n.get(R.string.sync_stopped))
                val counting = CountingSource(apk.source()) { read ->
                    val now = System.currentTimeMillis()
                    if (now - lastEmit >= 200 || sentBase + read >= totalBytes) {
                        lastEmit = now
                        emit(sentBase + read, TransferPhase.SENDING)
                    }
                }
                dadb.push(counting, remotePaths[index], 420, apk.lastModified())
                sentBase += apk.length()
                emit(sentBase, TransferPhase.SENDING)
            }

            emit(totalBytes, TransferPhase.INSTALLING)
            val optText = options.joinToString(" ")
            val createOut = dadb.shell("pm install-create -S $totalBytes $optText").allOutput.trim()
            if (!createOut.startsWith("Success")) throw IOException("Install failed: $createOut")
            val sessionId = Regex("""\[(\w+)]""").find(createOut)?.groupValues?.get(1)
                ?: throw IOException(L10n.get(R.string.devices_adb_install_session_parse_failed, createOut))
            var writeError: String? = null
            apks.forEachIndexed { index, apk ->
                if (writeError != null) return@forEachIndexed
                val resp = dadb.shell(
                    "pm install-write -S ${apk.length()} $sessionId ${apk.name} ${remotePaths[index]}"
                ).allOutput.trim()
                if (!resp.startsWith("Success")) writeError = resp
            }
            val finalCmd = if (writeError == null) "install-commit" else "install-abandon"
            val finalOut = dadb.shell("pm $finalCmd $sessionId").allOutput.trim()
            if (writeError != null) throw IOException("Install failed: $writeError")
            if (!finalOut.startsWith("Success")) throw IOException("Install failed: $finalOut")
        } finally {
            runCatching { dadb.shell("rm -rf $remoteDir") }
        }
    }

    /**
     * 同步前预检：通过一次连接批量获取目标设备的版本表、ABI、屏幕密度与剩余空间；
     * 签名逐包尽力查询（通过 dumpsys 解析，无法查询时不阻断）。失败时返回 null（不阻断同步）。
     */
    suspend fun preflight(host: String, port: Int, packages: List<String>): Preflight.RemoteInfo? = withContext(Dispatchers.IO) {
        val dadb = make(host, port, 8000, 30000)
        val conn = Closeable { runCatching { dadb.close() } }
        SyncCoordinator.register(conn)
        try {
            val pkgs = DeviceCompare.parseRemotePackages(
                dadb.shell("cmd package list packages -3 --show-versioncode").output
            )
            val abiList = runCatching {
                dadb.shell("getprop ro.product.cpu.abilist").output.trim()
                    .split(',').map { it.trim() }.filter { it.isNotEmpty() }
            }.getOrDefault(emptyList())
            val density = runCatching {
                dadb.shell("getprop ro.sf.lcd_density").output.trim().toIntOrNull() ?: 0
            }.getOrDefault(0)
            val free = runCatching {
                Preflight.parseDfFreeBytes(dadb.shell("df -k /data").output)
            }.getOrDefault(-1L)
            val signers = mutableMapOf<String, String>()
            // 仅查询目标设备已安装应用包的签名（签名冲突风险所在），逐个执行 dumpsys，失败时跳过
            for (pkg in packages) {
                if (pkg !in pkgs) continue
                if (SyncCoordinator.isStopRequested()) break
                runCatching {
                    val out = dadb.shell("dumpsys package $pkg | grep -i -m 2 signature").output
                    Preflight.parseRemoteSigner(out)?.let { signers[pkg] = it }
                }
            }
            Preflight.RemoteInfo(pkgs, abiList, density, free, signers)
        } catch (e: Exception) {
            AppLogger.w("Preflight", "预检失败（不阻断同步）：${e.message}")
            null
        } finally {
            SyncCoordinator.unregister(conn)
            runCatching { dadb.close() }
        }
    }

    /** 卸载目标设备上的指定应用包（发生签名冲突时先卸载再重新安装） */
    suspend fun uninstall(host: String, port: Int, packageName: String) = withContext(Dispatchers.IO) {
        val dadb = make(host, port, 8000, 30000)
        try {
            dadb.uninstall(packageName)
        } finally {
            runCatching { dadb.close() }
        }
    }

    /** 目标设备全部用户 ID（主用户、工作资料、双开等）；查询失败时仅主用户 */
    private fun remoteUsers(dadb: Dadb): List<Int> = runCatching {
        DeviceCompare.parseUsers(dadb.shell("pm list users").output)
    }.getOrDefault(listOf(0))

    /**
     * 获取设备上全部第三方应用包及版本号。
     * 逐个用户查询（含工作资料、双开空间中的应用，此前仅查主用户会漏掉），
     * 并补充已停用应用（-d）；同一包名取最高版本号。
     */
    suspend fun remotePackages(host: String, port: Int): Map<String, Long> = withContext(Dispatchers.IO) {
        val dadb = make(host, port, 8000, 20000)
        try {
            val merged = LinkedHashMap<String, Long>()
            val users = remoteUsers(dadb)
            for (user in users) {
                for (flag in listOf("", " -d")) {
                    val out = runCatching {
                        dadb.shell("cmd package list packages -3$flag --user $user --show-versioncode").output
                    }.getOrDefault("")
                    DeviceCompare.parseRemotePackages(out).forEach { (pkg, code) ->
                        if (code > (merged[pkg] ?: Long.MIN_VALUE)) merged[pkg] = code
                    }
                }
            }
            AppLogger.i("Compare", "目标设备第三方应用枚举完成：用户 $users，共 ${merged.size} 个应用包")
            merged
        } finally {
            runCatching { dadb.close() }
        }
    }

    /** 查询指定应用包在目标设备上的 APK 路径（base.apk 与 split APKs），通过一条命令完成 */
    suspend fun remoteApkPaths(host: String, port: Int, packageName: String): List<String> = withContext(Dispatchers.IO) {
        val dadb = make(host, port, 8000, 20000)
        try {
            // 主用户查不到时逐个次要用户查询（工作资料、双开空间中的应用路径）
            var paths = emptyList<String>()
            for (user in remoteUsers(dadb)) {
                val out = runCatching { dadb.shell("pm path --user $user $packageName").output }.getOrDefault("")
                paths = out.lineSequence().map { it.trim() }.filter { it.startsWith("package:") }
                    .map { it.removePrefix("package:").trim() }.filter { it.isNotEmpty() }.toList()
                if (paths.isNotEmpty()) break
            }
            paths
        } finally {
            runCatching { dadb.close() }
        }
    }

    /**
     * 从目标设备逐个拉回 APK 文件；返回本地文件（按 remotePaths 顺序）。
     * dadb.pull 为不透明的同步协议传输，此处先通过 stat 获取总大小，再轮询本地文件
     * 长度回调字节进度（约 200ms 一次）；无法获取总大小时 totalBytes=0，仅显示已拉回的字节数。
     */
    suspend fun pullApks(
        host: String,
        port: Int,
        remotePaths: List<String>,
        localDir: File,
        onProgress: (ByteProgress) -> Unit = {}
    ): List<File> = withContext(Dispatchers.IO) {
        if (remotePaths.isEmpty()) throw IOException(L10n.get(R.string.devices_adb_peer_apk_not_found))
        localDir.mkdirs()
        val dadb = make(host, port, 8000, 180000)
        val conn = Closeable { runCatching { dadb.close() } }
        SyncCoordinator.register(conn)
        try {
            val sizes = remotePaths.map { rp ->
                runCatching {
                    dadb.shell("stat -c %s '$rp'").output.trim().toLongOrNull() ?: 0L
                }.getOrDefault(0L)
            }
            val totalBytes = sizes.sum()
            val startedAt = System.currentTimeMillis()
            var doneBytes = 0L
            remotePaths.mapIndexed { i, rp ->
                val name = rp.substringAfterLast('/').ifBlank { "apk_$i.apk" }
                val local = File(localDir, if (i == 0) name else "${i}_$name")
                val polling = java.util.concurrent.atomic.AtomicBoolean(true)
                val poller = Thread {
                    while (polling.get()) {
                        val cur = if (local.exists()) local.length() else 0L
                        onProgress(
                            ByteProgress(
                                doneBytes + cur,
                                totalBytes,
                                TransferPhase.SENDING,
                                startedAt,
                                System.currentTimeMillis()
                            )
                        )
                        Thread.sleep(200)
                    }
                }.apply {
                    isDaemon = true
                    start()
                }
                try {
                    dadb.pull(local, rp)
                } finally {
                    polling.set(false)
                }
                if (!local.exists() || local.length() == 0L) throw IOException(L10n.get(R.string.devices_adb_pull_failed, rp))
                doneBytes += local.length()
                onProgress(
                    ByteProgress(
                        doneBytes,
                        totalBytes,
                        TransferPhase.SENDING,
                        startedAt,
                        System.currentTimeMillis()
                    )
                )
                local
            }
        } finally {
            SyncCoordinator.unregister(conn)
            runCatching { dadb.close() }
        }
    }
}

/** 计数 Source：统计已读字节数并回调，供无 cmd 特性设备的推送进度使用。 */
internal class CountingSource(
    private val delegate: Source,
    private val onRead: (Long) -> Unit
) : Source {
    private var totalRead = 0L

    override fun read(sink: Buffer, byteCount: Long): Long {
        val read = delegate.read(sink, byteCount)
        if (read > 0) {
            totalRead += read
            onRead(totalRead)
        }
        return read
    }

    override fun timeout(): Timeout = delegate.timeout()

    override fun close() = delegate.close()
}
