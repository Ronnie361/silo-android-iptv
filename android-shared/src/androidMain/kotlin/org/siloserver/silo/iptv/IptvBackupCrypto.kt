package org.siloserver.silo.iptv

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

@Serializable
data class IptvEncryptedBackupEnvelope(
    val magic: String = MAGIC,
    val iterations: Int = DEFAULT_ITERATIONS,
    val saltB64: String,
    val ivB64: String,
    val ciphertextB64: String,
) {
    companion object {
        const val MAGIC = "SILO_IPTV_BACKUP_V1"
        const val DEFAULT_ITERATIONS = 120_000
    }
}

/**
 * Pure-JVM AES-256-GCM + PBKDF2-HMAC-SHA256 encryption for IPTV backup files
 * (`.silo-iptv`) and Phone-to-TV Wi-Fi credential sync payloads.
 */
@OptIn(ExperimentalEncodingApi::class)
object IptvBackupCrypto {
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val KEY_BITS = 256
    private const val GCM_TAG_BITS = 128

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val secureRandom = SecureRandom()

    fun isEncryptedEnvelope(raw: String): Boolean =
        raw.contains(IptvEncryptedBackupEnvelope.MAGIC)

    fun encrypt(
        plainJson: String,
        passphrase: String,
        iterations: Int = IptvEncryptedBackupEnvelope.DEFAULT_ITERATIONS,
    ): String {
        val cleanPass = passphrase.trim()
        require(cleanPass.length >= 4) { "Passphrase or PIN must be at least 4 characters." }

        val salt = ByteArray(SALT_BYTES).also { secureRandom.nextBytes(it) }
        val iv = ByteArray(IV_BYTES).also { secureRandom.nextBytes(it) }
        val key = deriveKey(cleanPass, salt, iterations)

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        val ciphertext = cipher.doFinal(plainJson.toByteArray(Charsets.UTF_8))

        val envelope = IptvEncryptedBackupEnvelope(
            magic = IptvEncryptedBackupEnvelope.MAGIC,
            iterations = iterations,
            saltB64 = Base64.encode(salt),
            ivB64 = Base64.encode(iv),
            ciphertextB64 = Base64.encode(ciphertext),
        )
        return json.encodeToString(envelope)
    }

    fun decrypt(envelopeJson: String, passphrase: String): Result<String> = runCatching {
        val cleanPass = passphrase.trim()
        require(cleanPass.isNotEmpty()) { "Enter the passphrase or PIN to unlock this backup." }
        val envelope = json.decodeFromString<IptvEncryptedBackupEnvelope>(envelopeJson.trim())
        require(envelope.magic == IptvEncryptedBackupEnvelope.MAGIC) { "Unsupported backup file format." }
        require(envelope.iterations in 10_000..500_000) { "Invalid backup KDF parameters." }

        val salt = Base64.decode(envelope.saltB64)
        val iv = Base64.decode(envelope.ivB64)
        val ciphertext = Base64.decode(envelope.ciphertextB64)
        val key = deriveKey(cleanPass, salt, envelope.iterations)

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        try {
            String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        } catch (_: AEADBadTagException) {
            throw IllegalArgumentException("Incorrect PIN or passphrase.")
        }
    }

    private fun deriveKey(passphrase: String, salt: ByteArray, iterations: Int): SecretKeySpec {
        val spec = PBEKeySpec(passphrase.toCharArray(), salt, iterations, KEY_BITS)
        return try {
            val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            SecretKeySpec(factory.generateSecret(spec).encoded, "AES")
        } finally {
            spec.clearPassword()
        }
    }
}
