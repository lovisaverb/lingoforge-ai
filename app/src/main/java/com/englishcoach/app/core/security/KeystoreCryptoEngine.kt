package com.englishcoach.app.core.security

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import java.nio.ByteBuffer
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

interface AesGcmCipherProvider {
    val isHardwareBackedDisplayOnly: Boolean
    fun encrypt(plaintext: ByteArray): ByteArray
    fun decrypt(iv: ByteArray, ciphertextWithTag: ByteArray): ByteArray
}

class AndroidKeystoreCipherProvider(
    private val alias: String = "lingoforge_byok_aes256_v1"
) : AesGcmCipherProvider {

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = ks.getKey(alias, null) as? SecretKey
        if (existing != null) return existing
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        val spec = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        gen.init(spec)
        return gen.generateKey()
    }

    override val isHardwareBackedDisplayOnly: Boolean
        get() = runCatching {
            val key = getOrCreateKey()
            val factory = SecretKeyFactory.getInstance(key.algorithm, "AndroidKeyStore")
            val info = factory.getKeySpec(key, KeyInfo::class.java) as KeyInfo
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                info.securityLevel == KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT ||
                    info.securityLevel == KeyProperties.SECURITY_LEVEL_STRONGBOX
            } else {
                @Suppress("DEPRECATION")
                info.isInsideSecureHardware
            }
        }.getOrDefault(false)

    override fun encrypt(plaintext: ByteArray): ByteArray {
        val key = getOrCreateKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        require(iv.size == KeystoreCryptoEngine.GCM_IV_LEN) { "Unexpected GCM IV size: ${iv.size}" }
        val cipherBytes = cipher.doFinal(plaintext)
        return KeystoreCryptoEngine.packEnvelope(iv, cipherBytes)
    }

    override fun decrypt(iv: ByteArray, ciphertextWithTag: ByteArray): ByteArray {
        val key = getOrCreateKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
        return cipher.doFinal(ciphertextWithTag)
    }
}

class JvmTestAesGcmCipherProvider(
    rawKeyBytes: ByteArray = ByteArray(32).also { SecureRandom().nextBytes(it) }
) : AesGcmCipherProvider {
    private val secretKey = SecretKeySpec(rawKeyBytes, "AES")
    private val random = SecureRandom()

    override val isHardwareBackedDisplayOnly: Boolean = false

    override fun encrypt(plaintext: ByteArray): ByteArray {
        val iv = ByteArray(KeystoreCryptoEngine.GCM_IV_LEN).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey, GCMParameterSpec(128, iv))
        val cipherBytes = cipher.doFinal(plaintext)
        return KeystoreCryptoEngine.packEnvelope(iv, cipherBytes)
    }

    override fun decrypt(iv: ByteArray, ciphertextWithTag: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(128, iv))
        return cipher.doFinal(ciphertextWithTag)
    }
}

class KeystoreCryptoEngine(
    private val cipherProvider: AesGcmCipherProvider
) {
    val isHardwareBackedDisplayOnly: Boolean
        get() = cipherProvider.isHardwareBackedDisplayOnly

    fun encryptString(secret: String): String {
        val envelope = cipherProvider.encrypt(secret.toByteArray(Charsets.UTF_8))
        return Base64.getEncoder().encodeToString(envelope)
    }

    fun decryptString(encodedEnvelope: String): Result<String> = runCatching {
        val bytes = Base64.getDecoder().decode(encodedEnvelope)
        require(bytes.size >= 3) { "Envelope too short" }
        val buf = ByteBuffer.wrap(bytes)
        val version = buf.get().toInt() and 0xFF
        require(version == ENVELOPE_VERSION) { "Unsupported envelope version $version" }
        val ivLen = buf.get().toInt() and 0xFF
        require(ivLen == GCM_IV_LEN && bytes.size > 2 + ivLen + 16) { "Invalid IV length $ivLen" }
        val iv = ByteArray(ivLen)
        buf.get(iv)
        val cipherBytes = ByteArray(buf.remaining())
        buf.get(cipherBytes)
        String(cipherProvider.decrypt(iv, cipherBytes), Charsets.UTF_8)
    }

    companion object {
        const val ENVELOPE_VERSION = 1
        const val GCM_IV_LEN = 12

        fun packEnvelope(iv: ByteArray, ciphertextWithTag: ByteArray): ByteArray {
            val buf = ByteBuffer.allocate(2 + iv.size + ciphertextWithTag.size)
            buf.put(ENVELOPE_VERSION.toByte())
            buf.put(iv.size.toByte())
            buf.put(iv)
            buf.put(ciphertextWithTag)
            return buf.array()
        }
    }
}
