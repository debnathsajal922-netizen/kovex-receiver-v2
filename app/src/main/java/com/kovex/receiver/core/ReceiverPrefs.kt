package com.kovex.receiver.core

import android.content.Context

class ReceiverPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("kovex_receiver_v2_prefs", Context.MODE_PRIVATE)

    var roomId: String
        get() {
            var v = prefs.getString("room_id", "") ?: ""
            if (v.isBlank()) { v = KovexCrypto.generateRoomId(); prefs.edit().putString("room_id", v).apply() }
            return v
        }
        set(value) = prefs.edit().putString("room_id", value).apply()

    var pin: String
        get() {
            var v = prefs.getString("pin", "") ?: ""
            if (v.isBlank()) { v = KovexCrypto.generatePin(); prefs.edit().putString("pin", v).apply() }
            return v
        }
        set(value) = prefs.edit().putString("pin", value).apply()

    var internetModeEnabled: Boolean
        get() = prefs.getBoolean("internet_mode", false)
        set(value) = prefs.edit().putBoolean("internet_mode", value).apply()

    var languageCode: String
        get() = prefs.getString("lang_code", "en") ?: "en"
        set(value) = prefs.edit().putString("lang_code", value).apply()

    fun regenerateCode(): Pair<String, String> {
        val r = KovexCrypto.generateRoomId(); val p = KovexCrypto.generatePin()
        roomId = r; pin = p
        return Pair(r, p)
    }
}
