package com.lh.appsync.adb

import android.content.Context
import android.util.Base64
import com.lh.appsync.R
import com.lh.appsync.data.Context
import com.lh.appsync.data.L10n
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.KeyManager
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509KeyManager
import javax.net.ssl.X509TrustManager
import org.conscrypt.Conscrypt

/**
 * Android 11+ 的“无线调试配对”（adb pair）。
 * 流程（与官方 adb pair 一致）：
 *   TLS1.3（客户端证书 = 内置 adbkey）→ 导出 key material("adb-label", 64)
 *   → SPAKE2(密码 = 6位配对码 + 导出密钥) → AES-128-GCM 加密交换 PeerInfo
 *   → 设备把内置公钥写入白名单。
 */
object WirelessPairing {

    private const val TAG = "WirelessPairing"
    private const val TYPE_SPAKE2_MSG: Byte = 0
    private const val TYPE_PEER_INFO: Byte = 1
    private const val PEER_INFO_SIZE = 8192
    private const val TYPE_ADB_RSA_PUB_KEY: Byte = 0
    private const val TYPE_ADB_DEVICE_GUID: Byte = 1
    private const val EXPORTED_KEY_SIZE = 64
    private const val EXPORTED_KEY_LABEL = "adb-label\u0000"

    data class Result(val ok: Boolean, val message: String)

    /** 阻塞；在 IO 线程调 */
    fun pair(ctx: Context, host: String, pairPort: Int, code: String): Result {
        val code6 = code.trim()
        if (code6.length != 6) return Result(false, L10n.get(R.string.devices_pair_code_must_be_6_digits))
        return try {
            val mat = AdbKeyAssets.load(ctx)
            val key = loadPrivateKey(mat.keyPem)
            val cert = parseCert(mat.certPem)
            val pubLine = mat.pubLine.toByteArray(StandardCharsets.US_ASCII)

            // 1) TLS1.3
            val raw = Socket()
            raw.connect(InetSocketAddress(host, pairPort), 4000)
            raw.soTimeout = 10000
            val km: X509KeyManager = buildKeyManager(key, cert)
            val ctxSsl = SSLContext.getInstance("TLS", Conscrypt.newProvider())
            ctxSsl.init(arrayOf<KeyManager>(km), arrayOf<TrustManager>(TrustAll()), SecureRandom())
            val sock = ctxSsl.socketFactory.createSocket(raw, host, pairPort, true) as SSLSocket
            sock.useClientMode = true
            sock.enabledProtocols = arrayOf("TLSv1.3")
            sock.soTimeout = 10000
            sock.startHandshake()

            val input = DataInputStream(sock.inputStream)
            val out = sock.outputStream

            // 2) 导出 key material
            val exported = Conscrypt.exportKeyingMaterial(sock, EXPORTED_KEY_LABEL, null, EXPORTED_KEY_SIZE)

            // 3) SPAKE2
            val pwd = code6.toByteArray(StandardCharsets.US_ASCII) + exported
            val spake = Spake2.newClient()
            val myMsg = spake.generateMsg(pwd)
            writeFrame(out, TYPE_SPAKE2_MSG, myMsg)
            val theirMsg = readFrame(input) ?: return closeWith(sock, false, L10n.get(R.string.devices_pair_timeout_no_peer_message))
            val keyMaterial = try {
                spake.processMsg(theirMsg, 64)
            } catch (t: Throwable) {
                return closeWith(sock, false, L10n.get(R.string.devices_pair_spake2_failed, short(t)))
            }

            // 4) AES-128-GCM
            val aesKey = hkdfSha256(keyMaterial, "adb pairing_auth aes-128-gcm key".toByteArray(StandardCharsets.US_ASCII), 16)
            val box = AesGcmBox(aesKey)

            // 5) PeerInfo
            val peerInfo = ByteArray(PEER_INFO_SIZE)
            peerInfo[0] = TYPE_ADB_RSA_PUB_KEY
            System.arraycopy(pubLine, 0, peerInfo, 1, minOf(pubLine.size, PEER_INFO_SIZE - 2))
            writeFrame(out, TYPE_PEER_INFO, box.encrypt(peerInfo))

            val theirEnc = readFrame(input) ?: return closeWith(sock, false, L10n.get(R.string.devices_pair_timeout_no_peer_confirmation))
            val theirInfo = try {
                box.decrypt(theirEnc)
            } catch (t: Throwable) {
                return closeWith(sock, false, L10n.get(R.string.devices_pair_code_wrong_or_expired))
            }
            closeWith(sock, true, "ok")
            if (theirInfo == null || theirInfo.isEmpty() || theirInfo[0] != TYPE_ADB_DEVICE_GUID) {
                return Result(false, L10n.get(R.string.devices_pair_unexpected_response))
            }
            Result(true, L10n.get(R.string.devices_pair_success))
        } catch (t: Throwable) {
            Result(false, L10n.get(R.string.sync_pairing_failed, short(t)))
        }
    }

