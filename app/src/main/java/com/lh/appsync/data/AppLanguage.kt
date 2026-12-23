package com.lh.appsync.data

import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import java.util.Locale

/** 应用内语言选项：跟随系统 / 简体中文 / 繁體中文 / English。 */
enum class AppLanguage(val tag: String) {
    SYSTEM(""),
    ZH_CN("zh-CN"),
    ZH_TW("zh-TW"),
    EN("en");

    fun locale(): Locale? = if (tag.isEmpty()) null else Locale.forLanguageTag(tag)

    companion object {
        fun fromName(raw: String?): AppLanguage =
            entries.firstOrNull { it.name == raw } ?: SYSTEM
    }
}

/**
 * 语言偏好的同步读取与 Context 包装。
 *
 * 持久化的主要存储为 DataStore（见 DeviceStore.loadLanguage/saveLanguage），但
 * attachBaseContext 阶段无法等待异步读取，因此 saveLanguage 时将一份副本同步镜像至
 * SharedPreferences；此处仅读取镜像，以确保冷启动首帧即使用所选语言。
 */
object LocaleHelper {
    private const val PREFS = "language_mirror"
    private const val KEY = "app_language"

    fun current(context: Context): AppLanguage {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
        return AppLanguage.fromName(raw)
    }

    fun mirror(context: Context, language: AppLanguage) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY, language.name).apply()
    }

    /** 按所选语言包装 Context；跟随系统时原样返回。 */
    fun wrap(base: Context): Context {
        val locale = current(base).locale() ?: return base
        Locale.setDefault(locale)
        val config = Configuration(base.resources.configuration)
        config.setLocale(locale)
        config.setLocales(LocaleList(locale))
        return base.createConfigurationContext(config)
    }
}
