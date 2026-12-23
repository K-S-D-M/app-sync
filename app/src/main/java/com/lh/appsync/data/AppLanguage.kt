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
 * 语言偏好的同步读取与 Context 包裹。
 *
 * 持久化主存是 DataStore（见 DeviceStore.loadLanguage/saveLanguage），但
 * attachBaseContext 阶段不能等异步读取，所以 saveLanguage 时同步镜像一份到
 * SharedPreferences，这里只读镜像，保证冷启动第一帧就是所选语言。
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

    /** 按所选语言包裹 Context；跟随系统时原样返回。 */
    fun wrap(base: Context): Context {
        val locale = current(base).locale() ?: return base
        Locale.setDefault(locale)
        val config = Configuration(base.resources.configuration)
        config.setLocale(locale)
        config.setLocales(LocaleList(locale))
        return base.createConfigurationContext(config)
    }
}
