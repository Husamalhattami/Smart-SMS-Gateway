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
    val lastSyncError: String? = null,
    // Subscribers read-only mapping for «حساب العامل الذكي»
    val subscribersTableName: String = "subscribers",
    val subNameColumn: String = "full_name",
    val subPhoneColumn: String = "phone",
    val subPlanColumn: String = "plan_name",
    val subStartDateColumn: String = "subscription_start",
    val subEndDateColumn: String = "subscription_end",
    val subOptOutColumn: String = "marketing_opt_out",
    val subSelectQuery: String = "*",
    val renewalTemplate: String = DEFAULT_RENEWAL_TEMPLATE
) {
    companion object {
        const val DEFAULT_RENEWAL_TEMPLATE =
            "مرحبًا بك 🌟\nنود إشعارك بأن باقتك الحالية في تطبيق حساب العامل الذكي قاربت على الانتهاء.\nيرجى تجديد باقتك قبل انتهاء صلاحيتها لضمان استمرار الاستفادة من خدمات التطبيق دون انقطاع.\nشكرًا لثقتك بنا ❤️"
    }
}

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

        val SUBSCRIBERS_TABLE = stringPreferencesKey("subscribers_table")
        val SUB_NAME_COL = stringPreferencesKey("sub_name_col")
        val SUB_PHONE_COL = stringPreferencesKey("sub_phone_col")
        val SUB_PLAN_COL = stringPreferencesKey("sub_plan_col")
        val SUB_START_COL = stringPreferencesKey("sub_start_col")
        val SUB_END_COL = stringPreferencesKey("sub_end_col")
        val SUB_OPTOUT_COL = stringPreferencesKey("sub_optout_col")
        val SUB_SELECT_QUERY = stringPreferencesKey("sub_select_query")
        val RENEWAL_TEMPLATE = stringPreferencesKey("renewal_template")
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
            lastSyncError = prefs[Keys.LAST_SYNC_ERROR],
            subscribersTableName = prefs[Keys.SUBSCRIBERS_TABLE]?.ifBlank { "subscribers" } ?: "subscribers",
            subNameColumn = prefs[Keys.SUB_NAME_COL]?.ifBlank { "full_name" } ?: "full_name",
            subPhoneColumn = prefs[Keys.SUB_PHONE_COL]?.ifBlank { "phone" } ?: "phone",
            subPlanColumn = prefs[Keys.SUB_PLAN_COL]?.ifBlank { "plan_name" } ?: "plan_name",
            subStartDateColumn = prefs[Keys.SUB_START_COL]?.ifBlank { "subscription_start" } ?: "subscription_start",
            subEndDateColumn = prefs[Keys.SUB_END_COL]?.ifBlank { "subscription_end" } ?: "subscription_end",
            subOptOutColumn = prefs[Keys.SUB_OPTOUT_COL]?.ifBlank { "marketing_opt_out" } ?: "marketing_opt_out",
            subSelectQuery = prefs[Keys.SUB_SELECT_QUERY]?.ifBlank { "*" } ?: "*",
            renewalTemplate = prefs[Keys.RENEWAL_TEMPLATE]?.ifBlank {
                GatewayConfig.DEFAULT_RENEWAL_TEMPLATE
            } ?: GatewayConfig.DEFAULT_RENEWAL_TEMPLATE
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

    suspend fun updateSubscribersSettings(
        subscribersTableName: String,
        nameColumn: String,
        phoneColumn: String,
        planColumn: String,
        startDateColumn: String,
        endDateColumn: String,
        optOutColumn: String,
        selectQuery: String,
        renewalTemplate: String
    ) {
        context.gatewayDataStore.edit { prefs ->
            prefs[Keys.SUBSCRIBERS_TABLE] = subscribersTableName.trim().ifBlank { "subscribers" }
            prefs[Keys.SUB_NAME_COL] = nameColumn.trim().ifBlank { "full_name" }
            prefs[Keys.SUB_PHONE_COL] = phoneColumn.trim().ifBlank { "phone" }
            prefs[Keys.SUB_PLAN_COL] = planColumn.trim().ifBlank { "plan_name" }
            prefs[Keys.SUB_START_COL] = startDateColumn.trim().ifBlank { "subscription_start" }
            prefs[Keys.SUB_END_COL] = endDateColumn.trim().ifBlank { "subscription_end" }
            prefs[Keys.SUB_OPTOUT_COL] = optOutColumn.trim().ifBlank { "marketing_opt_out" }
            prefs[Keys.SUB_SELECT_QUERY] = selectQuery.trim().ifBlank { "*" }
            prefs[Keys.RENEWAL_TEMPLATE] = renewalTemplate.trim().ifBlank {
                GatewayConfig.DEFAULT_RENEWAL_TEMPLATE
            }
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
