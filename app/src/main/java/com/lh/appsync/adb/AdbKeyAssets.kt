package com.lh.appsync.adb

import android.content.Context
import com.lh.appsync.data.AppLogger
import dadb.AdbKeyPair
import java.io.File
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.cert.CertificateFactory
import java.security.interfaces.RSAPublicKey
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
     *
     * 自愈策略：文件齐全但校验不通过（损坏或不配套）时重新生成；
     * 仅缺证书或标记时先尝试以现有私钥补发证书，保留已获目标设备授权的密钥，
     * 补发失败再整体重新生成。避免单次生成失败后每次启动重复崩溃。
     */
    @Synchronized
    private fun ensureFiles(ctx: Context): File {
        val dir = dirOf(ctx)
        val marker = File(dir, MARKER)
        val pem = File(dir, "adbkey.pem")
        val cert = File(dir, "adbcert.pem")
        val pub = File(dir, "adbkey.pub")

        if (marker.exists() && pem.exists() && pub.exists() && cert.exists()) {
            if (runCatching { validate(pem, cert, pub) }.isSuccess) return dir
            AppLogger.w("AdbKey", "现有 ADB 密钥文件校验不通过，重新生成")
        } else if (pem.exists() && pub.exists()) {
            // 上次生成中途失败（如证书生成异常）留下的半成品：以现有私钥补发证书
            val salvaged = runCatching {
                cert.writeText(AdbCert.generatePem(parsePrivateKey(pem.readText())))
                validate(pem, cert, pub)
                marker.writeText("v2")
            }
            if (salvaged.isSuccess) return dir
            AppLogger.w("AdbKey", "现有 ADB 私钥补发证书失败，重新生成：${salvaged.exceptionOrNull()?.message}")
        }

        // 删除旧版本从 assets 复制的固定密钥（已公开，必须作废）或已损坏的文件
        listOf(pem, cert, pub, marker).forEach { runCatching { it.delete() } }

        // 1) 使用 dadb 内置生成器生成 PKCS8 私钥 PEM 与 ADB 格式公钥
        AdbKeyPair.generate(pem, pub)

        // 2) 将 dadb 默认写入的 " unknown@unknown" 注释替换为应用名称（仅影响显示，不影响密钥内容）
        val pubText = pub.readText()
        pub.writeText(pubText.replace(" unknown@unknown", " AppSync"))

        // 3) 使用新私钥即时签发自签证书
        cert.writeText(AdbCert.generatePem(parsePrivateKey(pem.readText())))

        // 4) 自检：证书可被系统解析，且公钥确与该私钥对应，避免不完整文件残留在磁盘
        validate(pem, cert, pub)

        marker.writeText("v2")
        return dir
    }

    /**
     * 校验密钥文件配套性：私钥可解析、证书可解析且其公钥与私钥对应、
     * dadb 可读取密钥对。任一不满足即抛出异常，由调用方决定自愈方式。
     * 公钥参数经 AdbCert.rsaPublicParams 还原，不依赖 RSAPrivateCrtKey 实现类。
     */
    private fun validate(pem: File, cert: File, pub: File) {
        val privateKey = parsePrivateKey(pem.readText())
        val x = cert.inputStream().use {
            CertificateFactory.getInstance("X.509").generateCertificate(it) as java.security.cert.X509Certificate
        }
        val certPub = x.publicKey as? RSAPublicKey
            ?: throw IllegalStateException("自签证书公钥不是 RSA 公钥")
        val (modulus, publicExponent) = AdbCert.rsaPublicParams(privateKey)
        check(certPub.modulus == modulus && certPub.publicExponent == publicExponent) {
            "生成的自签证书与私钥不匹配"
        }
        check(pub.readText().isNotBlank()) { "ADB 公钥文件为空" }
        AdbKeyPair.read(pem, pub)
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

    /**
     * 密钥对的兜底入口：生成或读取失败时记录日志并返回 null，调用方降级为
     * ADB 功能不可用，避免密钥问题导致应用启动崩溃。下次启动将再次尝试自愈。
     */
    fun keyPairOrNull(ctx: Context): AdbKeyPair? = runCatching { keyPair(ctx) }
        .onFailure { AppLogger.e("AdbKey", "ADB 密钥初始化失败，相关功能暂不可用：${it.message}") }
        .getOrNull()

    /** 供 dadb 使用的密钥对（私钥与 Android 格式公钥）；所有连接均须使用该密钥对，否则设备将持续返回 AUTH 并重试 */
    fun keyPair(ctx: Context): AdbKeyPair {
        cachedPair?.let { return it }
        val dir = ensureFiles(ctx)
        val pair = AdbKeyPair.read(File(dir, "adbkey.pem"), File(dir, "adbkey.pub"))
        cachedPair = pair
        return pair
    }
}
