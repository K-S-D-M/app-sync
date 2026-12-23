package com.lh.appsync.data

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.lh.appsync.App
import com.lh.appsync.BuildConfig
import com.lh.appsync.R
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import org.json.JSONObject

/**
 * 项目主页、版本更新检查与应用内下载安装。
 * 检查与下载均支持 GitHub 直连及国内镜像自动回退；仅访问公开仓库的 releases/latest。
 * 安全校验：Release 只附 APK，SHA-256 写在更新日志末尾（固定格式
 * `SHA256 (app-release.apk): <64位hex>`）。下载后须同时通过哈希、包名、
 * 版本号、签名证书四项校验，方可调用安装程序；无法从更新日志中解析哈希时，拒绝自动安装
 * （含旧版本 Release），提示用户前往发布页手动下载，避免镜像篡改。
 */
object AppUpdate {
    const val PROJECT_URL = "https://github.com/K-S-D-M/app-sync"
    const val RELEASES_URL = "https://github.com/K-S-D-M/app-sync/releases"
    private const val API_PATH = "repos/K-S-D-M/app-sync/releases/latest"
    private const val RELEASE_DOWNLOAD = "https://github.com/K-S-D-M/app-sync/releases/download"

    // 镜像站点：仅用于加速访问公开仓库，并按可用性回退
    private val API_SOURCES = listOf(
        "https://api.github.com/$API_PATH",
        "https://gh-proxy.com/https://api.github.com/$API_PATH"
    )
    private val DOWNLOAD_PREFIXES = listOf("", "https://gh-proxy.com/", "https://ghproxy.net/")

    data class Release(
        val version: String,
        val url: String,
        val downloadUrl: String,
        val notes: String,
        /** APK 文件名（Release 资产名称），用于匹配更新日志末尾的哈希行 */
        val apkName: String = "app-release.apk",
        /** 更新日志末尾声明的 APK SHA-256（小写十六进制）；为 null 时表示更新日志未声明 */
        val sha256: String? = null
    )

    sealed interface CheckResult {
        data class Update(val release: Release) : CheckResult
        data object UpToDate : CheckResult
        data class Error(val message: String) : CheckResult
    }

    sealed interface DownloadResult {
        data class Ready(val file: File) : DownloadResult
        data class Failed(val message: String) : DownloadResult
    }

    /** 同步执行网络请求，须在 Dispatchers.IO 中调用 */
    fun check(currentVersion: String): CheckResult {
        var lastErr = L10n.get(R.string.settings_update_cannot_connect_github)
        for (api in API_SOURCES) {
            val text = httpGet(api, 8000) ?: continue
            try {
                val obj = JSONObject(text)
                val tag = obj.optString("tag_name", "").trim().removePrefix("v").removePrefix("V")
                if (tag.isEmpty()) {
                    lastErr = L10n.get(R.string.settings_update_cannot_parse_version)
                    continue
                }
                val url = obj.optString("html_url", RELEASES_URL).ifBlank { RELEASES_URL }
                val notes = obj.optString("body", "").trim()
                val asset = findApkAsset(obj.optJSONArray("assets"))
                val dl = asset?.second ?: "$RELEASE_DOWNLOAD/v$tag/app-release.apk"
                val apkName = asset?.first ?: "app-release.apk"
                val sha = parseReleaseSha256(notes, apkName)
                if (isNewer(tag, currentVersion)) return CheckResult.Update(Release(tag, url, dl, notes, apkName, sha))
                return CheckResult.UpToDate
            } catch (e: Exception) {
                lastErr = e.message ?: e.javaClass.simpleName
            }
        }
        return CheckResult.Error(lastErr)
    }

