package com.lh.appsync

import android.content.Context
import java.io.File

/**
 * 内置的 adb 密钥对（assets/adbkey/）：
 *   adbkey.pem  PKCS8 私钥（TLS 客户端证书用）
 *   adbcert.pem 自签 X509 证书
 *   adbkey.pub  ADB 公钥行（base64(android_pubkey) + " Administrator@AppSync"）
 * 配对成功后设备把该公钥写进 adb_keys 白名单，之后 dadb 连它就不用再授权。
 */
object AdbKeyAssets {
    private const val DIR = "adbkey"

    data class Material(val keyPem: String, val certPem: String, val pubLine: String)

    private var cached: Material? = null

    fun load(ctx: Context): Material {
        cached?.let { return it }
        val dir = File(ctx.filesDir, DIR).apply { mkdirs() }
        fun ensure(name: String): String {
            val f = File(dir, name)
            if (!f.exists() || f.length() == 0L) {
                ctx.assets.open("adbkey/$name").use { input ->
                    f.outputStream().use { input.copyTo(it) }
                }
            }
            return f.readText()
        }
        val m = Material(ensure("adbkey.pem"), ensure("adbcert.pem"), ensure("adbkey.pub"))
        cached = m
        return m
    }
}
