package com.lh.appsync

import com.lh.appsync.adb.AdbCert
import com.lh.appsync.adb.AdbMdns
import com.lh.appsync.adb.LanScanner
import com.lh.appsync.adb.NetCheck
import com.lh.appsync.adb.SelfAdb
import com.lh.appsync.adb.Spake2
import com.lh.appsync.adb.WirelessDebugQr
import com.lh.appsync.data.AppEntry
import com.lh.appsync.data.AppLogger
import com.lh.appsync.data.DeviceCompare
import com.lh.appsync.data.DeviceIdentity
import com.lh.appsync.data.InstallFailures
import com.lh.appsync.data.TargetDevice
import java.io.ByteArrayInputStream
import java.security.KeyPairGenerator
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPrivateCrtKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 纯 JVM 单元测试：覆盖不依赖 Android 运行环境的逻辑 */
class LogicTests {

    // ---------- 配对二维码解析 ----------
    @Test
    fun parseAdbPairingQr() {
        val p = WirelessDebugQr.parse("WIFI:T:ADB;S:ADB-PAIR-abc123;P:123456;;")
        assertNotNull(p)
        assertEquals("ADB-PAIR-abc123", p!!.serviceName)
        assertEquals("123456", p.password)
    }

    @Test
    fun rejectNonAdbQr() {
        assertNull(WirelessDebugQr.parse("WIFI:T:WPA;S:mywifi;P:secret;;"))
        assertNull(WirelessDebugQr.parse("https://example.com"))
    }

    // ---------- 安装失败归类 ----------
    @Test
    fun classifyInstallFailures() {
        assertEquals(
            InstallFailures.Kind.SIGNATURE_MISMATCH,
            InstallFailures.classify("Failure [INSTALL_FAILED_UPDATE_INCOMPATIBLE: Package x signatures do not match]").kind
        )
        assertEquals(
            InstallFailures.Kind.VERSION_DOWNGRADE,
            InstallFailures.classify("Failure [INSTALL_FAILED_VERSION_DOWNGRADE: Downgrade detected]").kind
        )
        assertEquals(
            InstallFailures.Kind.INSUFFICIENT_STORAGE,
            InstallFailures.classify("Failure [INSTALL_FAILED_INSUFFICIENT_STORAGE]").kind
        )
        assertEquals(
            InstallFailures.Kind.NO_MATCHING_ABIS,
            InstallFailures.classify("Failure [INSTALL_FAILED_NO_MATCHING_ABIS: Failed to extract native libraries]").kind
        )
        assertEquals(
            InstallFailures.Kind.CONNECTION,
            InstallFailures.classify("java.net.SocketTimeoutException: timeout").kind
        )
        assertEquals(InstallFailures.Kind.OTHER, InstallFailures.classify("something else").kind)
    }

    // ---------- 目标设备应用包列表解析与对比 ----------
    @Test
    fun parseRemotePackages() {
        val raw = """
            package:com.example.a versionCode:12
            package:com.example.b versionCode:345
            garbage line
        """.trimIndent()
        val map = DeviceCompare.parseRemotePackages(raw)
        assertEquals(2, map.size)
        assertEquals(12L, map["com.example.a"])
        assertEquals(345L, map["com.example.b"])
    }

    @Test
    fun parseUsers() {
        val raw = """
            Users:
                UserInfo{0:Owner:13} running
                UserInfo{10:Work:30} running
                UserInfo{999:dual:0} running
        """.trimIndent()
        assertEquals(listOf(0, 10, 999), DeviceCompare.parseUsers(raw))
        assertEquals(listOf(0), DeviceCompare.parseUsers("garbage"))
    }

    @Test
    fun compareKinds() {
        fun app(pkg: String, code: Long) = AppEntry(pkg, pkg, "1.0", code, false, emptyList(), 0L)
        val local = listOf(app("a", 10), app("b", 5), app("c", 7), app("d", 1))
        val remote = mapOf("a" to 10L, "b" to 3L, "c" to 9L, "e" to 2L)
        val kinds = DeviceCompare.compare(local, remote).associate { it.packageName to it.kind }
        assertEquals(DeviceCompare.DiffKind.SAME, kinds["a"])
        assertEquals(DeviceCompare.DiffKind.LOCAL_NEWER, kinds["b"])
        assertEquals(DeviceCompare.DiffKind.REMOTE_NEWER, kinds["c"])
        assertEquals(DeviceCompare.DiffKind.ONLY_LOCAL, kinds["d"])
        assertEquals(DeviceCompare.DiffKind.ONLY_REMOTE, kinds["e"])
    }

