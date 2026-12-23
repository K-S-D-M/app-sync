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
 *  - 让系统知道“正在干正事”，降低 App 切后台后被限流/杀进程的概率；
 *  - 持有一把 PARTIAL_WAKE_LOCK + WiFiLock，保证息屏后 CPU 和 WiFi 不休眠，
 *    避免装到一半 ADB 连接被断掉；
 *  - 通知栏显示当前进度（应用/设备），点击可回到 App。
 * 停止同步由 SyncViewModel 调 SyncService.stop()，本服务不负责业务逻辑。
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

        /** 启动前台服务并显示初始进度文案 */
        fun start(ctx: Context, text: String) {
            runCatching {
                val i = Intent(ctx, SyncService::class.java).setAction(ACTION_START).putExtra(EXTRA_TEXT, text)
                ContextCompat.startForegroundService(ctx, i)
            }
        }

        /** 更新进度通知（直接 notify 同 ID，不需要再次 startService，后台调用也安全） */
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
        // CPU 保持唤醒：30 分钟上限兜底，正常同步结束会主动释放
        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AppSync:sync").apply {
                setReferenceCounted(false)
                acquire(30 * 60 * 1000L)
            }
        }
        // WiFi 保持高性能：在 WiFi 锁（不是多播锁），息屏时不断流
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
            // Android 10+ 带类型启动前台服务；必须与 Manifest 里的 foregroundServiceType="dataSync" 对应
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
