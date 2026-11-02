package com.mission9lab.chessreview

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys

/**
 * API key storage backed by Android Keystore (AES-256 via EncryptedSharedPreferences).
 * Migrates any legacy plaintext key out of the normal prefs file on first init.
 */
object SecureStore {
    private const val TAG = "ChessReview"
    private const val SECURE_FILE = "chess_review_secure"
    private const val PLAIN_FILE = "chess_review_prefs"
    private const val KEY_API = "api_key"

    private lateinit var secure: SharedPreferences

    fun init(context: Context) {
        val app = context.applicationContext
        secure = createEncrypted(app)
        migrateLegacyKey(app)
    }

    private fun createEncrypted(context: Context): SharedPreferences {
        val masterKeyAlias = MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC)
        return EncryptedSharedPreferences.create(
            SECURE_FILE,
            masterKeyAlias,
            context,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    private fun migrateLegacyKey(context: Context) {
        val plain = context.getSharedPreferences(PLAIN_FILE, Context.MODE_PRIVATE)
        val legacy = plain.getString(KEY_API, null) ?: return
        if (legacy.isEmpty()) {
            plain.edit().remove(KEY_API).apply()
            return
        }
        if (secure.getString(KEY_API, "").isNullOrEmpty()) {
            check(secure.edit().putString(KEY_API, legacy).commit()) { "key_storage_failed" }
            Log.i(TAG, "Migrated API key into EncryptedSharedPreferences")
        }
        check(plain.edit().remove(KEY_API).commit()) { "key_migration_failed" }
    }

    var apiKey: String
        get() = secure.getString(KEY_API, "") ?: ""
        set(value) {
            check(secure.edit().putString(KEY_API, value).commit()) { "key_storage_failed" }
        }
}
