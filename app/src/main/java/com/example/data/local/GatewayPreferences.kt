package com.example.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.util.UUID

private val Context.gatewayDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "otp_gateway_settings"
)

data class GatewayConfig(
    val supabaseUrl: String = "",
    val tableName: String = "otp_requests",
    val phoneColumn: String = "phone",
    val codeColumn: String = "otp_code",
    val messageColumn: String = "message",
    val statusColumn: String = "status",
    val pollIntervalSeconds: Int = 10,
    val maxRetries: Int = 3,
    val smsTemplate: String = "رمز التحقق الخاص بك في تطبيق حساب العامل الذكي هو: {code}",
    val selectedSubscriptionId: Int = -1,
    val gatewayEnabled: Boolean = false,
    val autoStartOnBoot: Boolean = true,
    val deviceId: String = "",
    val lastSyncAt: Long = 0L,
    val lastSyncError: String? = null
)

class GatewayPreferences(private val context: Context) {

    private object Keys {
        val SUPABASE_URL = stringPreferencesKey("supabase_url")
        val TABLE_NAME = stringPreferencesKey("table_name")
        val PHONE_COLUMN = stringPreferencesKey("phone_column")
        val CODE_COLUMN = stringPreferencesKey("code_column")
        val MESSAGE_COLUMN = stringPreferencesKey("message_column")
        val STATUS_COLUMN = stringPreferencesKey("status_column")
        val POLL_INTERVAL_SECONDS = intPreferencesKey("poll_interval_seconds")
        val MAX_RETRIES = intPreferencesKey("max_retries")
        val SMS_TEMPLATE = stringPreferencesKey("sms_template")
        val SELECTED_SUB_ID = intPreferencesKey("selected_sub_id")
        val GATEWAY_ENABLED = booleanPreferencesKey("gateway_enabled")
        val AUTO_START_BOOT = booleanPreferencesKey("auto_start_boot")
        val DEVICE_ID = stringPreferencesKey("device_id")
        val LAST_SYNC_AT = longPreferencesKey("last_sync_at")
        val LAST_SYNC_ERROR = stringPreferencesKey("last_sync_error")
    }

    val configFlow: Flow<GatewayConfig> = context.gatewayDataStore.data.map { prefs ->
        GatewayConfig(
            supabaseUrl = prefs[Keys.SUPABASE_URL].orEmpty(),
            tableName = prefs[Keys.TABLE_NAME]?.ifBlank { "otp_requests" } ?: "otp_requests",
            phoneColumn = prefs[Keys.PHONE_COLUMN]?.ifBlank { "phone" } ?: "phone",
            codeColumn = prefs[Keys.CODE_COLUMN]?.ifBlank { "otp_code" } ?: "otp_code",
            messageColumn = prefs[Keys.MESSAGE_COLUMN]?.ifBlank { "message" } ?: "message",
            statusColumn = prefs[Keys.STATUS_COLUMN]?.ifBlank { "status" } ?: "status",
            pollIntervalSeconds = (prefs[Keys.POLL_INTERVAL_SECONDS] ?: 10).coerceIn(5, 300),
            maxRetries = (prefs[Keys.MAX_RETRIES] ?: 3).coerceIn(0, 10),
            smsTemplate = prefs[Keys.SMS_TEMPLATE]?.ifBlank {
                "رمز التحقق الخاص بك في تطبيق حساب العامل الذكي هو: {code}"
            } ?: "رمز التحقق الخاص بك في تطبيق حساب العامل الذكي هو: {code}",
            selectedSubscriptionId = prefs[Keys.SELECTED_SUB_ID] ?: -1,
            gatewayEnabled = prefs[Keys.GATEWAY_ENABLED] ?: false,
            autoStartOnBoot = prefs[Keys.AUTO_START_BOOT] ?: true,
            deviceId = prefs[Keys.DEVICE_ID].orEmpty(),
            lastSyncAt = prefs[Keys.LAST_SYNC_AT] ?: 0L,
            lastSyncError = prefs[Keys.LAST_SYNC_ERROR]
        )
    }

    suspend fun getOrCreateDeviceId(): String {
        val current = configFlow.first().deviceId
        if (current.isNotBlank()) return current
        val generated = "gw-${UUID.randomUUID().toString().take(8)}"
        context.gatewayDataStore.edit { it[Keys.DEVICE_ID] = generated }
        return generated
    }

    suspend fun updateConnectionSettings(
        supabaseUrl: String,
        tableName: String,
        phoneColumn: String,
        codeColumn: String,
        messageColumn: String,
        statusColumn: String,
        pollIntervalSeconds: Int,
        maxRetries: Int,
        smsTemplate: String,
        autoStartOnBoot: Boolean
    ) {
        context.gatewayDataStore.edit { prefs ->
            prefs[Keys.SUPABASE_URL] = supabaseUrl.trim().trimEnd('/')
            prefs[Keys.TABLE_NAME] = tableName.trim().ifBlank { "otp_requests" }
            prefs[Keys.PHONE_COLUMN] = phoneColumn.trim().ifBlank { "phone" }
            prefs[Keys.CODE_COLUMN] = codeColumn.trim().ifBlank { "otp_code" }
            prefs[Keys.MESSAGE_COLUMN] = messageColumn.trim().ifBlank { "message" }
            prefs[Keys.STATUS_COLUMN] = statusColumn.trim().ifBlank { "status" }
            prefs[Keys.POLL_INTERVAL_SECONDS] = pollIntervalSeconds.coerceIn(5, 300)
            prefs[Keys.MAX_RETRIES] = maxRetries.coerceIn(0, 10)
            prefs[Keys.SMS_TEMPLATE] = smsTemplate.trim()
            prefs[Keys.AUTO_START_BOOT] = autoStartOnBoot
        }
    }

    suspend fun setSelectedSubscriptionId(subId: Int) {
        context.gatewayDataStore.edit { it[Keys.SELECTED_SUB_ID] = subId }
    }

    suspend fun setGatewayEnabled(enabled: Boolean) {
        context.gatewayDataStore.edit { it[Keys.GATEWAY_ENABLED] = enabled }
    }

    suspend fun recordSyncResult(timestamp: Long, error: String?) {
        context.gatewayDataStore.edit { prefs ->
            prefs[Keys.LAST_SYNC_AT] = timestamp
            if (error.isNullOrBlank()) {
                prefs.remove(Keys.LAST_SYNC_ERROR)
            } else {
                prefs[Keys.LAST_SYNC_ERROR] = error
            }
        }
    }
}
