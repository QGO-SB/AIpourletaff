package fr.suivicolis.data

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Chiffre les secrets (mot de passe mail, clés API) avec une clé du Android Keystore. */
private object SecureBox {
    private const val ALIAS = "suivicolis_secrets"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
        )
        return gen.generateKey()
    }

    fun encrypt(plain: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        val out = c.iv + c.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(out, Base64.NO_WRAP)
    }

    fun decrypt(enc: String): String? = try {
        val bytes = Base64.decode(enc, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
        String(c.doFinal(bytes, 12, bytes.size - 12), Charsets.UTF_8)
    } catch (e: Exception) {
        null
    }
}

class Settings(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private fun secret(key: String): String =
        prefs.getString(key, null)?.let { SecureBox.decrypt(it) }.orEmpty()

    private fun setSecret(key: String, value: String) {
        prefs.edit().apply {
            if (value.isBlank()) remove(key) else putString(key, SecureBox.encrypt(value.trim()))
        }.apply()
    }

    var emailEnabled: Boolean
        get() = prefs.getBoolean("email_enabled", false)
        set(v) = prefs.edit().putBoolean("email_enabled", v).apply()

    var emailAddress: String
        get() = prefs.getString("email_address", "").orEmpty()
        set(v) = prefs.edit().putString("email_address", v.trim()).apply()

    var emailPassword: String
        get() = secret("email_password")
        set(v) = setSecret("email_password", v.replace(" ", ""))

    var imapHost: String
        get() = prefs.getString("imap_host", "imap.gmail.com").orEmpty().ifBlank { "imap.gmail.com" }
        set(v) = prefs.edit().putString("imap_host", v.trim()).apply()

    var scanDays: Int
        get() = prefs.getInt("scan_days", 30)
        set(v) = prefs.edit().putInt("scan_days", v.coerceIn(1, 365)).apply()

    var smsEnabled: Boolean
        get() = prefs.getBoolean("sms_enabled", false)
        set(v) = prefs.edit().putBoolean("sms_enabled", v).apply()

    var laPosteKey: String
        get() = secret("laposte_key")
        set(v) = setSecret("laposte_key", v)

    var seventeenKey: String
        get() = secret("17track_key")
        set(v) = setSecret("17track_key", v)

    var intervalMinutes: Int
        get() = prefs.getInt("interval_minutes", 60)
        set(v) = prefs.edit().putInt("interval_minutes", v.coerceAtLeast(15)).apply()

    // État interne des analyses
    var imapUidValidity: Long
        get() = prefs.getLong("imap_uid_validity", -1)
        set(v) = prefs.edit().putLong("imap_uid_validity", v).apply()

    var imapLastUid: Long
        get() = prefs.getLong("imap_last_uid", -1)
        set(v) = prefs.edit().putLong("imap_last_uid", v).apply()

    var imapAccountScanned: String
        get() = prefs.getString("imap_account_scanned", "").orEmpty()
        set(v) = prefs.edit().putString("imap_account_scanned", v).apply()

    var lastSmsScan: Long
        get() = prefs.getLong("last_sms_scan", 0)
        set(v) = prefs.edit().putLong("last_sms_scan", v).apply()

    var lastSync: Long
        get() = prefs.getLong("last_sync", 0)
        set(v) = prefs.edit().putLong("last_sync", v).apply()

    var lastSyncError: String?
        get() = prefs.getString("last_sync_error", null)
        set(v) = prefs.edit().putString("last_sync_error", v).apply()

    val emailConfigured: Boolean
        get() = emailEnabled && emailAddress.isNotBlank() && emailPassword.isNotBlank()

    fun resetEmailCursor() {
        prefs.edit().remove("imap_uid_validity").remove("imap_last_uid").remove("imap_account_scanned").apply()
    }
}
