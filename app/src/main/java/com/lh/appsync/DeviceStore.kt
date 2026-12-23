package com.lh.appsync

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject

private val Context.dataStore by preferencesDataStore("app_sync")

/** 目标设备与同步历史的持久化 */
class DeviceStore(private val context: Context) {

    private val KEY_DEVICES = stringPreferencesKey("devices")
    private val KEY_HISTORY = stringPreferencesKey("history")
    private val KEY_THEME = stringPreferencesKey("theme_mode")

    suspend fun loadThemeMode(): ThemeMode {
        val raw = context.dataStore.data.first()[KEY_THEME] ?: return ThemeMode.SYSTEM
        return runCatching { ThemeMode.valueOf(raw) }.getOrDefault(ThemeMode.SYSTEM)
    }

    suspend fun saveThemeMode(mode: ThemeMode) {
        context.dataStore.edit { it[KEY_THEME] = mode.name }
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
                )
            }
        }.getOrDefault(emptyList())
    }

    suspend fun saveDevices(devices: List<TargetDevice>) {
        val arr = JSONArray()
        devices.forEach { d ->
            arr.put(JSONObject().apply {
                put("id", d.id); put("name", d.name); put("host", d.host); put("port", d.port)
                put("model", d.model); put("marketName", d.marketName); put("androidVersion", d.androidVersion)
                put("lastSeen", d.lastSeen); put("lastConnected", d.lastConnected)
                put("enabled", d.enabled)
            })
        }
        context.dataStore.edit { it[KEY_DEVICES] = arr.toString() }
    }

    suspend fun loadHistory(): List<SyncRecord> {
        val raw = context.dataStore.data.first()[KEY_HISTORY] ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                SyncRecord(
                    id = o.optString("id"),
                    timestamp = o.optLong("timestamp"),
                    deviceId = o.optString("deviceId"),
                    deviceName = o.optString("deviceName"),
                    packageName = o.optString("packageName"),
                    appLabel = o.optString("appLabel"),
                    versionName = o.optString("versionName"),
                    versionCode = o.optLong("versionCode"),
                    success = o.optBoolean("success"),
                    message = o.optString("message"),
                )
            }
        }.getOrDefault(emptyList())
    }

    suspend fun appendHistory(records: List<SyncRecord>) {
        val existing = loadHistory().toMutableList()
        existing.addAll(0, records)
        val trimmed = existing.take(500)
        val arr = JSONArray()
        trimmed.forEach { r ->
            arr.put(JSONObject().apply {
                put("id", r.id); put("timestamp", r.timestamp)
                put("deviceId", r.deviceId); put("deviceName", r.deviceName)
                put("packageName", r.packageName); put("appLabel", r.appLabel)
                put("versionName", r.versionName); put("versionCode", r.versionCode)
                put("success", r.success); put("message", r.message)
            })
        }
        context.dataStore.edit { it[KEY_HISTORY] = arr.toString() }
    }

    suspend fun clearHistory() {
        context.dataStore.edit { it[KEY_HISTORY] = "[]" }
    }
}
