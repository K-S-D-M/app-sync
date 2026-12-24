package com.lh.appsync.sync

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import java.io.File

/**
 * 将从目标设备拉回的 APK 安装至本设备（手动确认路径）。
 * 使用 PackageInstaller 会话，系统将显示安装确认对话框（Android 内置行为；本应用不申请安装权限）。
 * 本机已完成无线调试自配对时，拉回优先经本机 ADB 静默安装（见 adb/SelfAdb.kt），不经过此处。
 */
object LocalInstaller {

    private const val ACTION_RESULT = "com.lh.appsync.INSTALL_RESULT"

    /** 提交一组 APK（base 与 splits）至本设备安装；返回 sessionId，失败时抛出异常 */
    fun install(ctx: Context, packageName: String, files: List<File>): Int {
        val pi = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            val total = files.sumOf { it.length() }
            setSize(total)
        }
        val sessionId = pi.createSession(params)
        val session = pi.openSession(sessionId)
        try {
            files.forEachIndexed { i, f ->
                val name = when {
                    i == 0 -> "base.apk"
                    else -> "split_${f.nameWithoutExtension}.apk"
                }
                session.openWrite(name, 0, f.length()).use { out ->
                    f.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
            }
            val intent = Intent(ACTION_RESULT).setPackage(ctx.packageName)
                .putExtra(PackageInstaller.EXTRA_PACKAGE_NAME, packageName)
            val pending = PendingIntent.getBroadcast(
                ctx,
                sessionId,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            )
            session.commit(pending.intentSender)
        } finally {
            runCatching { session.close() }
        }
        return sessionId
    }
}
