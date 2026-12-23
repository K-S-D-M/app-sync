package com.lh.appsync.data

import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import com.lh.appsync.App

/** 非 Compose 代码获取字符串资源：按应用内语言设置（默认跟随系统），供通知与 Agent 接口共用。 */
object L10n {
    fun get(@StringRes id: Int, vararg args: Any): String {
        val ctx = App.instance?.let { LocaleHelper.wrap(it) } ?: return ""
        return if (args.isEmpty()) ctx.getString(id) else ctx.getString(id, *args)
    }

    fun quantity(@PluralsRes id: Int, count: Int): String {
        val ctx = App.instance?.let { LocaleHelper.wrap(it) } ?: return ""
        return ctx.resources.getQuantityString(id, count, count)
    }
}
