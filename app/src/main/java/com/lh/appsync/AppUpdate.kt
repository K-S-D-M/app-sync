package com.lh.appsync

import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

/**
 * 项目主页与版本更新检查。
 * 通过 GitHub Releases API 获取最新正式版，与当前版本比较，供设置页「关于」使用。
 */
object AppUpdate {
    const val PROJECT_URL = "https://github.com/K-S-D-M/app-sync"
    const val RELEASES_URL = "https://github.com/K-S-D-M/app-sync/releases"
    private const val LATEST_API = "https://api.github.com/repos/K-S-D-M/app-sync/releases/latest"

    data class Release(val version: String, val url: String, val notes: String)

    sealed interface CheckResult {
        data class Update(val release: Release) : CheckResult
        data object UpToDate : CheckResult
        data class Error(val message: String) : CheckResult
    }

    /** 同步执行网络请求，需在 Dispatchers.IO 中调用 */
    fun check(currentVersion: String): CheckResult {
        var conn: HttpURLConnection? = null
        return try {
            conn = URL(LATEST_API).openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 8000
            conn.readTimeout = 8000
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.setRequestProperty("User-Agent", "AppSync/$currentVersion")
            val code = conn.responseCode
            if (code != 200) return CheckResult.Error("HTTP $code")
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
            val obj = JSONObject(sb.toString())
            val tag = obj.optString("tag_name", "").trim().removePrefix("v").removePrefix("V")
            if (tag.isEmpty()) return CheckResult.Error("无法解析版本号")
            val url = obj.optString("html_url", RELEASES_URL).ifBlank { RELEASES_URL }
            val notes = obj.optString("body", "").trim()
            if (isNewer(tag, currentVersion)) CheckResult.Update(Release(tag, url, notes))
            else CheckResult.UpToDate
        } catch (e: Exception) {
            CheckResult.Error(e.message ?: e.javaClass.simpleName)
        } finally {
            conn?.disconnect()
        }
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
