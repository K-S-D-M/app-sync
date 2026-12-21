package com.lh.appsync

import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.interfaces.RSAPrivateCrtKey
import java.security.spec.RSAPublicKeySpec
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * 自签 X.509 v3 证书生成器（纯 JVM，无第三方依赖）。
 *
 * 为什么需要它：
 *   1. ADB 无线调试配对时，客户端要出示一张 TLS 客户端证书；
 *   2. 现在 adbkey 私钥改为首次运行时在手机上随机生成（不再把密钥打包进 APK），
 *      所以证书也必须用这把新私钥现场签名，才能和私钥配对；
 *   3. Android SDK 没有内置“生成 X.509 证书”的 API，这里按 DER 规范手写最小实现。
 *
 * 只生成 sha256WithRSA 签名、CN=AppSync ADB 的自签证书。
 * （ADB 配对服务端不校验证书链，只要求证书公钥与握手时的私钥匹配。）
 */
object AdbCert {

    // ---- DER 基础编码 ----

    /** 拼接多个字节数组 */
    private fun concat(vararg parts: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        parts.forEach { out.write(it) }
        return out.toByteArray()
    }

    /** 写 DER 长度字段（短格式 <128 单字节，长格式 0x81/0x82 + 长度字节） */
    private fun writeLength(out: ByteArrayOutputStream, len: Int) {
        if (len < 0x80) {
            out.write(len)
        } else if (len <= 0xFF) {
            out.write(0x81)
            out.write(len)
        } else if (len <= 0xFFFF) {
            out.write(0x82)
            out.write((len ushr 8) and 0xFF)
            out.write(len and 0xFF)
        } else {
            out.write(0x83)
            out.write((len ushr 16) and 0xFF)
            out.write((len ushr 8) and 0xFF)
            out.write(len and 0xFF)
        }
    }

    /** 构造一个 TLV：tag + 长度 + 内容 */
    private fun tlv(tag: Int, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(tag)
        writeLength(out, content.size)
        out.write(content)
        return out.toByteArray()
    }

    private fun seq(vararg parts: ByteArray) = tlv(0x30, concat(*parts))
    private fun set(vararg parts: ByteArray) = tlv(0x31, concat(*parts))

    /** INTEGER：正整数（最高位为 1 时补一个 0x00 防止被当成负数） */
    private fun integer(value: BigInteger): ByteArray {
        var bytes = value.toByteArray()
        if (bytes.size > 1 && bytes[0] == 0.toByte() && (bytes[1].toInt() and 0x80) == 0) {
            bytes = bytes.copyOfRange(1, bytes.size)
        }
        return tlv(0x02, bytes)
    }

    /** UTCTime：格式 yyMMddHHmmssZ（UTC） */
    private fun utcTime(date: Date): ByteArray {
        val fmt = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("UTC")
        return tlv(0x17, fmt.format(date).toByteArray(Charsets.US_ASCII))
    }

    // ---- 固定算法标识 ----

    /** OID 2.5.4.3 = commonName，值用 UTF8String */
    private fun commonName(cn: String): ByteArray =
        seq(set(seq(tlv(0x06, byteArrayOf(0x55, 0x04, 0x03)), tlv(0x0C, cn.toByteArray(Charsets.UTF_8)))))

    /** AlgorithmIdentifier: sha256WithRSAEncryption (1.2.840.113549.1.1.11) + NULL 参数 */
    private val ALG_SHA256_RSA: ByteArray = seq(
        tlv(0x06, byteArrayOf(0x2A, 0x86.toByte(), 0x48, 0x86.toByte(), 0xF7.toByte(), 0x0D, 0x01, 0x01, 0x0B)),
        tlv(0x05, ByteArray(0)),
    )

    /**
     * 用 [privateKey]（RSA，PKCS#8 解析出来的）生成自签证书，返回 PEM 文本。
     *
     * @param validityDays 有效期天数（从当前时间往前留 1 天容错，避免设备时钟偏差导致“证书尚未生效”）
     */
    fun generatePem(privateKey: PrivateKey, cn: String = "AppSync ADB", validityDays: Int = 3650): String {
        require(privateKey is RSAPrivateCrtKey) { "只支持 RSA 私钥" }
        // 从私钥里的 CRT 参数还原公钥，再导出标准 SubjectPublicKeyInfo（DER）
        val rsaPub: PublicKey = KeyFactory.getInstance("RSA")
            .generatePublic(RSAPublicKeySpec(privateKey.modulus, privateKey.publicExponent))
        val spki = rsaPub.encoded

        val serial = BigInteger(128, SecureRandom()).abs().add(BigInteger.ONE)
        val now = System.currentTimeMillis()
        val notBefore = Date(now - 24L * 3600 * 1000)
        val notAfter = Date(now + validityDays.toLong() * 24 * 3600 * 1000)

        // TBSCertificate
        val tbs = seq(
            tlv(0xA0, integer(BigInteger.valueOf(2))), // version [0] EXPLICIT v3 = 2
            integer(serial),                            // serialNumber
            ALG_SHA256_RSA,                             // signature
            commonName(cn),                             // issuer
            seq(utcTime(notBefore), utcTime(notAfter)), // validity
            commonName(cn),                             // subject
            spki,                                       // subjectPublicKeyInfo
        )

        // 用私钥对 TBS 做 SHA256withRSA 签名
        val sig = Signature.getInstance("SHA256withRSA").run {
            initSign(privateKey)
            update(tbs)
            sign()
        }

        // Certificate ::= SEQUENCE { tbsCertificate, signatureAlgorithm, signatureValue BIT STRING }
        val certDer = seq(tbs, ALG_SHA256_RSA, tlv(0x03, concat(byteArrayOf(0), sig)))

        // DER -> PEM（64 字符一行）
        val b64 = Base64.getMimeEncoder(64, "\n".toByteArray(Charsets.US_ASCII)).encodeToString(certDer)
        return "-----BEGIN CERTIFICATE-----\n$b64\n-----END CERTIFICATE-----\n"
    }
}