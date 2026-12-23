package com.lh.appsync

import android.app.Application

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        AppLogger.init(this)
        AppLogger.i("App", "AppSync 启动 v${BuildConfig.VERSION_NAME} (code ${BuildConfig.VERSION_CODE})")
    }
}