    // ---------- SPAKE2 自检（Alice 与 Bob 密钥一致、错误密码不一致及 2B 向量） ----------
    @Test
    fun spake2SelfTest() {
        val out = Spake2.selfTest()
        assertTrue(out, out.contains("OK"))
        assertTrue(out, out.contains("alice/bob key match: true"))
        assertTrue(out, out.contains("wrong pwd mismatch: true"))
    }

    // ---------- 代理 TUN fake-ip（198.18.0.0/15）识别 ----------
    @Test
    fun detectFakeIpRange() {
        assertTrue(NetCheck.isFakeIp("198.18.0.1"))
        assertTrue(NetCheck.isFakeIp("198.18.43.105"))
        assertTrue(NetCheck.isFakeIp("198.19.255.254"))
        assertFalse(NetCheck.isFakeIp("192.168.43.1"))
        assertFalse(NetCheck.isFakeIp("198.17.0.1"))
        assertFalse(NetCheck.isFakeIp("198.20.0.1"))
        assertFalse(NetCheck.isFakeIp(""))
        assertFalse(NetCheck.isFakeIp(null))
        assertFalse(NetCheck.isFakeIp("not-an-ip"))
    }

    // ---------- 扫描结果：仅保留经 ADB 验证可用且非本设备的设备 ----------
    @Test
    fun filterAvailableFoundDevices() {
        val list = listOf(
            LanScanner.FoundDevice("192.168.1.10", adbOk = true, deviceName = "REDMI K90"),
            LanScanner.FoundDevice("192.168.1.11", adbOk = false),
            LanScanner.FoundDevice("192.168.1.12", adbOk = null),
            LanScanner.FoundDevice("192.168.1.1", isSelf = true, adbOk = true),
            LanScanner.FoundDevice("192.168.1.20", adbOk = true, isGateway = true)
        )
        val avail = LanScanner.availableDevices(list)
        assertEquals(2, avail.size)
        assertEquals(listOf("192.168.1.10", "192.168.1.20"), avail.map { it.ip })
    }

    // ---------- 运行日志：环形上限、倒序查看、导出与清空 ----------
    @Test
    fun appLoggerBufferAndExport() {
        AppLogger.clear()
        AppLogger.i("T", "第一条")
        AppLogger.w("T", "第二条\n带换行")
        AppLogger.e("T", "第三条")
        val snap = AppLogger.snapshot()
        assertEquals(3, snap.size)
        assertEquals("第三条", snap[0].message) // 最新记录在前
        assertEquals(AppLogger.Level.E, snap[0].level)
        assertEquals("第二条 带换行", AppLogger.exportText().lines()[1].substringAfter("W/T "))
        AppLogger.clear()
        assertTrue(AppLogger.snapshot().isEmpty())
        assertEquals("", AppLogger.exportText())
    }

