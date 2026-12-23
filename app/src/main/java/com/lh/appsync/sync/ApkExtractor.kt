package com.lh.appsync.sync

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.StatFs
import com.lh.appsync.R
import com.lh.appsync.data.L10n
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * 取得已安装应用的 APK 文件（base + splits）。
 *
 * 免复制直传：/data/app/<hash>/<pkg>/base.apk 对 other 权限位可读时，直接将
 * sourceDir 与 splitSourceDirs 原文件交由发送端流式读取，不再预先复制一份至
 * cacheDir（对于大型应用，可节省磁盘空间与时间）。仅在源文件不可读时回退至复制，
 * 复制前先检查缓存分区剩余空间。
 */
object ApkExtractor {

    data class Result(
        /** 临时复制目录；直传时为 null（不得删除源文件） */
        val dir: File?,
        val apkFiles: List<File>,
        val totalBytes: Long,
        val copied: Boolean
    ) {
        /** 使用后清理：仅删除自行复制的临时目录，不得修改直传源文件 */
        fun cleanup() {
            if (copied) dir?.let { runCatching { it.deleteRecursively() } }
        }
    }

    fun extract(context: Context, packageName: String): Result {
        val pm = context.packageManager
        val info = if (Build.VERSION.SDK_INT >= 33) {
            pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(packageName, 0)
        }
        val ai = info.applicationInfo ?: throw IllegalStateException("no applicationInfo for $packageName")

        val paths = mutableListOf<String>()
        ai.sourceDir?.let { paths.add(it) }
        ai.splitSourceDirs?.let { paths.addAll(it) }
        val sources = paths.filterNotNull().distinct().map { File(it) }
            .filter { it.exists() && it.length() > 0 }
        if (sources.isEmpty()) throw IllegalStateException(L10n.get(R.string.sync_extract_cannot_read_apk, packageName))

        // 直传：全部源文件可读时直接使用
        if (sources.all { it.canRead() }) {
            return Result(null, sources, sources.sumOf { it.length() }, copied = false)
        }

        // 回退至复制：先检查空间
        val total = sources.sumOf { it.length() }
        val free = runCatching { StatFs(context.cacheDir.absolutePath).availableBytes }.getOrDefault(Long.MAX_VALUE)
        if (free < total) {
            throw IllegalStateException(
                L10n.get(R.string.sync_extract_insufficient_local_space, ByteProgress.formatBytes(total), ByteProgress.formatBytes(free))
            )
        }
        val outDir = File(context.cacheDir, "apk_export/$packageName")
        if (outDir.exists()) outDir.deleteRecursively()
        outDir.mkdirs()
        val files = mutableListOf<File>()
        var copiedBytes = 0L
        for (src in sources) {
            if (!src.canRead()) continue
            val dst = File(outDir, src.name)
            copy(src, dst)
            files.add(dst)
            copiedBytes += dst.length()
        }
        if (files.isEmpty()) throw IllegalStateException(L10n.get(R.string.sync_extract_cannot_read_apk, packageName))
        return Result(outDir, files, copiedBytes, copied = true)
    }

    /** 本设备应用签名摘要（SHA-256 十六进制），供预检比对；无法获取时返回 null */
    fun localSignerDigest(context: Context, packageName: String): String? = runCatching {
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val info = if (Build.VERSION.SDK_INT >= 33) {
            pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(packageName, flags)
        }
        val sig = if (Build.VERSION.SDK_INT >= 28) {
            info.signingInfo?.apkContentsSigners?.firstOrNull()
        } else {
            @Suppress("DEPRECATION")
            info.signatures?.firstOrNull()
        } ?: return null
        java.security.MessageDigest.getInstance("SHA-256").digest(sig.toByteArray())
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }.getOrNull()

    /** 复制后校验字节数一致，避免读取到截断文件 */
    private fun copy(src: File, dst: File) {
        FileInputStream(src).use { input ->
            FileOutputStream(dst).use { output ->
                val buf = ByteArray(1 shl 20)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    output.write(buf, 0, n)
                }
                output.flush()
            }
        }
        if (dst.length() != src.length()) {
            throw IllegalStateException(L10n.get(R.string.sync_extract_copy_length_mismatch, src.name, src.length(), dst.length()))
        }
    }
}
