package com.lh.appsync

import com.lh.appsync.adb.CountingSource
import com.lh.appsync.agent.AuthRateLimiter
import com.lh.appsync.agent.HttpRequest
import com.lh.appsync.data.AppUpdate
import com.lh.appsync.sync.ByteProgress
import com.lh.appsync.sync.PortParser
import com.lh.appsync.sync.Preflight
import com.lh.appsync.sync.Subnet
import com.lh.appsync.sync.TransferPhase
import java.io.ByteArrayInputStream
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import okio.Buffer
import okio.source
import org.junit.Assert.fail
import org.junit.Test

/** 鉴权与请求解析、更新校验、字节进度、预检、网段等纯逻辑测试 */
class SecurityAndProgressTests {

    // ---------- HTTP 请求解析（包含中文请求体按字节读取） ----------
    @Test
    fun parseRequestWithChineseBody() {
        val body = """{"name":"热点主机-测试","action":"update"}"""
        val raw = "POST /devices HTTP/1.1\r\nHost: 127.0.0.1\r\n" +
            "Authorization: Bearer abc123\r\n" +
            "Content-Length: ${body.toByteArray(Charsets.UTF_8).size}\r\n\r\n" + body
        val req = HttpRequest.read(ByteArrayInputStream(raw.toByteArray(Charsets.UTF_8)))!!
        assertEquals("POST", req.method)
        assertEquals("/devices", req.path)
        assertEquals(body, req.body)
        assertTrue(HttpRequest.isAuthorized(req.headers, "abc123"))
    }

    @Test
    fun authRejectsQueryTokenAndWrongToken() {
        val raw = "GET /status?token=abc123 HTTP/1.1\r\nHost: x\r\n\r\n"
        val req = HttpRequest.read(ByteArrayInputStream(raw.toByteArray()))!!
        assertFalse(HttpRequest.isAuthorized(req.headers, "abc123"))
        assertFalse(HttpRequest.isAuthorized(mapOf("authorization" to "Bearer wrong"), "abc123"))
        assertFalse(HttpRequest.isAuthorized(mapOf("authorization" to "Bearer abc123"), ""))
        assertTrue(HttpRequest.isAuthorized(mapOf("authorization" to "bearer abc123"), "abc123"))
    }

    @Test
    fun requestLimitsEnforced() {
        val bigBody = "POST /sync HTTP/1.1\r\nContent-Length: ${HttpRequest.MAX_BODY_BYTES + 1}\r\n\r\n"
        try {
            HttpRequest.read(ByteArrayInputStream(bigBody.toByteArray()))
            fail("应抛 413")
        } catch (e: HttpRequest.HttpError) {
            assertEquals(413, e.code)
        }
        val manyHeaders = buildString {
            append("GET / HTTP/1.1\r\n")
            repeat(HttpRequest.MAX_HEADERS + 1) { append("X-H$it: v\r\n") }
            append("\r\n")
        }
        try {
            HttpRequest.read(ByteArrayInputStream(manyHeaders.toByteArray()))
            fail("应抛 431")
        } catch (e: HttpRequest.HttpError) {
            assertEquals(431, e.code)
        }
    }

    @Test
    fun authRateLimiter() {
        val limiter = AuthRateLimiter(maxFailures = 3, windowMs = 60_000)
        assertFalse(limiter.recordFailure("1.2.3.4", 0))
        assertFalse(limiter.recordFailure("1.2.3.4", 1000))
        assertFalse(limiter.recordFailure("1.2.3.4", 2000))
        assertTrue(limiter.recordFailure("1.2.3.4", 3000))
        assertTrue(limiter.isLimited("1.2.3.4", 4000))
        assertFalse(limiter.isLimited("1.2.3.4", 100_000))
        limiter.recordSuccess("1.2.3.4")
        assertFalse(limiter.isLimited("1.2.3.4", 4000))
    }

    // ---------- 更新校验 ----------
    @Test
    fun parseReleaseSha256() {
        val hex = "a".repeat(64)
        val notes = "更新内容\n- 修复若干问题\n\nSHA256 (app-release.apk): $hex"
        assertEquals(hex, AppUpdate.parseReleaseSha256(notes, "app-release.apk"))
        assertNull(AppUpdate.parseReleaseSha256(notes, "other.apk"))
        assertEquals(hex, AppUpdate.parseReleaseSha256("日志\nSHA256: ${hex.uppercase()}", "app-release.apk"))
        assertNull(AppUpdate.parseReleaseSha256("没有哈希的旧日志", "app-release.apk"))
    }

    @Test
    fun sha256HexAndVersionCompare() {
        val f = File.createTempFile("appsync-test", ".bin")
        try {
            f.writeText("abc")
            assertEquals(
                "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                AppUpdate.sha256Hex(f)
            )
        } finally {
            f.delete()
        }
        assertTrue(AppUpdate.isNewer("1.8.0", "1.7.7"))
        assertTrue(AppUpdate.isNewer("v1.8.0", "1.7.7"))
        assertFalse(AppUpdate.isNewer("1.7.7", "1.7.7"))
        assertFalse(AppUpdate.isNewer("1.7.6", "1.7.7"))
    }

