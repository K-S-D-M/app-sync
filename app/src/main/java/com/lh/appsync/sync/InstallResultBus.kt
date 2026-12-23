package com.lh.appsync.sync

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 系统安装程序会话结果（由 InstallResultReceiver 写入，界面与 ViewModel 读取） */
object InstallResultBus {

    data class Event(val packageName: String, val status: Int, val message: String)

    private val _event = MutableStateFlow<Event?>(null)
    val event: StateFlow<Event?> = _event.asStateFlow()

    fun emit(e: Event) {
        _event.value = e
    }
    fun consume() {
        _event.value = null
    }
}
