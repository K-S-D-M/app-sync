package com.lh.appsync.agent

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.lh.appsync.R
import com.lh.appsync.data.AppLogger
import com.lh.appsync.data.L10n
import com.lh.appsync.data.LocaleHelper
import com.lh.appsync.ui.MainActivity

/**
 * Agent 外部接口的前台服务：保持服务运行并承载 [AgentHttpServer]。
 * 由用户在设置页主动开启或关闭；服务不会随应用退出而自动停止（可在后台长期监听局域网请求）。
 */
class AgentApiService : Service() {

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.wrap(newBase))
    }

    companion object {
        private const val CHANNEL_ID = "agent_api"
        private const val NOTIF_ID = 2003
        private const val ACTION_START = "com.lh.appsync.AGENT_API_START"
        private const val ACTION_STOP = "com.lh.appsync.AGENT_API_STOP"
        const val ACTION_STATE_CHANGED = "com.lh.appsync.AGENT_API_STATE"

        @Volatile
        var running: Boolean = false

        fun start(ctx: Context) {
            runCatching {
                val i = Intent(ctx, AgentApiService::class.java).setAction(ACTION_START)
                ContextCompat.startForegroundService(ctx, i)
            }
        }

        fun stop(ctx: Context) {
            runCatching { ctx.stopService(Intent(ctx, AgentApiService::class.java)) }
        }

        /** 重启服务（修改端口或重置配置后生效）：延迟一段时间，以便先发送当前 HTTP 响应 */
        fun restart(ctx: Context) {
            Thread {
                try {
                    Thread.sleep(300)
                } catch (_: InterruptedException) {
                    return@Thread
                }
                stop(ctx)
                try {
                    Thread.sleep(200)
                } catch (_: InterruptedException) {
                    return@Thread
                }
                start(ctx)
            }.start()
        }
    }

    private var httpServer: AgentHttpServer? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        val app = application as android.app.Application
        val port = AgentApiConfig.port(app)
        val token = AgentApiConfig.token(app)
        val notif = build(app, port)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, notif)
        }

        httpServer?.stop()
        running = true
        httpServer = AgentHttpServer(app, port, token).apply {
            start { err ->
                AppLogger.e("AgentApi", err)
                stopSelf()
            }
        }
        sendState(true)
        AppLogger.i("AgentApi", "后台服务已启动，端口 $port")
        return START_STICKY
    }

    override fun onDestroy() {
        httpServer?.stop()
        httpServer = null
        running = false
        sendState(false)
        AppLogger.i("AgentApi", "后台服务已停止")
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    private fun sendState(active: Boolean) {
        runCatching { sendBroadcast(Intent(ACTION_STATE_CHANGED).setPackage(packageName).putExtra("active", active)) }
    }

    private fun build(ctx: Context, port: Int): Notification {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, L10n.get(R.string.agent_channel_name), NotificationManager.IMPORTANCE_LOW).apply {
                    description = L10n.get(R.string.agent_channel_description)
                    setShowBadge(false)
                }
            )
        }
        val tap = PendingIntent.getActivity(
            ctx,
            0,
            Intent(ctx, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(L10n.get(R.string.agent_notification_title))
            .setContentText(L10n.get(R.string.agent_notification_text, port))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(tap)
            .build()
    }
}
