package com.lh.appsync

import android.app.Application
import android.content.Context
import com.lh.appsync.data.AppLogger
import com.lh.appsync.data.LocaleHelper

class App : Application() {
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(LocaleHelper.wrap(base))
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        AppLogger.init(this)
        AppLogger.i("App", "AppSync 已启动，版本 ${BuildConfig.VERSION_NAME}（版本代码 ${BuildConfig.VERSION_CODE}）")
    }

    companion object {
        var instance: App? = null
    }
}
