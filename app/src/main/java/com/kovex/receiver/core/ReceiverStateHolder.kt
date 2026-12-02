package com.kovex.receiver.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class ReceiverUiState(
    val btRunning: Boolean = false,
    val btClientName: String = "",
    val wifiIp: String = "",
    val wifiClientConnected: Boolean = false,
    val internetEnabled: Boolean = false,
    val internetConnected: Boolean = false,
    val screenCaptureActive: Boolean = false,
    val roomId: String = "",
    val pin: String = "",
    val lastAction: String = "Ready"
)

object ReceiverStateHolder {
    private val _state = MutableStateFlow(ReceiverUiState())
    val state: StateFlow<ReceiverUiState> = _state.asStateFlow()
    fun update(block: (ReceiverUiState) -> ReceiverUiState) { _state.value = block(_state.value) }
}
