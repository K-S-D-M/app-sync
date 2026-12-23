package com.lh.appsync.adb

import android.content.Context
import com.lh.appsync.data.Context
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
 * 背景：旧版本把固定的 adbkey.pem 私钥放在 assets 里并随仓库公开，
 * 任何拿到仓库的人都能用这把私钥登录已经授权过的目标手机，等同于公开后门。
 * 从本版本起：
 *   - 首次启动时用 RSA 2048 现场生成密钥对；
 *   - 用新私钥现场签一张自签 X.509 证书（AdbCert）给无线调试配对当 TLS 客户端证书；
 *   - 三个文件只保存在应用私有目录 filesDir/adbkey/ 下；
 *   - 升级自旧版本时，检测到没有 .generated_v2 标记，会删掉旧的打包密钥并重新生成
 *     （旧密钥已泄露，必须作废；目标手机需要重新扫码配对或重新点一次“允许调试”）。
 *
 * 文件说明：
 *   adbkey.pem  PKCS8 私钥（dadb 读它做 ADB AUTH 和 TLS 客户端认证）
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
     * 保证三个密钥文件都存在且配套；返回目录。
     * 首次运行（或从旧版升级）时生成新密钥 + 证书，并写标记文件。
     */
    @Synchronized
    private fun ensureFiles(ctx: Context): File {
        val dir = dirOf(ctx)
        val marker = File(dir, MARKER)
        val pem = File(dir, "adbkey.pem")
        val cert = File(dir, "adbcert.pem")
        val pub = File(dir, "adbkey.pub")

        if (!marker.exists() || !pem.exists() || !pub.exists() || !cert.exists()) {
            // 删掉旧版本从 assets 拷出来的固定密钥（已公开，必须作废）
            listOf(pem, cert, pub, marker).forEach { runCatching { it.delete() } }

            // 1) 用 dadb 自带的生成器产出 PKCS8 私钥 PEM + ADB 格式公钥
            AdbKeyPair.generate(pem, pub)

            // 2) 把 dadb 默认写的 " unknown@unknown" 注释换成应用名（仅影响显示，不影响密钥内容）
            val pubText = pub.readText()
            pub.writeText(pubText.replace(" unknown@unknown", " AppSync"))

            // 3) 用新私钥现场签一张自签证书
            val privateKey = parsePrivateKey(pem.readText())
            cert.writeText(AdbCert.generatePem(privateKey))

            // 4) 自检：证书能被系统解析，且确实是这把私钥对应的公钥，避免半成品留在磁盘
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

    /** 给 dadb 用的密钥对（私钥 + Android 格式公钥），所有连接都必须用它，否则设备会不断回 AUTH 重试 */
    fun keyPair(ctx: Context): AdbKeyPair {
        cachedPair?.let { return it }
        val dir = ensureFiles(ctx)
        val pair = AdbKeyPair.read(File(dir, "adbkey.pem"), File(dir, "adbkey.pub"))
        cachedPair = pair
        return pair
    }
}