    // ---------- 字节进度 ----------
    @Test
    fun byteProgressDescribe() {
        val total = 500L * 1024 * 1024
        val sent = (237.4 * 1024 * 1024).toLong()
        val p = ByteProgress(sent, total, TransferPhase.SENDING, startedAtMs = 0, updatedAtMs = 13_000)
        assertEquals(47, p.percent)
        val text = p.describe()
        assertTrue(text.contains("237.4 MB"))
        assertTrue(text.contains("500.0 MB"))
        assertTrue(text.contains("47%"))
        assertTrue(text.contains("/s"))
        val done = ByteProgress(total, total, TransferPhase.INSTALLING, 0, 20_000)
        assertEquals(100, done.percent) // INSTALLING 文本来自字符串资源；单元测试无 Application，不校验文本内容
    }

    @Test
    fun countingSourceReportsCumulativeBytes() {
        val data = ByteArray(100_000) { (it % 251).toByte() }
        val reports = mutableListOf<Long>()
        val counting = CountingSource(data.inputStream().source()) { reports.add(it) }
        val sink = Buffer()
        var readTotal = 0L
        while (true) {
            val read = counting.read(sink, 16_384)
            if (read == -1L) break
            readTotal += read
        }
        counting.close()
        assertEquals(data.size.toLong(), readTotal)
        assertEquals(data.size.toLong(), sink.size)
        assertTrue(reports.isNotEmpty())
        assertEquals(data.size.toLong(), reports.last())
        assertTrue(reports.zipWithNext().all { (a, b) -> b > a })
    }

    // ---------- 预检 ----------
    @Test
    fun preflightDecisions() {
        val remote = Preflight.RemoteInfo(
            packages = mapOf("com.a" to 10L, "com.b" to 5L),
            abiList = listOf("arm64-v8a"),
            densityDpi = 480,
            freeBytes = 10L * 1024 * 1024
        )
        assertEquals(
            Preflight.Decision.SKIP_UP_TO_DATE,
            Preflight.check("com.a", 10, 1000, listOf("base.apk"), null, remote).decision
        )
        assertEquals(
            Preflight.Decision.SKIP_UP_TO_DATE,
            Preflight.check("com.a", 9, 1000, listOf("base.apk"), null, remote).decision
        )
        assertEquals(
            Preflight.Decision.PROCEED,
            Preflight.check("com.b", 6, 1000, listOf("base.apk", "split_config.arm64_v8a.apk"), null, remote).decision
        )
        assertEquals(
            Preflight.Decision.SKIP_ABI,
            Preflight.check("com.b", 6, 1000, listOf("base.apk", "split_config.x86_64.apk"), null, remote).decision
        )
        assertEquals(
            Preflight.Decision.SKIP_SPACE,
            Preflight.check("com.b", 6, 100L * 1024 * 1024, listOf("base.apk"), null, remote).decision
        )
        // 无法查询信息时不阻断
        assertEquals(
            Preflight.Decision.PROCEED,
            Preflight.check("com.c", 1, 1000, listOf("base.apk"), null, null).decision
        )
    }

    @Test
    fun parseDfAndSigner() {
        val df = "Filesystem 1K-blocks Used Available Use% Mounted on\n/dev/block/dm-1 1000000 400000 600000 40% /data"
        assertEquals(600000L * 1024, Preflight.parseDfFreeBytes(df))
        assertEquals(-1L, Preflight.parseDfFreeBytes("garbage"))
        val hex = "b".repeat(64)
        assertEquals(hex, Preflight.parseRemoteSigner("signatures:[$hex]"))
        assertNull(Preflight.parseRemoteSigner("no signer here"))
    }

    // ---------- 网段与端口 ----------
    @Test
    fun subnetHosts() {
        val hosts24 = Subnet.hosts("192.168.1.10", 24)
        assertEquals(254, hosts24.size)
        assertEquals("192.168.1.1", hosts24.first())
        assertEquals("192.168.1.254", hosts24.last())
        val hosts16 = Subnet.hosts("10.0.5.10", 16)
        assertEquals(Subnet.MAX_HOSTS, hosts16.size)
        assertTrue("10.0.5.10" in hosts16)
        assertEquals(listOf("192.168.1.1", "192.168.1.2"), Subnet.hosts("192.168.1.1", 30))
        assertTrue(Subnet.hosts("not-an-ip", 24).isEmpty())
    }

    @Test
    fun portParser() {
        assertEquals(listOf(5555), PortParser.parse("5555"))
        assertEquals(listOf(5000, 5001, 5002, 5555), PortParser.parse("5555,5000-5002"))
        assertEquals(listOf(5555), PortParser.parse("5555，abc，0，99999"))
        assertTrue(PortParser.parse("").isEmpty())
    }
}
