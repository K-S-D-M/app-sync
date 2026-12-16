package com.lh.appsync

/** 安装失败原因归类：把 adb/pm 的英文报错变成用户能看懂的中文，并标明该怎么做 */
object InstallFailures {

    enum class Kind {
        SIGNATURE_MISMATCH, // 签名不同，无法覆盖安装
        VERSION_DOWNGRADE,  // 版本比对方低，被拒
        INSUFFICIENT_STORAGE,
        NO_MATCHING_ABIS,
        PACKAGE_CONFLICT,   // 与已有包冲突（如不同包名同 sharedUserId）
        UPDATE_INCOMPATIBLE_OTHER,
        CONNECTION,         // 连接/管道断开，可重试
        OTHER,
    }

    data class Info(val kind: Kind, val title: String, val detail: String)

    fun classify(message: String?): Info {
        val m = message.orEmpty()
        return when {
            m.contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE", true) && m.contains("signatures do not match", true) ->
                Info(
                    Kind.SIGNATURE_MISMATCH,
                    "两机上的「同名应用」签名不一致",
                    "对方手机上的该应用不是同一个来源签的（比如一方是官方商店包、另一方是重签版），Android 不允许覆盖安装。处理：卸载对方手机上的这个应用后再推送，或用同一个来源的包重装。",
                )
            m.contains("INSTALL_FAILED_VERSION_DOWNGRADE", true) ->
                Info(
                    Kind.VERSION_DOWNGRADE,
                    "对方手机上已装的版本更高",
                    "对方版本比本机还新，不允许降级覆盖。处理：先在对方手机上更新本机这份，或在对方手机卸载后再装。",
                )
            m.contains("INSUFFICIENT_STORAGE", true) || m.contains("ENOSPC", true) ->
                Info(
                    Kind.INSUFFICIENT_STORAGE,
                    "对方手机存储空间不足",
                    "清理对方手机存储后重试。",
                )
            m.contains("NO_MATCHING_ABIS", true) ->
                Info(
                    Kind.NO_MATCHING_ABIS,
                    "CPU 架构不兼容",
                    "本机这份 APK 的 CPU 指令集对方不支持，无法安装。",
                )
            m.contains("INSTALL_FAILED_CONFLICTING_PROVIDER", true) || m.contains("SHARED_USER_INCOMPATIBLE", true) ->
                Info(
                    Kind.PACKAGE_CONFLICT,
                    "与对方手机上已有应用冲突",
                    "对方已有应用占用了同一组共享 ID/Provider，需卸载对方的相关应用后重装。",
                )
            m.contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE", true) ->
                Info(
                    Kind.UPDATE_INCOMPATIBLE_OTHER,
                    "无法覆盖安装",
                    "对方手机上已有同名应用，但不能被这份包覆盖（多为签名或共享数据不同）。处理：卸载对方应用后重装。",
                )
            m.contains("Broken pipe", true) || m.contains("Connection reset", true) ||
                m.contains("timeout", true) || m.contains("EOFException", true) || m.contains("closed", true) ->
                Info(
                    Kind.CONNECTION,
                    "连接中断",
                    "ADB 连接在安装过程中断开（可能是对方息屏/切到后台/端口断开）。处理：确认对方屏幕亮着并停在无线调试页，再重试。",
                )
            else ->
                Info(Kind.OTHER, "安装失败", m.trim().ifBlank { "未知原因" })
        }
    }

    /** 生成给历史记录用的中文简短说明 */
    fun shortText(message: String?): String {
        val i = classify(message)
        return if (i.detail.isBlank() || i.detail == "未知原因") i.title else "${i.title}：${i.detail.take(120)}"
    }
}
