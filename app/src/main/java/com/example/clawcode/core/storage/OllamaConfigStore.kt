package com.example.clawcode.core.storage

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.example.clawcode.data.model.OllamaConfig
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

interface OllamaConfigStore {
    fun load(): OllamaConfig?
    fun save(config: OllamaConfig): Boolean
}

class InMemoryOllamaConfigStore : OllamaConfigStore {
    private var current: OllamaConfig? = null

    override fun load(): OllamaConfig? = current

    override fun save(config: OllamaConfig): Boolean {
        current = config
        return true
    }
}

interface SecretCodec {
    fun encrypt(value: String): String
    fun decrypt(value: String): String?
}

class AesGcmSecretCodec(private val key: SecretKey) : SecretCodec {
    override fun encrypt(value: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key, SecureRandom())
        val iv = cipher.iv
        require(iv.size == IV_BYTES) { "Android Keystore devolvió un IV AES-GCM inesperado" }
        val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(iv + encrypted, Base64.NO_WRAP)
    }

    override fun decrypt(value: String): String? {
        return try {
            val payload = Base64.decode(value, Base64.NO_WRAP)
            if (payload.size < IV_BYTES + TAG_BYTES) return null
            val iv = payload.copyOfRange(0, IV_BYTES)
            val encrypted = payload.copyOfRange(IV_BYTES, payload.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
            String(cipher.doFinal(encrypted), Charsets.UTF_8)
        } catch (e: GeneralSecurityException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val TAG_BITS = 128
        const val TAG_BYTES = TAG_BITS / 8
    }
}

class AndroidKeystoreSecretCodec : SecretCodec {
    private val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
    private val codec: AesGcmSecretCodec by lazy {
        AesGcmSecretCodec(synchronized(keyLock) { getOrCreateKey() })
    }

    override fun encrypt(value: String): String = codec.encrypt(value)

    override fun decrypt(value: String): String? = codec.decrypt(value)

    private fun getOrCreateKey(): SecretKey {
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "claw_api_key_aes_gcm"
        val keyLock = Any()
    }
}

class PrefsOllamaConfigStore private constructor(
    private val prefs: SharedPreferences,
    private val secretCodec: Lazy<SecretCodec>
) : OllamaConfigStore {

    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
        lazy { AndroidKeystoreSecretCodec() }
    )

    internal constructor(prefs: SharedPreferences, secretCodec: SecretCodec) : this(
        prefs,
        lazyOf(secretCodec)
    )

    override fun load(): OllamaConfig? {
        val apiKey = loadApiKey()
        if (!prefs.contains(KEY_HOST_URL)) return null
        val defaults = OllamaConfig()
        val proveedorGuardado = prefs.getString(KEY_PROVEEDOR, defaults.proveedor) ?: defaults.proveedor
        return OllamaConfig(
            hostUrl = prefs.getString(KEY_HOST_URL, defaults.hostUrl) ?: defaults.hostUrl,
            modelName = prefs.getString(KEY_MODEL_NAME, defaults.modelName) ?: defaults.modelName,
            openClawWebhookUrl = prefs.getString(KEY_WEBHOOK_URL, defaults.openClawWebhookUrl)
                ?: defaults.openClawWebhookUrl,
            useOnDeviceLiteRTFallback = prefs.getBoolean(
                KEY_USE_ON_DEVICE_FALLBACK,
                defaults.useOnDeviceLiteRTFallback
            ),
            proveedor = if (OllamaConfig.esProveedorValido(proveedorGuardado)) {
                proveedorGuardado
            } else {
                OllamaConfig.PROVEEDOR_OLLAMA
            },
            apiKey = apiKey,
            isConnected = false
        )
    }

    override fun save(config: OllamaConfig): Boolean = synchronized(secretLock) {
        val editor = prefs.edit()
            .putString(KEY_HOST_URL, config.hostUrl)
            .putString(KEY_MODEL_NAME, config.modelName)
            .putString(KEY_WEBHOOK_URL, config.openClawWebhookUrl)
            .putBoolean(KEY_USE_ON_DEVICE_FALLBACK, config.useOnDeviceLiteRTFallback)
            .putString(KEY_PROVEEDOR, config.proveedor)

        if (config.apiKey.isBlank()) {
            editor.remove(KEY_API_KEY).remove(KEY_API_KEY_CIPHERTEXT)
        } else {
            val cifrado = encryptOrNull(config.apiKey)
            if (cifrado == null) {
                prefs.edit().remove(KEY_API_KEY).apply()
                return@synchronized false
            }
            editor.putString(KEY_API_KEY_CIPHERTEXT, cifrado).remove(KEY_API_KEY)
        }
        editor.apply()
        true
    }

    private fun loadApiKey(): String = synchronized(secretLock) {
        val cifrado = prefs.getString(KEY_API_KEY_CIPHERTEXT, null)
        val legado = prefs.getString(KEY_API_KEY, null)
        if (!cifrado.isNullOrBlank()) {
            if (legado != null) prefs.edit().remove(KEY_API_KEY).apply()
            return@synchronized decryptOrNull(cifrado).orEmpty()
        }
        if (prefs.contains(KEY_API_KEY_CIPHERTEXT)) {
            prefs.edit().remove(KEY_API_KEY_CIPHERTEXT).apply()
        }
        if (legado == null) return@synchronized ""
        if (legado.isBlank()) {
            prefs.edit().remove(KEY_API_KEY).apply()
            return@synchronized ""
        }
        val migrado = encryptOrNull(legado)
        if (migrado == null) {
            prefs.edit().remove(KEY_API_KEY).apply()
            return@synchronized ""
        }
        prefs.edit()
            .putString(KEY_API_KEY_CIPHERTEXT, migrado)
            .remove(KEY_API_KEY)
            .apply()
        legado
    }

    private fun encryptOrNull(value: String): String? = try {
        secretCodec.value.encrypt(value)
    } catch (e: GeneralSecurityException) {
        null
    } catch (e: IOException) {
        null
    } catch (e: ProviderException) {
        null
    }

    private fun decryptOrNull(value: String): String? = try {
        secretCodec.value.decrypt(value)
    } catch (e: GeneralSecurityException) {
        null
    } catch (e: IOException) {
        null
    } catch (e: ProviderException) {
        null
    }

    private companion object {
        const val PREFS_NAME = "claw_ollama_config"
        const val KEY_HOST_URL = "host_url"
        const val KEY_MODEL_NAME = "model_name"
        const val KEY_WEBHOOK_URL = "openclaw_webhook_url"
        const val KEY_USE_ON_DEVICE_FALLBACK = "use_on_device_litert_fallback"
        const val KEY_PROVEEDOR = "proveedor"
        const val KEY_API_KEY = "api_key"
        const val KEY_API_KEY_CIPHERTEXT = "api_key_ciphertext"
        val secretLock = Any()
    }
}
