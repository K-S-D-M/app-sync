package com.lh.appsync.agent

import android.content.Context
import com.lh.appsync.adb.LanScanner
import com.lh.appsync.data.Context
import java.security.SecureRandom
import java.util.Locale

/**
 * Agent 外部接口的配置：开关、端口、Bearer 鉴权 token。
 * token 首次访问时自动生成并持久化，设置页可查看/重置；默认关闭服务，用户主动开启。
 */
object AgentApiConfig {
    private const val PREF = "agent_api"
    private const val K_TOKEN = "token"
    private const val K_PORT = "port"
    private const val K_ENABLED = "enabled"
    const val DEFAULT_PORT = 1145

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    fun enabled(ctx: Context): Boolean = prefs(ctx).getBoolean(K_ENABLED, false)
    fun setEnabled(ctx: Context, v: Boolean) {
        prefs(ctx).edit().putBoolean(K_ENABLED, v).apply()
    }

    fun port(ctx: Context): Int = prefs(ctx).getInt(K_PORT, DEFAULT_PORT).coerceIn(1024, 65535)
    fun setPort(ctx: Context, v: Int) {
        prefs(ctx).edit().putInt(K_PORT, v.coerceIn(1024, 65535)).apply()
    }

    fun token(ctx: Context): String {
        val p = prefs(ctx)
        val existing = p.getString(K_TOKEN, "") ?: ""
        if (existing.isNotBlank()) return existing
        val bytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val generated = bytes.joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 0xff) }
        p.edit().putString(K_TOKEN, generated).apply()
        return generated
    }

    fun rotateToken(ctx: Context): String {
        prefs(ctx).edit().putString(K_TOKEN, "").apply()
        return token(ctx)
    }

    /** 当前可用的局域网本机 IP（仅供设置页展示地址） */
    fun localIp(ctx: Context): String? = LanScanner.inspect(ctx).wifiIp
}
