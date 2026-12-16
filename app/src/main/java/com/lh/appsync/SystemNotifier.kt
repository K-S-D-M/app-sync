package com.lh.appsync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build

/** 安装类失败的系统通知（无权限或渠道不可用则静默失败，弹窗仍会显示） */
object SystemNotifier {
    private const val CHANNEL_ID = "sync_install_failures"

    fun notifyFailure(ctx: Context, title: String, subtitle: String, detail: String) {
        runCatching {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                    nm.createNotificationChannel(
                        NotificationChannel(CHANNEL_ID, "同步失败提醒", NotificationManager.IMPORTANCE_DEFAULT).apply {
                            description = "应用同步/安装失败时的提醒（签名冲突、版本降级、空间不足等）"
                        }
                    )
                }
            }
            val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                Notification.Builder(ctx, CHANNEL_ID) else @Suppress("DEPRECATION") Notification.Builder(ctx)
            builder.setSmallIcon(android.R.drawable.stat_notify_error)
                .setContentTitle(title)
                .setContentText("$subtitle：${detail.take(80)}")
                .setStyle(Notification.BigTextStyle().bigText("$subtitle\n$detail"))
                .setAutoCancel(true)
            nm.notify(System.currentTimeMillis().toInt(), builder.build())
        }
    }
}
