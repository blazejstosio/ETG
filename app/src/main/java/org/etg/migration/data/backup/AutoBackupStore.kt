package org.etg.migration.data.backup

import android.content.Context
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import org.etg.migration.data.archive.EtgJson
import org.etg.migration.data.SecretBox
import org.etg.migration.model.AutoBackupConfig
import java.security.SecureRandom

object AutoBackupStore {
    private const val PREFS = "etg_auto_backup"
    private const val KEY_CONFIG = "config"
    private const val KEY_SECRET = "secret"
    private const val KEY_NTFY_TOKEN = "ntfy_token"
    private const val KEY_DEVICE_TAG = "device_tag"
    private val secrets = SecretBox("etg_auto_backup")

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

    private fun saveSecret(context: Context, key: String, value: String): Boolean {
        val sealed = secrets.seal(value.toByteArray(Charsets.UTF_8)) ?: return false
        prefs(context).edit().putString(key, sealed).apply()
        return true
    }

    private fun secret(context: Context, key: String): String? =
        prefs(context).getString(key, null)?.let { secrets.open(it) }?.toString(Charsets.UTF_8)
}
