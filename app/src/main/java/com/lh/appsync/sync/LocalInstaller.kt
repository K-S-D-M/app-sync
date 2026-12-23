package com.lh.appsync.sync

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import com.lh.appsync.data.Context
import java.io.File

/**
 * 把从对方手机拉回来的 APK 装到本机。
 * 用 PackageInstaller 会话，系统会弹安装确认（Android 自带行为；本 App 不申请安装权限）。
 */
object LocalInstaller {

    private const val ACTION_RESULT = "com.lh.appsync.INSTALL_RESULT"

    /** 提交一组 APK（base + splits）到本机安装；返回 sessionId，失败抛异常 */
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
