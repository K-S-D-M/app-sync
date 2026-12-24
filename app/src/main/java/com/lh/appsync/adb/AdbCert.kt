package com.lh.appsync.adb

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
 * 设计原因：
 *   1. ADB 无线调试配对时，客户端须提供 TLS 客户端证书；
 *   2. adbkey 私钥改为首次运行时在设备本地随机生成（不再把密钥打包进 APK），
 *      因此证书须使用该新私钥即时签名，以与私钥匹配；
 *   3. Android SDK 未提供“生成 X.509 证书”的 API，此处按 DER 规范实现最小功能。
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
    private fun commonName(cn: String): ByteArray = seq(set(seq(tlv(0x06, byteArrayOf(0x55, 0x04, 0x03)), tlv(0x0C, cn.toByteArray(Charsets.UTF_8)))))

    /** AlgorithmIdentifier: sha256WithRSAEncryption (1.2.840.113549.1.1.11) + NULL 参数 */
    private val ALG_SHA256_RSA: ByteArray = seq(
        tlv(0x06, byteArrayOf(0x2A, 0x86.toByte(), 0x48, 0x86.toByte(), 0xF7.toByte(), 0x0D, 0x01, 0x01, 0x0B)),
        tlv(0x05, ByteArray(0))
    )

    // ---- DER 读取（仅用于解析 PKCS#8 私钥编码中的 RSA 公钥参数） ----

    /** 最小 DER 读取器：逐个读取 TLV，返回标签与内容字节 */
    private class DerReader(private val bytes: ByteArray) {
        private var pos = 0

        fun readTlv(): Pair<Int, ByteArray> {
            require(pos < bytes.size) { "DER 数据不完整" }
            val tag = bytes[pos++].toInt() and 0xFF
            require(pos < bytes.size) { "DER 数据不完整" }
            var len = bytes[pos++].toInt() and 0xFF
            if (len and 0x80 != 0) {
                val count = len and 0x7F
                require(count in 1..4 && pos + count <= bytes.size) { "DER 长度字段无效" }
                len = 0
                repeat(count) { len = (len shl 8) or (bytes[pos++].toInt() and 0xFF) }
            }
            require(pos + len <= bytes.size) { "DER 数据不完整" }
            val content = bytes.copyOfRange(pos, pos + len)
            pos += len
            return tag to content
        }
    }

    /**
     * 从 PKCS#8 编码中解析 RSA 模数与公钥指数。
     *
     * 背景：部分厂商 ROM（如华为 EMUI / Android 10）的 KeyFactory 解析 PKCS#8 后
     * 返回的私钥实现类不实现 RSAPrivateCrtKey，无法通过接口读取模数与公钥指数；
     * 但其 PKCS#8 编码本身完整，故直接解析编码：
     * PrivateKeyInfo ::= SEQUENCE { version, algorithm, OCTET STRING(RSAPrivateKey) }，
     * RSAPrivateKey ::= SEQUENCE { version, modulus, publicExponent, ... }。
     */
    internal fun rsaPublicParamsFromPkcs8(der: ByteArray): Pair<BigInteger, BigInteger> {
        val (outerTag, outer) = DerReader(der).readTlv()
        require(outerTag == 0x30) { "PKCS#8 编码无效" }
        val outerReader = DerReader(outer)
        outerReader.readTlv() // version
        outerReader.readTlv() // algorithm identifier
        val (octetTag, inner) = outerReader.readTlv()
        require(octetTag == 0x04) { "PKCS#8 编码无效" }
        val (innerTag, rsaPrivateKey) = DerReader(inner).readTlv()
        require(innerTag == 0x30) { "RSAPrivateKey 编码无效" }
        val reader = DerReader(rsaPrivateKey)
        reader.readTlv() // version
        val (modulusTag, modulus) = reader.readTlv()
        val (exponentTag, exponent) = reader.readTlv()
        require(modulusTag == 0x02 && exponentTag == 0x02) { "RSAPrivateKey 编码无效" }
        return BigInteger(modulus) to BigInteger(exponent)
    }

    /** 由私钥还原 RSA 公钥参数：优先使用 CRT 接口，不可用时解析 PKCS#8 编码 */
    internal fun rsaPublicParams(privateKey: PrivateKey): Pair<BigInteger, BigInteger> {
        if (privateKey is RSAPrivateCrtKey) {
            return privateKey.modulus to privateKey.publicExponent
        }
        val encoded = privateKey.encoded
            ?: throw IllegalArgumentException("私钥实现类不提供 PKCS#8 编码，无法生成证书")
        return rsaPublicParamsFromPkcs8(encoded)
    }

    /**
     * 用 [privateKey]（RSA，由 PKCS#8 解析得到）生成自签证书，返回 PEM 文本。
     *
     * @param validityDays 有效期天数（生效时间提前 1 天，以容忍设备时钟偏差，避免出现“证书尚未生效”）
     */
    fun generatePem(privateKey: PrivateKey, cn: String = "AppSync ADB", validityDays: Int = 3650): String {
        require(privateKey.algorithm.equals("RSA", ignoreCase = true)) { "只支持 RSA 私钥" }
        // 还原公钥参数后导出标准 SubjectPublicKeyInfo（DER）；
        // 不依赖私钥实现类是否实现 RSAPrivateCrtKey（部分厂商 ROM 不实现）
        val (modulus, publicExponent) = rsaPublicParams(privateKey)
        val rsaPub: PublicKey = KeyFactory.getInstance("RSA")
            .generatePublic(RSAPublicKeySpec(modulus, publicExponent))
        val spki = rsaPub.encoded

        val serial = BigInteger(128, SecureRandom()).abs().add(BigInteger.ONE)
        val now = System.currentTimeMillis()
        val notBefore = Date(now - 24L * 3600 * 1000)
        val notAfter = Date(now + validityDays.toLong() * 24 * 3600 * 1000)

        // TBSCertificate: version [0] EXPLICIT v3 = 2, serialNumber, signature,
        // issuer, validity, subject, subjectPublicKeyInfo
        val tbs = seq(
            tlv(0xA0, integer(BigInteger.valueOf(2))),
            integer(serial),
            ALG_SHA256_RSA,
            commonName(cn),
            seq(utcTime(notBefore), utcTime(notAfter)),
            commonName(cn),
            spki
        )

        // 使用私钥对 TBS 进行 SHA256withRSA 签名
        val sig = Signature.getInstance("SHA256withRSA").run {
            initSign(privateKey)
            update(tbs)
            sign()
        }

        // Certificate ::= SEQUENCE { tbsCertificate, signatureAlgorithm, signatureValue BIT STRING }
        val certDer = seq(tbs, ALG_SHA256_RSA, tlv(0x03, concat(byteArrayOf(0), sig)))

        // DER -> PEM（每行 64 个字符）
        val b64 = Base64.getMimeEncoder(64, "\n".toByteArray(Charsets.US_ASCII)).encodeToString(certDer)
        return "-----BEGIN CERTIFICATE-----\n$b64\n-----END CERTIFICATE-----\n"
    }
}