    private fun closeWith(sock: SSLSocket, ok: Boolean, msg: String): Result {
        runCatching { sock.close() }
        return Result(ok, msg)
    }

    private fun short(t: Throwable): String {
        val m = t.message
        return if (!m.isNullOrBlank()) m else t.javaClass.simpleName
    }

    private fun loadPrivateKey(pem: String): PrivateKey {
        val body = pem.replace("-----BEGIN PRIVATE KEY-----", "").replace("-----END PRIVATE KEY-----", "").replace("\n", "").replace("\r", "").trim()
        val der = Base64.decode(body, Base64.DEFAULT)
        return KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(der))
    }

    private fun parseCert(pem: String): X509Certificate = CertificateFactory.getInstance("X.509").generateCertificate(
        ByteArrayInputStream(pem.toByteArray(StandardCharsets.UTF_8))
    ) as X509Certificate

    private fun buildKeyManager(key: PrivateKey, cert: X509Certificate): X509KeyManager {
        val chain = arrayOf(cert)
        return object : X509KeyManager {
            override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out java.security.Principal>?, socket: Socket?) = "adbkey"
            override fun chooseServerAlias(keyType: String?, issuers: Array<out java.security.Principal>?, socket: Socket?) = null
            override fun getCertificateChain(alias: String?) = if (alias == "adbkey") chain else null
            override fun getPrivateKey(alias: String?) = if (alias == "adbkey") key else null
            override fun getClientAliases(keyType: String?, issuers: Array<out java.security.Principal>?) = arrayOf("adbkey")
            override fun getServerAliases(keyType: String?, issuers: Array<out java.security.Principal>?) = null
        }
    }

    private class TrustAll : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    // ---- 帧协议：version(1) + type(1) + length(4 BE) ----
    private fun writeFrame(out: OutputStream, type: Byte, payload: ByteArray) {
        val len = payload.size
        val hdr = byteArrayOf(
            1,
            type,
            (len ushr 24).toByte(),
            (len ushr 16).toByte(),
            (len ushr 8).toByte(),
            len.toByte()
        )
        out.write(hdr)
        out.write(payload)
        out.flush()
    }

    private fun readFrame(input: DataInputStream): ByteArray? {
        val hdr = ByteArray(6)
        var off = 0
        while (off < 6) {
            val r = input.read(hdr, off, 6 - off)
            if (r < 0) return null
            off += r
        }
        if (hdr[0].toInt() != 1) return null
        val len = ((hdr[2].toLong() and 0xff) shl 24) or ((hdr[3].toLong() and 0xff) shl 16) or
            ((hdr[4].toLong() and 0xff) shl 8) or (hdr[5].toLong() and 0xff)
        if (len <= 0 || len > 2 * PEER_INFO_SIZE) return null
        val payload = ByteArray(len.toInt())
        var p = 0
        while (p < len) {
            val r = input.read(payload, p, (len - p).toInt())
            if (r < 0) return null
            p += r
        }
        return payload
    }

    // ---- AES-128-GCM（nonce = 8 字节 LE 序号 + 4 字节 0） ----
    private class AesGcmBox(private val key: ByteArray) {
        private var encSeq = 0L
        private var decSeq = 0L

        fun encrypt(data: ByteArray): ByteArray {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce(encSeq++)))
            return c.doFinal(data)
        }

        fun decrypt(data: ByteArray): ByteArray {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce(decSeq++)))
            return c.doFinal(data)
        }

        private fun nonce(seq: Long): ByteArray {
            val n = ByteArray(12)
            for (i in 0 until 8) n[i] = (seq ushr (8 * i)).toByte()
            return n
        }
    }

    private fun hkdfSha256(ikm: ByteArray, info: ByteArray, outLen: Int): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(ByteArray(32), "HmacSHA256"))
        val prk = mac.doFinal(ikm)
        mac.init(SecretKeySpec(prk, "HmacSHA256"))
        mac.update(info)
        mac.update(0x01)
        return mac.doFinal().copyOf(outLen)
    }
}
