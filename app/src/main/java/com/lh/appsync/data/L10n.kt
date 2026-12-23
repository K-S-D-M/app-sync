package com.lh.appsync.data

import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import com.lh.appsync.App

/** 非 Compose 代码取字符串资源：跟随系统语言，默认英文，简体/繁体中文有对应翻译。 */
object L10n {
    fun get(@StringRes id: Int, vararg args: Any): String {
        val ctx = App.instance ?: return ""
        return if (args.isEmpty()) ctx.getString(id) else ctx.getString(id, *args)
    }

    fun quantity(@PluralsRes id: Int, count: Int): String {
        val ctx = App.instance ?: return ""
        return ctx.resources.getQuantityString(id, count, count)
    }
}
