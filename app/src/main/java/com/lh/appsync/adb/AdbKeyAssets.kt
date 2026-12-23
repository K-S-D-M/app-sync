package com.lh.appsync.adb

import android.content.Context
import dadb.AdbKeyPair
import java.io.File
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64

/**
 * ADB 密钥对管理（密钥在设备本地生成，不再打包进 APK）。
 *
 * 背景：旧版本将固定的 adbkey.pem 私钥存放在 assets 中并随仓库公开，
 * 任何获得仓库内容的人均可使用该私钥登录已授权的目标设备，等同于公开后门。
 * 从本版本起：
 *   - 首次启动时使用 RSA 2048 即时生成密钥对；
 *   - 使用新私钥即时签发自签 X.509 证书（AdbCert），作为无线调试配对的 TLS 客户端证书；
 *   - 三个文件只保存在应用私有目录 filesDir/adbkey/ 下；
 *   - 自旧版本升级时，若检测到缺少 .generated_v2 标记，将删除旧的打包密钥并重新生成
 *     （旧密钥已泄露，必须作废；目标设备须重新扫码配对，或再次点击“允许调试”）。
 *
 * 文件说明：
 *   adbkey.pem  PKCS8 私钥（dadb 读取该文件以执行 ADB AUTH 与 TLS 客户端认证）
 *   adbkey.pub  ADB 公钥行（base64(RSAPublicKey 结构) + " 注释"）
 *   adbcert.pem 自签 X509 证书（PKCS8 私钥对应的公钥）
 */
object AdbKeyAssets {
    private const val DIR = "adbkey"
    private const val MARKER = ".generated_v2"

    data class Material(val keyPem: String, val certPem: String, val pubLine: String)

    @Volatile
    private var cached: Material? = null

    @Volatile
    private var cachedPair: AdbKeyPair? = null

    private fun dirOf(ctx: Context): File = File(ctx.filesDir, DIR).apply { mkdirs() }

    /**
     * 确保三个密钥文件均存在且相互配套；返回目录。
     * 首次运行（或自旧版本升级）时生成新密钥与证书，并写入标记文件。
     */
    @Synchronized
    private fun ensureFiles(ctx: Context): File {
        val dir = dirOf(ctx)
        val marker = File(dir, MARKER)
        val pem = File(dir, "adbkey.pem")
        val cert = File(dir, "adbcert.pem")
        val pub = File(dir, "adbkey.pub")

        if (!marker.exists() || !pem.exists() || !pub.exists() || !cert.exists()) {
            // 删除旧版本从 assets 复制的固定密钥（已公开，必须作废）
            listOf(pem, cert, pub, marker).forEach { runCatching { it.delete() } }

            // 1) 使用 dadb 内置生成器生成 PKCS8 私钥 PEM 与 ADB 格式公钥
            AdbKeyPair.generate(pem, pub)

            // 2) 将 dadb 默认写入的 " unknown@unknown" 注释替换为应用名称（仅影响显示，不影响密钥内容）
            val pubText = pub.readText()
            pub.writeText(pubText.replace(" unknown@unknown", " AppSync"))

            // 3) 使用新私钥即时签发自签证书
            val privateKey = parsePrivateKey(pem.readText())
            cert.writeText(AdbCert.generatePem(privateKey))

            // 4) 自检：证书可被系统解析，且公钥确与该私钥对应，避免不完整文件残留在磁盘
            val x = cert.inputStream().use {
                CertificateFactory.getInstance("X.509").generateCertificate(it) as java.security.cert.X509Certificate
            }
            val certPub = x.publicKey
            val rsaCrt = privateKey as java.security.interfaces.RSAPrivateCrtKey
            val derived = KeyFactory.getInstance("RSA")
                .generatePublic(java.security.spec.RSAPublicKeySpec(rsaCrt.modulus, rsaCrt.publicExponent))
            check(certPub == derived) { "生成的自签证书与私钥不匹配" }

            marker.writeText("v2")
        }
        return dir
    }

    /** 解析 PKCS8 PEM 私钥 */
    private fun parsePrivateKey(pem: String): PrivateKey {
        val body = pem
            .replace("-----BEGIN PRIVATE KEY-----", "")
            .replace("-----END PRIVATE KEY-----", "")
            .replace("\n", "")
            .replace("\r", "")
            .trim()
        val der = Base64.getDecoder().decode(body)
        return KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(der))
    }

    fun load(ctx: Context): Material {
        cached?.let { return it }
        val dir = ensureFiles(ctx)
        val m = Material(
            File(dir, "adbkey.pem").readText(),
            File(dir, "adbcert.pem").readText(),
            File(dir, "adbkey.pub").readText()
        )
        cached = m
        return m
    }

    /** 供 dadb 使用的密钥对（私钥与 Android 格式公钥）；所有连接均须使用该密钥对，否则设备将持续返回 AUTH 并重试 */
    fun keyPair(ctx: Context): AdbKeyPair {
        cachedPair?.let { return it }
        val dir = ensureFiles(ctx)
        val pair = AdbKeyPair.read(File(dir, "adbkey.pem"), File(dir, "adbkey.pub"))
        cachedPair = pair
        return pair
    }
}
