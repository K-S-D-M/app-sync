package com.lh.appsync.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.lh.appsync.ui.ThemeMode
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject

private val Context.dataStore by preferencesDataStore("app_sync")

/** 目标设备与同步历史的持久化 */
class DeviceStore(private val context: Context) {

    private val KEY_DEVICES = stringPreferencesKey("devices")
    private val KEY_HISTORY = stringPreferencesKey("history")
    private val KEY_THEME = stringPreferencesKey("theme_mode")
    private val KEY_LANGUAGE = stringPreferencesKey("app_language")
    private val KEY_EXCLUDED = stringPreferencesKey("pending_excluded")
    private val KEY_SELF_ADB = stringPreferencesKey("self_adb_endpoint")

    /** 本机自连 ADB 端点（host:port），用于拉回后静默安装；未配对时为 null */
    suspend fun loadSelfAdbEndpoint(): Pair<String, Int>? {
        val raw = context.dataStore.data.first()[KEY_SELF_ADB] ?: return null
        val host = raw.substringBeforeLast(':', "")
        val port = raw.substringAfterLast(':', "").toIntOrNull() ?: return null
        return if (host.isNotBlank() && port in 1..65535) host to port else null
    }

    suspend fun saveSelfAdbEndpoint(host: String, port: Int) {
        context.dataStore.edit { it[KEY_SELF_ADB] = "$host:$port" }
    }

    suspend fun loadThemeMode(): ThemeMode {
        val raw = context.dataStore.data.first()[KEY_THEME] ?: return ThemeMode.SYSTEM
        return runCatching { ThemeMode.valueOf(raw) }.getOrDefault(ThemeMode.SYSTEM)
    }

    suspend fun saveThemeMode(mode: ThemeMode) {
        context.dataStore.edit { it[KEY_THEME] = mode.name }
    }

    suspend fun loadLanguage(): AppLanguage {
        val raw = context.dataStore.data.first()[KEY_LANGUAGE]
        return AppLanguage.fromName(raw)
    }

    suspend fun saveLanguage(language: AppLanguage) {
        context.dataStore.edit { it[KEY_LANGUAGE] = language.name }
        // 同步镜像供 attachBaseContext 在冷启动时读取（见 LocaleHelper）
        LocaleHelper.mirror(context, language)
    }

    suspend fun loadDevices(): List<TargetDevice> {
        val raw = context.dataStore.data.first()[KEY_DEVICES] ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                TargetDevice(
                    id = o.optString("id"),
                    name = o.optString("name"),
                    host = o.optString("host"),
                    port = o.optInt("port", 5555),
                    model = o.optString("model"),
                    marketName = o.optString("marketName"),
                    androidVersion = o.optString("androidVersion"),
                    lastSeen = o.optLong("lastSeen"),
                    lastConnected = o.optLong("lastConnected"),
                    enabled = o.optBoolean("enabled", true),
                    androidId = o.optString("androidId"),
                    serial = o.optString("serial")
                )
            }
        }.getOrDefault(emptyList())
    }

    suspend fun saveDevices(devices: List<TargetDevice>) {
        val arr = JSONArray()
        devices.forEach { d ->
            arr.put(
                JSONObject().apply {
                    put("id", d.id)
                    put("name", d.name)
                    put("host", d.host)
                    put("port", d.port)
                    put("model", d.model)
                    put("marketName", d.marketName)
                    put("androidVersion", d.androidVersion)
                    put("lastSeen", d.lastSeen)
                    put("lastConnected", d.lastConnected)
                    put("enabled", d.enabled)
                    put("androidId", d.androidId)
                    put("serial", d.serial)
                }
            )
        }
        context.dataStore.edit { it[KEY_DEVICES] = arr.toString() }
    }

    suspend fun loadHistory(): List<SyncRecord> = parseHistory(context.dataStore.data.first()[KEY_HISTORY])

    suspend fun appendHistory(records: List<SyncRecord>) {
        if (records.isEmpty()) return
        // 在 DataStore edit 变换内执行读取、修改与写入，避免并发追加时相互覆盖
        context.dataStore.edit { prefs ->
            val existing = parseHistory(prefs[KEY_HISTORY]).toMutableList()
            existing.addAll(0, records)
            prefs[KEY_HISTORY] = historyToJson(existing.take(500))
        }
    }

    private fun parseHistory(raw: String?): List<SyncRecord> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                SyncRecord(
                    id = o.optString("id"), timestamp = o.optLong("timestamp"),
                    deviceId = o.optString("deviceId"), deviceName = o.optString("deviceName"),
                    packageName = o.optString("packageName"), appLabel = o.optString("appLabel"),
                    versionName = o.optString("versionName"), versionCode = o.optLong("versionCode"),
                    success = o.optBoolean("success"), message = o.optString("message")
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun historyToJson(records: List<SyncRecord>): String {
        val arr = JSONArray()
        records.forEach { r ->
            arr.put(
                JSONObject().apply {
                    put("id", r.id)
                    put("timestamp", r.timestamp)
                    put("deviceId", r.deviceId)
                    put("deviceName", r.deviceName)
                    put("packageName", r.packageName)
                    put("appLabel", r.appLabel)
                    put("versionName", r.versionName)
                    put("versionCode", r.versionCode)
                    put("success", r.success)
                    put("message", r.message)
                }
            )
        }
        return arr.toString()
    }

    /** 待同步忽略名单（包名集合，持久化） */
    suspend fun loadExcluded(): Set<String> {
        val raw = context.dataStore.data.first()[KEY_EXCLUDED] ?: return emptySet()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotEmpty() }.toSet()
        }.getOrDefault(emptySet())
    }

    suspend fun saveExcluded(excluded: Set<String>) {
        context.dataStore.edit { it[KEY_EXCLUDED] = JSONArray(excluded.toList()).toString() }
    }

    suspend fun clearHistory() {
        context.dataStore.edit { it[KEY_HISTORY] = "[]" }
    }
}