    /**
     * 同步下载并校验 APK，支持多源回退；onProgress 回调范围为 0..100；须在 Dispatchers.IO 中调用。
     * 校验顺序：日志哈希存在 → 下载 → SHA-256 一致 → 包名/版本/签名与当前应用一致。
     * 任一校验未通过时，均删除文件并返回失败，且不调用安装程序。
     */
    fun downloadApk(release: Release, onProgress: (Int) -> Unit): DownloadResult {
        if (!BuildConfig.SELF_UPDATE) {
            return DownloadResult.Failed(L10n.get(R.string.settings_update_fdroid_no_in_app_update))
        }
        val expectedSha = release.sha256
            ?: return DownloadResult.Failed(L10n.get(R.string.settings_update_no_sha256_declared))
        val downloadUrl = release.downloadUrl
        val dir = updateDir() ?: return DownloadResult.Failed(L10n.get(R.string.settings_update_cannot_create_download_dir))
        var lastErr = L10n.get(R.string.settings_update_download_failed)
        for (prefix in DOWNLOAD_PREFIXES) {
            val candidate = prefix + downloadUrl
            var conn: HttpURLConnection? = null
            val tmp = File(dir, "update.apk.part")
            try {
                conn = URL(candidate).openConnection() as HttpURLConnection
                conn.requestMethod = "GET"
                conn.connectTimeout = 8000
                conn.readTimeout = 20000
                conn.instanceFollowRedirects = true
                val code = conn.responseCode
                if (code != 200) {
                    lastErr = "HTTP $code"
                    continue
                }
                val total = conn.contentLengthLong
                val buf = ByteArray(32 * 1024)
                var read = 0L
                val out = FileOutputStream(tmp)
                try {
                    val input = conn.inputStream
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        read += n
                        if (total > 0) onProgress(((read * 100) / total).toInt().coerceIn(0, 100))
                    }
                } finally {
                    out.close()
                }
                // 校验 ZIP/APK 魔数 PK，避免将错误页面作为 APK 安装
                val header = ByteArray(2)
                val fis = FileInputStream(tmp)
                val got = fis.read(header)
                fis.close()
                if (got < 2 || header[0] != 0x50.toByte() || header[1] != 0x4B.toByte()) {
                    lastErr = L10n.get(R.string.settings_update_download_not_valid_package)
                    tmp.delete()
                    continue
                }
                // 哈希校验：将下载文件与更新日志末尾声明的 SHA-256 进行比对（镜像源亦须通过此项校验）
                val actualSha = sha256Hex(tmp)
                if (!actualSha.equals(expectedSha, ignoreCase = true)) {
                    lastErr = L10n.get(R.string.settings_update_sha256_mismatch, expectedSha, actualSha)
                    AppLogger.w("AppUpdate", lastErr)
                    tmp.delete()
                    continue
                }
                // 包名、版本与签名校验：下载文件须为本应用的新版本，且与当前签名一致
                val verifyErr = verifyPackage(tmp, release)
                if (verifyErr != null) {
                    lastErr = verifyErr
                    AppLogger.w("AppUpdate", verifyErr)
                    tmp.delete()
                    continue
                }
                val apk = File(dir, "app-release-latest.apk")
                if (apk.exists()) apk.delete()
                if (!tmp.renameTo(apk)) {
                    lastErr = L10n.get(R.string.settings_update_save_package_failed)
                    tmp.delete()
                    continue
                }
                onProgress(100)
                return DownloadResult.Ready(apk)
            } catch (e: Exception) {
                lastErr = e.message ?: e.javaClass.simpleName
                tmp.delete()
            } finally {
                conn?.disconnect()
            }
        }
        return DownloadResult.Failed(lastErr)
    }

    /** 启动系统安装程序；若未授权“安装未知应用”，先跳转至系统授权页 */
    fun installApk(context: Context, file: File): Boolean {
        if (!context.packageManager.canRequestPackageInstalls()) {
            runCatching {
                val intent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
            }
            return false
        }
        return try {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        } catch (e: Exception) {
            AppLogger.w("AppUpdate", "启动安装程序失败：${e.message}")
            false
        }
    }

    private fun updateDir(): File? {
        val dir = App.instance?.getExternalFilesDir("updates") ?: return null
        return if (dir.exists() || dir.mkdirs()) dir else null
    }

    private fun httpGet(url: String, timeoutMs: Int): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = URL(url).openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.setRequestProperty("User-Agent", "AppSync/${BuildConfig.VERSION_NAME}")
            if (conn.responseCode != 200) return null
            val sb = StringBuilder()
            val reader = BufferedReader(InputStreamReader(conn.inputStream, StandardCharsets.UTF_8))
            try {
                var line: String?
                while (true) {
                    line = reader.readLine() ?: break
                    sb.append(line)
                }
            } finally {
                reader.close()
            }
            sb.toString()
        } catch (e: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    /** 在 Release 资产中查找 APK，返回文件名及下载地址 */
    private fun findApkAsset(assets: org.json.JSONArray?): Pair<String, String>? {
        if (assets == null) return null
        for (i in 0 until assets.length()) {
            val a = assets.optJSONObject(i) ?: continue
            val name = a.optString("name", "")
            if (name.endsWith(".apk", ignoreCase = true)) {
                val url = a.optString("browser_download_url", "").ifBlank { null } ?: continue
                return name to url
            }
        }
        return null
    }

    /**
     * 解析更新日志末尾的哈希行。约定固定格式（发布版本时写入更新日志末尾）：
     *   SHA256 (app-release.apk): <64位hex>
     * 亦兼容不带文件名的 `SHA256: <hex>`。包含文件名时，须与 APK 资产名称一致方可采信。
     */
    fun parseReleaseSha256(notes: String, apkName: String): String? {
        val withName = Regex("""(?im)^\s*SHA-?256\s*\(\s*([^)]+?)\s*\)\s*[:：]\s*([0-9a-fA-F]{64})\s*$""")
        withName.findAll(notes).forEach { m ->
            if (m.groupValues[1].trim().equals(apkName, ignoreCase = true)) {
                return m.groupValues[2].lowercase()
            }
        }
        val plain = Regex("""(?im)^\s*SHA-?256\s*[:：]\s*([0-9a-fA-F]{64})\s*$""")
        return plain.find(notes)?.groupValues?.get(1)?.lowercase()
    }

    /** 计算文件 SHA-256（小写十六进制） */
    fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    /** 校验下载文件的包名、版本号与签名证书；校验通过时返回 null，否则返回中文失败原因。 */
    private fun verifyPackage(apk: File, release: Release): String? {
        val ctx = App.instance ?: return L10n.get(R.string.settings_update_cannot_verify_no_context)
        val pm = ctx.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val archive = runCatching { pm.getPackageArchiveInfo(apk.absolutePath, flags) }.getOrNull()
            ?: return L10n.get(R.string.settings_update_cannot_parse_package)
        if (archive.packageName != ctx.packageName) {
            return L10n.get(R.string.settings_update_package_name_mismatch, archive.packageName)
        }
        val archiveVersion = (archive.versionName ?: "").removePrefix("v").removePrefix("V")
        if (archiveVersion != release.version) {
            return L10n.get(R.string.settings_update_package_version_mismatch, archiveVersion, release.version)
        }
        val current = runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                pm.getPackageInfo(ctx.packageName, PackageManager.PackageInfoFlags.of(flags.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(ctx.packageName, flags)
            }
        }.getOrNull() ?: return L10n.get(R.string.settings_update_cannot_read_current_signature)
        val archiveCerts = signingCertDigests(archive)
        val currentCerts = signingCertDigests(current)
        if (archiveCerts.isEmpty() || currentCerts.isEmpty() || archiveCerts != currentCerts) {
            return L10n.get(R.string.settings_update_signature_mismatch)
        }
        return null
    }

    private fun signingCertDigests(info: android.content.pm.PackageInfo): Set<String> {
        val signers = if (Build.VERSION.SDK_INT >= 28) {
            info.signingInfo?.apkContentsSigners
        } else {
            @Suppress("DEPRECATION")
            info.signatures
        } ?: return emptySet()
        return signers.map { sig ->
            MessageDigest.getInstance("SHA-256").digest(sig.toByteArray())
                .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        }.toSet()
    }

    /** 纯 JVM 版本号比较：判断 a 是否高于 b（形式如 1.7.6，可带 v 前缀） */
    fun isNewer(a: String, b: String): Boolean {
        val pa = a.trim().removePrefix("v").removePrefix("V").split('.').map { it.toIntOrNull() ?: 0 }
        val pb = b.trim().removePrefix("v").removePrefix("V").split('.').map { it.toIntOrNull() ?: 0 }
        val n = maxOf(pa.size, pb.size)
        for (i in 0 until n) {
            val x = pa.getOrElse(i) { 0 }
            val y = pb.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }
}
