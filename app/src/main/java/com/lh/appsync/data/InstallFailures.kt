package com.lh.appsync.data

import com.lh.appsync.R

/** 安装失败原因归类：将 adb/pm 的英文错误信息转换为用户可理解的中文，并说明处理方法 */
object InstallFailures {

    enum class Kind {
        SIGNATURE_MISMATCH, // 签名不同，无法覆盖安装
        VERSION_DOWNGRADE, // 版本低于目标设备现有版本，安装被拒绝
        INSUFFICIENT_STORAGE,
        NO_MATCHING_ABIS,
        PACKAGE_CONFLICT, // 与已有应用包冲突（例如不同包名使用相同 sharedUserId）
        UPDATE_INCOMPATIBLE_OTHER,
        CONNECTION, // 连接或管道断开，可重试
        OTHER
    }

    data class Info(val kind: Kind, val title: String, val detail: String)

    fun classify(message: String?): Info {
        val m = message.orEmpty()
        return when {
            m.contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE", true) && m.contains("signatures do not match", true) ->
                Info(
                    Kind.SIGNATURE_MISMATCH,
                    L10n.get(R.string.error_signature_mismatch_title),
                    L10n.get(R.string.error_signature_mismatch_detail)
                )
            m.contains("INSTALL_FAILED_VERSION_DOWNGRADE", true) ->
                Info(
                    Kind.VERSION_DOWNGRADE,
                    L10n.get(R.string.error_version_downgrade_title),
                    L10n.get(R.string.error_version_downgrade_detail)
                )
            m.contains("INSUFFICIENT_STORAGE", true) || m.contains("ENOSPC", true) ->
                Info(
                    Kind.INSUFFICIENT_STORAGE,
                    L10n.get(R.string.error_insufficient_storage_title),
                    L10n.get(R.string.error_insufficient_storage_detail)
                )
            m.contains("NO_MATCHING_ABIS", true) ->
                Info(
                    Kind.NO_MATCHING_ABIS,
                    L10n.get(R.string.error_no_matching_abis_title),
                    L10n.get(R.string.error_no_matching_abis_detail)
                )
            m.contains("INSTALL_FAILED_CONFLICTING_PROVIDER", true) || m.contains("SHARED_USER_INCOMPATIBLE", true) ->
                Info(
                    Kind.PACKAGE_CONFLICT,
                    L10n.get(R.string.error_package_conflict_title),
                    L10n.get(R.string.error_package_conflict_detail)
                )
            m.contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE", true) ->
                Info(
                    Kind.UPDATE_INCOMPATIBLE_OTHER,
                    L10n.get(R.string.error_update_incompatible_title),
                    L10n.get(R.string.error_update_incompatible_detail)
                )
            m.contains("Broken pipe", true) ||
                m.contains("Connection reset", true) ||
                m.contains("timeout", true) ||
                m.contains("EOFException", true) ||
                m.contains("closed", true) ->
                Info(
                    Kind.CONNECTION,
                    L10n.get(R.string.error_connection_title),
                    L10n.get(R.string.error_connection_detail)
                )
            else ->
                Info(Kind.OTHER, L10n.get(R.string.sync_install_failed), m.trim().ifBlank { L10n.get(R.string.error_unknown_reason) })
        }
    }

    /** 生成供历史记录使用的中文简短说明 */
    fun shortText(message: String?): String {
        val i = classify(message)
        return if (i.detail.isBlank() || i.detail == L10n.get(R.string.error_unknown_reason)) i.title else L10n.get(R.string.sync_label_message, i.title, i.detail.take(120))
    }
}
