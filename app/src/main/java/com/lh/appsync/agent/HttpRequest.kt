package com.lh.appsync.agent

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Agent HTTP 请求的纯逻辑解析与鉴权（可进行单元测试）：
 * - 按字节读取请求行、请求头与请求体，再以 UTF-8 解码（中文请求体不再因按字符数读取而误判超时）；
 * - 请求行、请求头数量与总长、请求体大小均设有上限；
 * - 鉴权仅接受 Authorization: Bearer <token>（回环地址亦不免除），并使用常量时间比较；
 * - 鉴权失败按来源 IP 限速。
 */
object HttpRequest {

    const val MAX_LINE_BYTES = 8192
    const val MAX_HEADERS = 64
    const val MAX_HEADER_BYTES = 16 * 1024
    const val MAX_BODY_BYTES = 4 * 1024 * 1024

    class HttpError(val code: Int, message: String) : IOException(message)

    data class Parsed(
        val method: String,
        val path: String,
        val query: Map<String, String>,
        val headers: Map<String, String>,
        val body: String
    )

    /** 从输入流读取完整请求；格式错误时抛出 HttpError（包含应返回的状态码）。 */
    fun read(input: InputStream): Parsed? {
        val buf = if (input is BufferedInputStream) input else BufferedInputStream(input)
        val requestLine = readLineBytes(buf, MAX_LINE_BYTES) ?: return null
        val parts = requestLine.split(" ")
        if (parts.size < 2) throw HttpError(400, "bad request")
        val method = parts[0].uppercase()
        val rawTarget = parts[1]
        if (rawTarget.length > MAX_LINE_BYTES) throw HttpError(414, "uri too long")
        val qIdx = rawTarget.indexOf('?')
        val path = if (qIdx >= 0) rawTarget.substring(0, qIdx) else rawTarget
        val query = if (qIdx >= 0) parseQuery(rawTarget.substring(qIdx + 1)) else emptyMap()

        val headers = HashMap<String, String>()
        var headerBytes = 0
        while (true) {
            val line = readLineBytes(buf, MAX_LINE_BYTES) ?: break
            if (line.isEmpty()) break
            headerBytes += line.length + 2
            if (headers.size >= MAX_HEADERS || headerBytes > MAX_HEADER_BYTES) {
                throw HttpError(431, "headers too large")
            }
            val c = line.indexOf(':')
            if (c > 0) headers[line.substring(0, c).trim().lowercase()] = line.substring(c + 1).trim()
        }

        val bodyLen = headers["content-length"]?.toIntOrNull() ?: 0
        if (bodyLen < 0) throw HttpError(400, "bad content-length")
        if (bodyLen > MAX_BODY_BYTES) throw HttpError(413, "body too large")
        val bodyBytes = ByteArray(bodyLen)
        var read = 0
        while (read < bodyLen) {
            val n = buf.read(bodyBytes, read, bodyLen - read)
            if (n < 0) break
            read += n
        }
        val body = String(bodyBytes, 0, read, StandardCharsets.UTF_8)
        return Parsed(method, path, query, headers, body)
    }

    /** 读取一行（以 \r\n 或 \n 结尾），按字节限制长度并以 UTF-8 解码；到达 EOF 且无数据时返回 null。 */
    private fun readLineBytes(input: InputStream, maxBytes: Int): String? {
        val out = ByteArrayOutputStream()
        var prevCr = false
        while (true) {
            val b = input.read()
            if (b < 0) {
                if (out.size() == 0 && !prevCr) return null
                break
            }
            if (prevCr) {
                if (b == '\n'.code) break
                // 单独的 \r 不是行尾，应将其作为普通字节补回
                out.write('\r'.code)
                prevCr = false
            }
            when (b) {
                '\r'.code -> prevCr = true
                '\n'.code -> break
                else -> {
                    out.write(b)
                    if (out.size() > maxBytes) throw HttpError(431, "line too long")
                }
            }
        }
        return String(out.toByteArray(), StandardCharsets.UTF_8)
    }

    fun parseQuery(raw: String): Map<String, String> {
        val out = HashMap<String, String>()
        raw.split("&").forEach { pair ->
            val i = pair.indexOf('=')
            if (i > 0) {
                val k = URLDecoder.decode(pair.substring(0, i), "UTF-8")
                val v = URLDecoder.decode(pair.substring(i + 1), "UTF-8")
                out[k] = v
            }
        }
        return out
    }

    /** 仅接受 Authorization: Bearer <token>；不接受 URL 参数 token。使用常量时间比较，以防范时序猜测。 */
    fun isAuthorized(headers: Map<String, String>, expectedToken: String): Boolean {
        if (expectedToken.isEmpty()) return false
        val auth = headers["authorization"] ?: return false
        val bearer = when {
            auth.startsWith("Bearer ") -> auth.removePrefix("Bearer ").trim()
            auth.startsWith("bearer ") -> auth.removePrefix("bearer ").trim()
            else -> return false
        }
        return MessageDigest.isEqual(
            bearer.toByteArray(StandardCharsets.UTF_8),
            expectedToken.toByteArray(StandardCharsets.UTF_8)
        )
    }
}

/** 鉴权失败限速：同一来源 IP 在时间窗口内失败次数过多时，暂时拒绝后续请求（429）。 */
class AuthRateLimiter(
    private val maxFailures: Int = 10,
    private val windowMs: Long = 60_000
) {
    private val failures = ConcurrentHashMap<String, ArrayDeque<Long>>()

    /** 记录一次鉴权失败；返回 true 表示已超过限额，应拒绝后续请求。 */
    fun recordFailure(ip: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        val q = failures.computeIfAbsent(ip) { ArrayDeque() }
        synchronized(q) {
            while (q.isNotEmpty() && nowMs - q.first() > windowMs) q.removeFirst()
            q.addLast(nowMs)
            return q.size > maxFailures
        }
    }

    fun isLimited(ip: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        val q = failures[ip] ?: return false
        synchronized(q) {
            while (q.isNotEmpty() && nowMs - q.first() > windowMs) q.removeFirst()
            return q.size > maxFailures
        }
    }

    fun recordSuccess(ip: String) {
        failures.remove(ip)
    }
}
