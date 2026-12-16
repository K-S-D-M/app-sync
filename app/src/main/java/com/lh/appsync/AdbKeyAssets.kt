package com.lh.appsync

import android.content.Context
import dadb.AdbKeyPair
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

    private fun dirOf(ctx: Context): File = File(ctx.filesDir, DIR).apply { mkdirs() }

    /**
     * 总是以 assets 为准覆写 filesDir 下的三个文件。
     * 旧版本曾把不配对的 adbkey.pub 落到 filesDir，只在缺失时才写会一直沿用错的那份。
     */
    private fun syncFiles(ctx: Context): File {
        val dir = dirOf(ctx)
        listOf("adbkey.pem", "adbcert.pem", "adbkey.pub").forEach { name ->
            val f = File(dir, name)
            val asset = ctx.assets.open("adbkey/$name").use { it.readBytes() }
            if (!f.exists() || f.length() != asset.size.toLong() || f.readBytes().contentEquals(asset).not()) {
                f.outputStream().use { asset.copyTo(it) }
            }
        }
        return dir
    }

    fun load(ctx: Context): Material {
        cached?.let { return it }
        val dir = syncFiles(ctx)
        val m = Material(
            File(dir, "adbkey.pem").readText(),
            File(dir, "adbcert.pem").readText(),
            File(dir, "adbkey.pub").readText(),
        )
        cached = m
        return m
    }

    /** 给 dadb 用的密钥对（私钥 + Android 格式公钥），所有连接都必须用它，否则设备会不断回 AUTH 重试 */
    fun keyPair(ctx: Context): AdbKeyPair {
        load(ctx)
        val dir = dirOf(ctx)
        return AdbKeyPair.read(File(dir, "adbkey.pem"), File(dir, "adbkey.pub"))
    }
}
