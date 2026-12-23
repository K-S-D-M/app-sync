package com.lh.appsync

import android.app.Application
import com.lh.appsync.data.AppLogger

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        instance = this
        AppLogger.init(this)
        AppLogger.i("App", "AppSync 启动 v${BuildConfig.VERSION_NAME} (code ${BuildConfig.VERSION_CODE})")
    }

    companion object {
        var instance: App? = null
    }
}
