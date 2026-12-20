package com.hlkradar.app.remote

import android.util.Base64
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** End-to-end encryption of every relay message (AES-256-GCM). The relay only sees noise. */
object Crypto {
    private val random = SecureRandom()
    private const val B64 = Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING

    fun newKey(): String = ByteArray(32).also { random.nextBytes(it) }.let { Base64.encodeToString(it, B64) }

    fun randomId(len: Int = 12): String {
        val chars = "abcdefghijkmnpqrstuvwxyz23456789"
        return (1..len).map { chars[random.nextInt(chars.length)] }.joinToString("")
    }

    fun sixDigits(): String = (100000 + random.nextInt(900000)).toString()

    private fun sha256(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray())
    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    /** Unguessable relay topic derived from a link key. */
    fun topicFor(key: String) = "hlkr" + hex(sha256("topic:$key")).take(28)

    fun pairTopic(code: String) = "hlkp" + hex(sha256("pair:$code")).take(28)
    fun keyFromCode(code: String): String = Base64.encodeToString(sha256("pairkey:$code:hlkradar"), B64)

    fun encrypt(key: String, plain: String): String {
        val k = SecretKeySpec(Base64.decode(key, B64), "AES")
        val nonce = ByteArray(12).also { random.nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, k, GCMParameterSpec(128, nonce))
        val ct = c.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(nonce + ct, B64)
    }

    fun decrypt(key: String, data: String): String? = try {
        val raw = Base64.decode(data, B64)
        val k = SecretKeySpec(Base64.decode(key, B64), "AES")
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, k, GCMParameterSpec(128, raw.copyOfRange(0, 12)))
        String(c.doFinal(raw.copyOfRange(12, raw.size)), Charsets.UTF_8)
    } catch (e: Exception) {
        null
    }
}