    // ---------- 自签证书生成：可被 JDK 解析、公钥与私钥匹配且签名可验证 ----------
    @Test
    fun selfSignedCertIsValid() {
        val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.genKeyPair()
        val pem = AdbCert.generatePem(kp.private as RSAPrivateCrtKey)
        assertTrue(pem.startsWith("-----BEGIN CERTIFICATE-----"))
        val cert = CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(pem.toByteArray())) as X509Certificate
        assertEquals(kp.public, cert.publicKey)
        cert.verify(kp.public) // 使用公钥验证签名，未抛出异常即视为通过
        assertTrue(cert.subjectX500Principal.name.contains("CN=AppSync ADB"))
        assertFalse(cert.notAfter.before(cert.notBefore))
    }

    // ---------- 非 CRT 私钥：部分厂商 ROM 解析 PKCS#8 后不实现 RSAPrivateCrtKey，
    // 须能直接从编码解析公钥参数，且证书生成不因此崩溃 ----------
    @Test
    fun rsaPublicParamsFromPkcs8() {
        val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.genKeyPair()
        val crt = kp.private as RSAPrivateCrtKey
        val (modulus, exponent) = AdbCert.rsaPublicParamsFromPkcs8(kp.private.encoded)
        assertEquals(crt.modulus, modulus)
        assertEquals(crt.publicExponent, exponent)

        // 模拟厂商 ROM 的非 CRT 私钥实现：仅暴露算法与 PKCS#8 编码
        val nonCrt = object : java.security.PrivateKey {
            override fun getAlgorithm() = "RSA"
            override fun getFormat() = "PKCS#8"
            override fun getEncoded() = kp.private.encoded
        }
        val (m2, e2) = AdbCert.rsaPublicParams(nonCrt)
        assertEquals(crt.modulus, m2)
        assertEquals(crt.publicExponent, e2)
    }

    // ---------- 本机自连 ADB 候选端点：仅保留本机地址，按优先级去重 ----------
    @Test
    fun selfAdbCandidatesOnlySelfHosts() {
        val own = setOf("192.168.1.10")
        val devices = listOf(
            TargetDevice(id = "a", name = "其他设备", host = "192.168.1.20", port = 41001),
            TargetDevice(id = "b", name = "本机条目", host = "192.168.1.10", port = 41002)
        )
        val mdns = listOf(
            AdbMdns.Svc("adb-other", "192.168.1.20", 41003),
            AdbMdns.Svc("adb-self", "192.168.1.10", 41004)
        )
        val result = SelfAdb.candidates(SelfAdb.Endpoint("192.168.1.10", 41000), devices, mdns, own)
        assertEquals(
            listOf(
                SelfAdb.Endpoint("192.168.1.10", 41000),
                SelfAdb.Endpoint("192.168.1.10", 41002),
                SelfAdb.Endpoint("192.168.1.10", 41004),
                SelfAdb.Endpoint("127.0.0.1", 5555),
                SelfAdb.Endpoint("192.168.1.10", 5555)
            ),
            result
        )
        assertTrue(SelfAdb.isSelfHost("127.0.0.1", own))
        assertFalse(SelfAdb.isSelfHost("192.168.1.20", own))
    }

    // ---------- 设备身份去重：同一设备多地址合并、同名标签区分 ----------
    @Test
    fun mergeDuplicateDevicesByAndroidId() {
        val older = TargetDevice(
            id = "a",
            name = "Phone",
            host = "192.168.1.20",
            model = "M1",
            lastConnected = 100L,
            androidId = "aid-1"
        )
        val newer = TargetDevice(
            id = "b",
            name = "Phone",
            host = "10.0.0.20",
            lastConnected = 200L,
            androidId = "aid-1"
        )
        val other = TargetDevice(id = "c", name = "Tablet", host = "192.168.1.30", androidId = "aid-2")
        val merged = DeviceIdentity.mergeDuplicates(listOf(older, other, newer))
        assertEquals(2, merged.size)
        // 保留最近连接的地址，元数据由旧记录补齐，顺序保持首次出现位置
        assertEquals("10.0.0.20", merged[0].host)
        assertEquals("M1", merged[0].model)
        assertEquals("Tablet", merged[1].name)
    }

    @Test
    fun mergeKeepsDevicesWithoutIdentity() {
        // 无稳定标识的同名记录不强行合并，避免误并同型号的不同设备
        val a = TargetDevice(id = "a", name = "Phone", host = "192.168.1.20")
        val b = TargetDevice(id = "b", name = "Phone", host = "192.168.2.20")
        assertEquals(2, DeviceIdentity.mergeDuplicates(listOf(a, b)).size)
        assertFalse(DeviceIdentity.isSameDevice(a, b))
    }

    @Test
    fun displayLabelDisambiguatesSameName() {
        val a = TargetDevice(id = "a", name = "Phone", host = "192.168.1.20")
        val b = TargetDevice(id = "b", name = "Phone", host = "172.16.0.20")
        val c = TargetDevice(id = "c", name = "Tablet", host = "192.168.1.30")
        val all = listOf(a, b, c)
        // 尾段相同则附末两段；名称唯一时不附尾段
        assertEquals("Phone · .1.20", DeviceIdentity.displayLabel(a, all))
        assertEquals("Phone · .0.20", DeviceIdentity.displayLabel(b, all))
        assertEquals("Tablet", DeviceIdentity.displayLabel(c, all))
        val d = TargetDevice(id = "d", name = "Phone", host = "192.168.1.21")
        assertEquals("Phone · .21", DeviceIdentity.displayLabel(d, listOf(a, d)))
    }
}
