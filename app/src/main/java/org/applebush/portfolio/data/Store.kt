package org.applebush.portfolio.data

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Connection settings. The token and Cloudflare secret never touch disk in plaintext. */
data class Config(
    val baseUrl: String,
    val accessToken: String,
    val cfClientId: String = "",
    val cfClientSecret: String = "",
)

/**
 * Everything the app keeps. Secrets and the cached portfolio snapshot are AES-256-GCM encrypted
 * under a non-exportable Android Keystore key, so a copy of the app's data folder is useless
 * off this device. Plain preferences hold only on/off switches.
 */
class Store(context: Context) {
    private val app = context.applicationContext
    private val enc: SharedPreferences = app.getSharedPreferences("enc", Context.MODE_PRIVATE)
    private val plain: SharedPreferences = app.getSharedPreferences("prefs", Context.MODE_PRIVATE)

    // ---------------------------------------------------------------- config
    fun config(): Config? {
        val url = getSecret(K_URL) ?: return null
        val token = getSecret(K_TOKEN) ?: return null
        return Config(url, token, getSecret(K_CF_ID) ?: "", getSecret(K_CF_SECRET) ?: "")
    }

    fun saveConfig(c: Config) {
        putSecret(K_URL, c.baseUrl)
        putSecret(K_TOKEN, c.accessToken)
        putSecret(K_CF_ID, c.cfClientId.ifBlank { null })
        putSecret(K_CF_SECRET, c.cfClientSecret.ifBlank { null })
    }

    /** Sign out: wipe every secret and cached number. Switches are kept. */
    fun clearAll() {
        enc.edit().clear().apply()
    }

    // ---------------------------------------------------------------- cached data
    fun snapshot(): Snapshot? = getSecret(K_SNAPSHOT)?.let {
        runCatching { JSON.decodeFromString<Snapshot>(it) }.getOrNull()
    }

    fun saveSnapshot(s: Snapshot) = putSecret(K_SNAPSHOT, JSON.encodeToString(s))

    // ---------------------------------------------------------------- Alpha Vantage (dividend estimates)
    /** Optional. Encrypted like the Ghostfolio token. */
    var alphaVantageKey: String?
        get() = getSecret(K_AV_KEY)
        set(v) = putSecret(K_AV_KEY, v?.trim()?.ifBlank { null })

    /** Per-share dividend history by symbol. Encrypted because the symbols say what you own. */
    fun avCache(): AvCache = getSecret(K_AV_CACHE)?.let {
        runCatching { JSON.decodeFromString<AvCache>(it) }.getOrNull()
    } ?: AvCache()

    fun saveAvCache(c: AvCache) = putSecret(K_AV_CACHE, JSON.encodeToString(c))

    /** Requests left today under [cap]. The count resets each UTC day, as Alpha Vantage's does. */
    fun avRequestsLeft(cap: Int): Int =
        if (plain.getString(K_AV_DAY, null) != utcToday()) cap
        else (cap - plain.getInt(K_AV_COUNT, 0)).coerceAtLeast(0)

    fun avSpend() {
        val today = utcToday()
        val used = if (plain.getString(K_AV_DAY, null) == today) plain.getInt(K_AV_COUNT, 0) else 0
        plain.edit().putString(K_AV_DAY, today).putInt(K_AV_COUNT, used + 1).apply()
    }

    fun avSpendAll(cap: Int) {
        plain.edit().putString(K_AV_DAY, utcToday()).putInt(K_AV_COUNT, cap).apply()
    }

    private fun utcToday(): String = java.time.LocalDate.now(java.time.ZoneOffset.UTC).toString()

    /** Yahoo valuation inputs by symbol, encrypted for the same reason as the dividend cache. */
    fun valuationCache(): ValuationCache = getSecret(K_VAL_CACHE)?.let {
        runCatching { JSON.decodeFromString<ValuationCache>(it) }.getOrNull()
    } ?: ValuationCache()

    fun saveValuationCache(c: ValuationCache) = putSecret(K_VAL_CACHE, JSON.encodeToString(c))

    var lastError: String?
        get() = plain.getString(K_ERROR, null)
        set(v) { plain.edit().putString(K_ERROR, v).apply() }

    // ---------------------------------------------------------------- switches
    var hideWidgetAmounts: Boolean
        get() = plain.getBoolean(K_HIDE_WIDGET, false)
        set(v) { plain.edit().putBoolean(K_HIDE_WIDGET, v).apply() }

    var blockScreenshots: Boolean
        get() = plain.getBoolean(K_SECURE, true)
        set(v) { plain.edit().putBoolean(K_SECURE, v).apply() }

    var dimOvernight: Boolean
        get() = plain.getBoolean(K_DIM, true)
        set(v) { plain.edit().putBoolean(K_DIM, v).apply() }

    var kioskLauncher: Boolean
        get() = plain.getBoolean(K_KIOSK, false)
        set(v) { plain.edit().putBoolean(K_KIOSK, v).apply() }

    // ---------------------------------------------------------------- crypto
    private fun key(): SecretKey = synchronized(LOCK) {
        val ks = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        gen.init(
            KeyGenParameterSpec.Builder(
                ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        gen.generateKey()
    }

    private fun putSecret(name: String, value: String?) {
        if (value == null) {
            enc.edit().remove(name).apply()
            return
        }
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val iv = cipher.iv
        val ct = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        val blob = ByteArray(1 + iv.size + ct.size)
        blob[0] = iv.size.toByte()
        System.arraycopy(iv, 0, blob, 1, iv.size)
        System.arraycopy(ct, 0, blob, 1 + iv.size, ct.size)
        enc.edit().putString(name, Base64.encodeToString(blob, Base64.NO_WRAP)).apply()
    }

    private fun getSecret(name: String): String? {
        val b64 = enc.getString(name, null) ?: return null
        return try {
            val blob = Base64.decode(b64, Base64.NO_WRAP)
            val ivLen = blob[0].toInt()
            val iv = blob.copyOfRange(1, 1 + ivLen)
            val ct = blob.copyOfRange(1 + ivLen, blob.size)
            val cipher = Cipher.getInstance(TRANSFORM)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        } catch (e: Exception) {
            null   // key gone (app data restored elsewhere, lock-screen reset): treat as signed out
        }
    }

    companion object {
        private val LOCK = Any()
        private const val KEYSTORE = "AndroidKeyStore"
        private const val ALIAS = "applebush_portfolio_v1"
        private const val TRANSFORM = "AES/GCM/NoPadding"
        private const val K_URL = "url"
        private const val K_TOKEN = "token"
        private const val K_CF_ID = "cf_id"
        private const val K_CF_SECRET = "cf_secret"
        private const val K_SNAPSHOT = "snapshot"
        private const val K_ERROR = "last_error"
        private const val K_AV_KEY = "av_key"
        private const val K_VAL_CACHE = "valuation_cache"
        private const val K_AV_CACHE = "av_cache"
        private const val K_AV_DAY = "av_day"
        private const val K_AV_COUNT = "av_count"
        private const val K_HIDE_WIDGET = "hide_widget_amounts"
        private const val K_SECURE = "block_screenshots"
        private const val K_DIM = "dim_overnight"
        private const val K_KIOSK = "kiosk_launcher"
        val JSON = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    }
}
