package com.example.data.local

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.example.util.SafeLog
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

interface SecretStorage {
    fun saveSupabaseApiKey(apiKey: String)
    fun getSupabaseApiKey(): String
    fun hasApiKey(): Boolean
    fun clearApiKey()

    fun saveGatewayFunctionToken(token: String)
    fun getGatewayFunctionToken(): String
    fun hasGatewayFunctionToken(): Boolean
    fun clearGatewayFunctionToken()

    fun saveRewardGatewayToken(token: String) {}
    fun getRewardGatewayToken(): String = ""
    fun hasRewardGatewayToken(): Boolean = false
    fun clearRewardGatewayToken() {}
}

object SupabaseKeySecurity {
    /**
     * Detects Supabase `service_role` keys so the Android app refuses to store or send them.
     * Supports both legacy JWT keys (checking payload `role == "service_role"`) and new `sb_secret_` keys.
     */
    fun isServiceRoleKey(rawKey: String): Boolean {
        val key = rawKey.trim()
        if (key.isEmpty()) return false
        if (key.startsWith("sb_secret_", ignoreCase = true)) return true

        val parts = key.split('.')
        if (parts.size != 3) return false
        return try {
            val payloadBytes = Base64.decode(
                parts[1],
                Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
            )
            val payloadStr = String(payloadBytes, StandardCharsets.UTF_8)
            val json = JSONObject(payloadStr)
            json.optString("role", "").equals("service_role", ignoreCase = true)
        } catch (_: Exception) {
            false
        }
    }

    const val SERVICE_ROLE_FORBIDDEN_MESSAGE =
        "لأسباب أمنية لا يُسمح بوضع مفتاح service_role داخل تطبيق Android. استخدم مفتاح anon العام هنا، وضع service_role داخل خادم Supabase Edge Function فقط."
}

class AndroidKeystoreSecretStorage(context: Context) : SecretStorage {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun saveSupabaseApiKey(apiKey: String) {
        saveEncryptedValue(apiKey, KEY_CIPHERTEXT, KEY_IV)
    }

    override fun getSupabaseApiKey(): String = getDecryptedValue(KEY_CIPHERTEXT, KEY_IV)

    override fun hasApiKey(): Boolean = getDecryptedValue(KEY_CIPHERTEXT, KEY_IV).isNotBlank()

    override fun clearApiKey() {
        prefs.edit().remove(KEY_CIPHERTEXT).remove(KEY_IV).apply()
    }

    override fun saveGatewayFunctionToken(token: String) {
        saveEncryptedValue(token, FN_TOKEN_CIPHERTEXT, FN_TOKEN_IV)
    }

    override fun getGatewayFunctionToken(): String =
        getDecryptedValue(FN_TOKEN_CIPHERTEXT, FN_TOKEN_IV)

    override fun hasGatewayFunctionToken(): Boolean =
        getDecryptedValue(FN_TOKEN_CIPHERTEXT, FN_TOKEN_IV).isNotBlank()

    override fun clearGatewayFunctionToken() {
        prefs.edit().remove(FN_TOKEN_CIPHERTEXT).remove(FN_TOKEN_IV).apply()
    }

    override fun saveRewardGatewayToken(token: String) {
        saveEncryptedValue(token, REWARD_TOKEN_CIPHERTEXT, REWARD_TOKEN_IV)
    }

    override fun getRewardGatewayToken(): String =
        getDecryptedValue(REWARD_TOKEN_CIPHERTEXT, REWARD_TOKEN_IV)

    override fun hasRewardGatewayToken(): Boolean =
        getDecryptedValue(REWARD_TOKEN_CIPHERTEXT, REWARD_TOKEN_IV).isNotBlank()

    override fun clearRewardGatewayToken() {
        prefs.edit().remove(REWARD_TOKEN_CIPHERTEXT).remove(REWARD_TOKEN_IV).apply()
    }

    private fun saveEncryptedValue(rawValue: String, cipherKey: String, ivKey: String) {
        val trimmed = rawValue.trim()
        if (trimmed.isEmpty()) {
            prefs.edit().remove(cipherKey).remove(ivKey).apply()
            return
        }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        val iv = cipher.iv
        val encrypted = cipher.doFinal(trimmed.toByteArray(StandardCharsets.UTF_8))

        prefs.edit()
            .putString(cipherKey, Base64.encodeToString(encrypted, Base64.NO_WRAP))
            .putString(ivKey, Base64.encodeToString(iv, Base64.NO_WRAP))
            .apply()
    }

    private fun getDecryptedValue(cipherKey: String, ivKey: String): String {
        val ciphertextB64 = prefs.getString(cipherKey, null) ?: return ""
        val ivB64 = prefs.getString(ivKey, null) ?: return ""
        return try {
            val ciphertext = Base64.decode(ciphertextB64, Base64.NO_WRAP)
            val iv = Base64.decode(ivB64, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                getOrCreateSecretKey(),
                GCMParameterSpec(128, iv)
            )
            String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8)
        } catch (e: Exception) {
            SafeLog.w(TAG, "Keystore decryption failed for entry '$cipherKey'; clearing corrupted secret prefs", e)
            prefs.edit().remove(cipherKey).remove(ivKey).apply()
            ""
        }
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val keyGenerator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            ANDROID_KEYSTORE
        )
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()

        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    companion object {
        private const val TAG = "SecureCredentials"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "otp_gateway_supabase_key_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val PREFS_NAME = "otp_gateway_secure_prefs"
        private const val KEY_CIPHERTEXT = "supabase_api_key_enc"
        private const val KEY_IV = "supabase_api_key_iv"
        private const val FN_TOKEN_CIPHERTEXT = "gateway_fn_token_enc"
        private const val FN_TOKEN_IV = "gateway_fn_token_iv"
        private const val REWARD_TOKEN_CIPHERTEXT = "reward_gw_token_enc"
        private const val REWARD_TOKEN_IV = "reward_gw_token_iv"
    }
}
