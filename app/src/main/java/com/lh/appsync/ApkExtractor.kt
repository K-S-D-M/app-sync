package com.lh.appsync

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * 把已安装应用的 APK 拷出来。
 *
 * Android 10+ 上 /data/app/<hash>/<pkg>/base.apk 对 other 位可读
 * （r--r--r--，目录 other 位有 x 可穿越），所以普通 App 进程就能读，
 * 不需要 root / Shizuku。
 *
 * 商店分发的应用多数是 split APK（base + config.arm64_v8a + config.xxhdpi + 语言包），
 * 只拷 base.apk 装不上，必须把 applicationInfo.splitSourceDirs 全部拷齐。
 */
object ApkExtractor {

    data class Result(
        val dir: File,
        val apkFiles: List<File>,
        val totalBytes: Long,
    )

    fun extract(context: Context, packageName: String): Result {
        val pm = context.packageManager
        val info = if (Build.VERSION.SDK_INT >= 33) {
            pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            pm.getPackageInfo(packageName, 0)
        }
        val ai = info.applicationInfo ?: throw IllegalStateException("no applicationInfo for $packageName")

        val paths = mutableListOf<String>()
        ai.sourceDir?.let { paths.add(it) }
        ai.splitSourceDirs?.let { paths.addAll(it) }
        // splitPublicSourceDirs 也能拿到，但可能与 splitSourceDirs 重复，以 sourceDir 为准

        val outDir = File(context.cacheDir, "apk_export/$packageName")
        if (outDir.exists()) outDir.deleteRecursively()
        outDir.mkdirs()

        val files = mutableListOf<File>()
        var total = 0L
        paths.filterNotNull().distinct().forEach { path ->
            val src = File(path)
            if (!src.exists() || !src.canRead()) return@forEach
            val dst = File(outDir, src.name)
            copy(src, dst)
            files.add(dst)
            total += dst.length()
        }
        if (files.isEmpty()) throw IllegalStateException("无法读取 $packageName 的 APK（权限不足）")
        return Result(outDir, files, total)
    }

    /** 拷贝后校验字节数一致，避免读到截断文件 */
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
            throw IllegalStateException("拷贝长度不一致: ${src.name} ${src.length()} -> ${dst.length()}")
        }
    }
}
