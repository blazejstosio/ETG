package org.etg.migration.data.backup

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import org.etg.migration.data.archive.EtgJson
import org.etg.migration.model.AutoBackupConfig
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

object AutoBackupStore {
    private const val PREFS = "etg_auto_backup"
    private const val KEY_CONFIG = "config"
    private const val KEY_SECRET = "secret"
    private const val KEY_NTFY_TOKEN = "ntfy_token"
    private const val KEY_DEVICE_TAG = "device_tag"
    private const val KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "etg_auto_backup"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_BYTES = 12

    private val _config = MutableStateFlow(AutoBackupConfig())
    val config: StateFlow<AutoBackupConfig> = _config.asStateFlow()
    private var loaded = false

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Synchronized
    fun load(context: Context): AutoBackupConfig {
        if (!loaded) {
            prefs(context).getString(KEY_CONFIG, null)?.let { raw ->
                runCatching { EtgJson.decodeFromString<AutoBackupConfig>(raw) }.onSuccess { _config.value = it }
            }
            loaded = true
        }
        return _config.value
    }

    @Synchronized
    fun update(context: Context, change: (AutoBackupConfig) -> AutoBackupConfig): AutoBackupConfig {
        val next = change(load(context))
        prefs(context).edit().putString(KEY_CONFIG, EtgJson.encodeToString(next)).apply()
        _config.value = next
        return next
    }

    @Synchronized
    fun deviceTag(context: Context): String {
        prefs(context).getString(KEY_DEVICE_TAG, null)?.let { return it }
        val model = Build.MODEL.filter { it.isLetterOrDigit() && it.code < 128 }.take(24).ifBlank { "Android" }
        val suffix = "%04x".format(SecureRandom().nextInt(0x10000))
        val tag = "$model-$suffix"
        prefs(context).edit().putString(KEY_DEVICE_TAG, tag).apply()
        return tag
    }

    fun hasPassword(context: Context): Boolean = prefs(context).contains(KEY_SECRET)

    fun savePassword(context: Context, password: String): Boolean = saveSecret(context, KEY_SECRET, password)

    fun password(context: Context): String? = secret(context, KEY_SECRET)

    fun hasNtfyToken(context: Context): Boolean = prefs(context).contains(KEY_NTFY_TOKEN)

    fun saveNtfyToken(context: Context, token: String?) {
        if (token == null) prefs(context).edit().remove(KEY_NTFY_TOKEN).apply() else saveSecret(context, KEY_NTFY_TOKEN, token)
    }

    fun ntfyToken(context: Context): String? = secret(context, KEY_NTFY_TOKEN)

    private fun saveSecret(context: Context, key: String, value: String): Boolean = runCatching {
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, secretKey()) }
        val blob = cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        prefs(context).edit().putString(key, Base64.encodeToString(blob, Base64.NO_WRAP)).apply()
    }.isSuccess

    private fun secret(context: Context, key: String): String? = runCatching {
        val blob = Base64.decode(prefs(context).getString(key, null) ?: return null, Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, blob, 0, IV_BYTES))
        }
        String(cipher.doFinal(blob, IV_BYTES, blob.size - IV_BYTES), Charsets.UTF_8)
    }.getOrNull()

    private fun secretKey(): SecretKey {
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).apply { init(spec) }.generateKey()
    }
}
