package com.kovex.receiver.service

import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, BluetoothAdapter.ACTION_STATE_CHANGED -> {
                try { ContextCompat.startForegroundService(context, Intent(context, KovexReceiverService::class.java)) } catch (_: Exception) {}
            }
        }
    }
}
