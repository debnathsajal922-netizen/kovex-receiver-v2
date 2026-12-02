package com.kovex.receiver.core

import android.util.Base64
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

object KovexCrypto {
    private val rng = SecureRandom()
    private const val CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"

    fun generateRoomId(): String {
        val p1 = (1..4).map { CHARS[rng.nextInt(CHARS.length)] }.joinToString("")
        val p2 = (1..4).map { CHARS[rng.nextInt(CHARS.length)] }.joinToString("")
        return "KVX-$p1-$p2"
    }

    fun generatePin(): String = (100000 + rng.nextInt(900000)).toString()

    private fun deriveKey(roomId: String, pin: String): SecretKeySpec {
        val bytes = MessageDigest.getInstance("SHA-256").digest("KOVEX::$roomId::$pin".toByteArray(Charsets.UTF_8))
        return SecretKeySpec(bytes, "AES")
    }

    fun encrypt(plainText: String, roomId: String, pin: String): String {
        val iv = ByteArray(12); rng.nextBytes(iv)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, deriveKey(roomId, pin), GCMParameterSpec(128, iv))
        val enc = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        val out = ByteArray(iv.size + enc.size)
        System.arraycopy(iv, 0, out, 0, iv.size)
        System.arraycopy(enc, 0, out, iv.size, enc.size)
        return Base64.encodeToString(out, Base64.NO_WRAP)
    }

    fun decrypt(cipherText: String, roomId: String, pin: String): String? = try {
        val combined = Base64.decode(cipherText, Base64.NO_WRAP)
        if (combined.size < 13) null
        else {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, deriveKey(roomId, pin), GCMParameterSpec(128, combined.copyOfRange(0, 12)))
            String(cipher.doFinal(combined.copyOfRange(12, combined.size)), Charsets.UTF_8)
        }
    } catch (_: Exception) { null }
}
