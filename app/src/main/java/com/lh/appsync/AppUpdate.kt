package com.lh.appsync

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

/**
 * 项目主页、版本更新检查与应用内下载安装。
 * 检查与下载均支持 GitHub 直连 + 国内镜像自动回退；仅访问公开仓库的 releases/latest。
 */
object AppUpdate {
    const val PROJECT_URL = "https://github.com/K-S-D-M/app-sync"
    const val RELEASES_URL = "https://github.com/K-S-D-M/app-sync/releases"
    private const val API_PATH = "repos/K-S-D-M/app-sync/releases/latest"
    private const val RELEASE_DOWNLOAD = "https://github.com/K-S-D-M/app-sync/releases/download"

    // 镜像站：仅用于加速访问公开仓库，按可用性回退
    private val API_SOURCES = listOf(
        "https://api.github.com/$API_PATH",
        "https://gh-proxy.com/https://api.github.com/$API_PATH",
    )
    private val DOWNLOAD_PREFIXES = listOf("", "https://gh-proxy.com/", "https://ghproxy.net/")

    data class Release(val version: String, val url: String, val downloadUrl: String, val notes: String)

    sealed interface CheckResult {
        data class Update(val release: Release) : CheckResult
        data object UpToDate : CheckResult
        data class Error(val message: String) : CheckResult
    }

    sealed interface DownloadResult {
        data class Ready(val file: File) : DownloadResult
        data class Failed(val message: String) : DownloadResult
    }

    /** 同步执行网络请求，需在 Dispatchers.IO 中调用 */
    fun check(currentVersion: String): CheckResult {
        var lastErr = "无法连接 GitHub，请检查网络"
        for (api in API_SOURCES) {
            val text = httpGet(api, 8000) ?: continue
            try {
                val obj = JSONObject(text)
                val tag = obj.optString("tag_name", "").trim().removePrefix("v").removePrefix("V")
                if (tag.isEmpty()) { lastErr = "无法解析版本号"; continue }
                val url = obj.optString("html_url", RELEASES_URL).ifBlank { RELEASES_URL }
                val notes = obj.optString("body", "").trim()
                val dl = findApkUrl(obj.optJSONArray("assets"))
                    ?: "$RELEASE_DOWNLOAD/v$tag/app-release.apk"
                if (isNewer(tag, currentVersion)) return CheckResult.Update(Release(tag, url, dl, notes))
                return CheckResult.UpToDate
            } catch (e: Exception) {
                lastErr = e.message ?: e.javaClass.simpleName
            }
        }
        return CheckResult.Error(lastErr)
    }

    /** 同步下载 APK，多源回退；onProgress 回调 0..100；需在 Dispatchers.IO 中调用 */
    fun downloadApk(downloadUrl: String, onProgress: (Int) -> Unit): DownloadResult {
        val dir = updateDir() ?: return DownloadResult.Failed("无法创建下载目录")
        var lastErr = "下载失败"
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
                if (code != 200) { lastErr = "HTTP $code"; continue }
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
                // 校验是 ZIP/APK 魔数 PK，避免把错误页当 APK 装
                val header = ByteArray(2)
                val fis = FileInputStream(tmp)
                val got = fis.read(header)
                fis.close()
                if (got < 2 || header[0] != 0x50.toByte() || header[1] != 0x4B.toByte()) {
                    lastErr = "下载内容不是有效安装包"
                    tmp.delete()
                    continue
                }
                val apk = File(dir, "app-release-latest.apk")
                if (apk.exists()) apk.delete()
                if (!tmp.renameTo(apk)) { lastErr = "保存安装包失败"; tmp.delete(); continue }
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

    /** 调起系统安装器；若未授权「安装未知应用」，先跳转到系统授权页 */
    fun installApk(context: Context, file: File): Boolean {
        if (!context.packageManager.canRequestPackageInstalls()) {
            runCatching {
                val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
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
            AppLogger.w("AppUpdate", "调起安装失败：${e.message}")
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

    private fun findApkUrl(assets: org.json.JSONArray?): String? {
        if (assets == null) return null
        for (i in 0 until assets.length()) {
            val a = assets.optJSONObject(i) ?: continue
            val name = a.optString("name", "")
            if (name.endsWith(".apk", ignoreCase = true)) {
                return a.optString("browser_download_url", "").ifBlank { null }
            }
        }
        return null
    }

    /** 纯 JVM 版本号比较：a 是否高于 b（形如 1.7.6，可带 v 前缀） */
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
