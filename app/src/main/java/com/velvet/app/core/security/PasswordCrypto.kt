package com.velvet.app.core.security

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Password-based AES-GCM used for backups, and salted hashing for the app-lock PIN. */
object PasswordCrypto {
    private val MAGIC = "VELVETBK1".toByteArray()
    private const val ITER = 120_000

    private fun derive(password: CharArray, salt: ByteArray): SecretKeySpec {
        val f = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val key = f.generateSecret(PBEKeySpec(password, salt, ITER, 256)).encoded
        return SecretKeySpec(key, "AES")
    }

    fun encrypt(plain: ByteArray, password: String): ByteArray {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, derive(password.toCharArray(), salt))
        return MAGIC + salt + c.iv + c.doFinal(plain)
    }

    fun decrypt(blob: ByteArray, password: String): ByteArray {
        require(blob.size > MAGIC.size + 28 && blob.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) { "Not a Velvet backup" }
        var p = MAGIC.size
        val salt = blob.copyOfRange(p, p + 16); p += 16
        val iv = blob.copyOfRange(p, p + 12); p += 12
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, derive(password.toCharArray(), salt), GCMParameterSpec(128, iv))
        return c.doFinal(blob.copyOfRange(p, blob.size))
    }

    fun hashPin(pin: String, salt: ByteArray = ByteArray(16).also { SecureRandom().nextBytes(it) }): String {
        val f = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val h = f.generateSecret(PBEKeySpec(pin.toCharArray(), salt, 20_000, 256)).encoded
        return salt.toHex() + ":" + h.toHex()
    }

    fun verifyPin(pin: String, stored: String): Boolean {
        val parts = stored.split(":")
        if (parts.size != 2) return false
        val again = hashPin(pin, parts[0].fromHex())
        return MessageDigest.isEqual(again.toByteArray(), stored.toByteArray())
    }

    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }
    private fun String.fromHex() = chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
