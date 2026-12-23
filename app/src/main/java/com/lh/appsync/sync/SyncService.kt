package com.lh.appsync.sync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.lh.appsync.R
import com.lh.appsync.data.L10n
import com.lh.appsync.data.LocaleHelper
import com.lh.appsync.ui.MainActivity

/**
 * 同步期间的前台服务：
 *  - 向系统表明应用正在执行重要任务，降低应用切换至后台后被限流或终止进程的概率；
 *  - 持有 PARTIAL_WAKE_LOCK 与 WiFiLock，确保息屏后 CPU 与 Wi-Fi 不进入休眠，
 *    避免安装过程中 ADB 连接中断；
 *  - 通知栏显示当前进度（应用与设备），点击后可返回应用。
 * 停止同步由 SyncViewModel 调用 SyncService.stop() 实现，本服务不负责业务逻辑。
 */
class SyncService : Service() {

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.wrap(newBase))
    }

    companion object {
        private const val CHANNEL_ID = "sync_progress"
        private const val NOTIF_ID = 2001
        private const val ACTION_START = "com.lh.appsync.SYNC_START"
        private const val EXTRA_TEXT = "text"

        /** 启动前台服务并显示初始进度文本 */
        fun start(ctx: Context, text: String) {
            runCatching {
                val i = Intent(ctx, SyncService::class.java).setAction(ACTION_START).putExtra(EXTRA_TEXT, text)
                ContextCompat.startForegroundService(ctx, i)
            }
        }

        /** 更新进度通知（直接以相同 ID 调用 notify，无需再次调用 startService，在后台调用亦安全） */
        fun update(ctx: Context, text: String) {
            runCatching {
                val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.notify(NOTIF_ID, build(ctx, text))
            }
        }

        /** 结束同步：移除通知并释放唤醒锁 */
        fun stop(ctx: Context) {
            runCatching { ctx.stopService(Intent(ctx, SyncService::class.java)) }
        }

        private fun ensureChannel(ctx: Context) {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, L10n.get(R.string.sync_service_channel_name), NotificationManager.IMPORTANCE_LOW).apply {
                        description = L10n.get(R.string.sync_service_channel_description)
                        setShowBadge(false)
                    }
                )
            }
        }

        private fun build(ctx: Context, text: String): Notification {
            ensureChannel(ctx)
            val tap = PendingIntent.getActivity(
                ctx,
                0,
                Intent(ctx, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            return NotificationCompat.Builder(ctx, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setContentTitle(L10n.get(R.string.sync_service_notification_title))
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .setContentIntent(tap)
                .build()
        }
    }

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        // CPU 保持唤醒：最长 30 分钟，正常同步结束时主动释放
        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AppSync:sync").apply {
                setReferenceCounted(false)
                acquire(30 * 60 * 1000L)
            }
        }
        // 保持 Wi-Fi 高性能模式：使用 Wi-Fi 锁（而非多播锁），息屏时不中断数据传输
        runCatching {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "AppSync:wifi").apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val text = intent?.getStringExtra(EXTRA_TEXT) ?: L10n.get(R.string.sync_service_syncing)
        val notif = build(this, text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // Android 10 及以上版本以指定类型启动前台服务；须与 Manifest 中的 foregroundServiceType="dataSync" 对应
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, notif)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        runCatching { wifiLock?.takeIf { it.isHeld }?.release() }
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        wifiLock = null
        wakeLock = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}
