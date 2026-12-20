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
    val lastSyncWarning: String? = null,
    val lastOtpChannel: String? = null,
    // Subscribers read-only mapping for «حساب العامل الذكي» actual 3 tables
    val profilesTableName: String = DEFAULT_PROFILES_TABLE,
    val subscriptionsTableName: String = DEFAULT_SUBSCRIPTIONS_TABLE,
    val plansTableName: String = DEFAULT_PLANS_TABLE,
    val subNameColumn: String = DEFAULT_NAME_COLUMN,
    val subPhoneColumn: String = DEFAULT_PHONE_COLUMN,
    val subPlanColumn: String = DEFAULT_PLAN_NAME_COLUMN,
    val subStartDateColumn: String = DEFAULT_START_DATE_COLUMN,
    val subEndDateColumn: String = DEFAULT_END_DATE_COLUMN,
    val subStatusColumn: String = DEFAULT_STATUS_COLUMN,
    val subOptOutColumn: String = DEFAULT_OPT_OUT_COLUMN,
    val renewalTemplate: String = DEFAULT_RENEWAL_TEMPLATE,
    val edgeFunctionName: String = DEFAULT_EDGE_FUNCTION_NAME,
    val otpFunctionName: String = DEFAULT_OTP_FUNCTION_NAME,
    val useEdgeFunctionForSubscribers: Boolean = true,
    // Independent reward SMS queue (public.reward_sms_requests via reward-sms-gateway)
    val rewardGatewayEnabled: Boolean = false,
    val rewardFunctionName: String = DEFAULT_REWARD_FUNCTION_NAME
) {
    companion object {
        const val DEFAULT_PROFILES_TABLE = "profiles"
        const val DEFAULT_SUBSCRIPTIONS_TABLE = "subscriptions"
        const val DEFAULT_PLANS_TABLE = "subscription_plans"
        const val DEFAULT_NAME_COLUMN = "display_name"
        const val DEFAULT_PHONE_COLUMN = "phone"
        const val DEFAULT_PLAN_NAME_COLUMN = "name"
        const val DEFAULT_START_DATE_COLUMN = "starts_at"
        const val DEFAULT_END_DATE_COLUMN = "ends_at"
        const val DEFAULT_STATUS_COLUMN = "status"
        const val DEFAULT_OPT_OUT_COLUMN = "marketing_opt_out"
        const val DEFAULT_EDGE_FUNCTION_NAME = "get-subscribers"
        const val DEFAULT_OTP_FUNCTION_NAME = "otp-sms-gateway"
        const val DEFAULT_REWARD_FUNCTION_NAME = "reward-sms-gateway"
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
        val LAST_SYNC_WARNING = stringPreferencesKey("last_sync_warning")
        val LAST_OTP_CHANNEL = stringPreferencesKey("last_otp_channel")

        val PROFILES_TABLE = stringPreferencesKey("profiles_table")
        val SUBSCRIPTIONS_TABLE = stringPreferencesKey("subscriptions_table")
        val PLANS_TABLE = stringPreferencesKey("plans_table")
        val SUB_NAME_COL = stringPreferencesKey("sub_name_col")
        val SUB_PHONE_COL = stringPreferencesKey("sub_phone_col")
        val SUB_PLAN_COL = stringPreferencesKey("sub_plan_col")
        val SUB_START_COL = stringPreferencesKey("sub_start_col")
        val SUB_END_COL = stringPreferencesKey("sub_end_col")
        val SUB_STATUS_COL = stringPreferencesKey("sub_status_col")
        val SUB_OPTOUT_COL = stringPreferencesKey("sub_optout_col")
        val RENEWAL_TEMPLATE = stringPreferencesKey("renewal_template")
        val EDGE_FUNCTION_NAME = stringPreferencesKey("edge_function_name")
        val OTP_FUNCTION_NAME = stringPreferencesKey("otp_function_name")
        val USE_EDGE_FUNCTION = booleanPreferencesKey("use_edge_function_for_subscribers")
        val REWARD_GATEWAY_ENABLED = booleanPreferencesKey("reward_gateway_enabled")
        val REWARD_FUNCTION_NAME = stringPreferencesKey("reward_function_name")

        // Legacy keys kept only to auto-migrate away from old "subscribers" table
        val LEGACY_SUBSCRIBERS_TABLE = stringPreferencesKey("subscribers_table")
    }

    val configFlow: Flow<GatewayConfig> = context.gatewayDataStore.data.map { prefs ->
        val savedProfiles = prefs[Keys.PROFILES_TABLE]?.trim().orEmpty()
        val migratedProfiles = when {
            savedProfiles.isBlank() || savedProfiles.equals("subscribers", ignoreCase = true) ->
                GatewayConfig.DEFAULT_PROFILES_TABLE
            else -> savedProfiles
        }

        val savedSubscriptions = prefs[Keys.SUBSCRIPTIONS_TABLE]?.trim().orEmpty()
        val migratedSubscriptions = when {
            savedSubscriptions.isBlank() || savedSubscriptions.equals("subscribers", ignoreCase = true) ->
                GatewayConfig.DEFAULT_SUBSCRIPTIONS_TABLE
            else -> savedSubscriptions
        }

        val savedPlans = prefs[Keys.PLANS_TABLE]?.trim().orEmpty()
        val migratedPlans = when {
            savedPlans.isBlank() -> GatewayConfig.DEFAULT_PLANS_TABLE
            else -> savedPlans
        }

        val savedNameCol = prefs[Keys.SUB_NAME_COL]?.trim().orEmpty()
        val migratedNameCol = when {
            savedNameCol.isBlank() || savedNameCol == "full_name" ->
                GatewayConfig.DEFAULT_NAME_COLUMN
            else -> savedNameCol
        }

        val savedPlanCol = prefs[Keys.SUB_PLAN_COL]?.trim().orEmpty()
        val migratedPlanCol = when {
            savedPlanCol.isBlank() || savedPlanCol == "plan_name" ->
                GatewayConfig.DEFAULT_PLAN_NAME_COLUMN
            else -> savedPlanCol
        }

        val savedStartCol = prefs[Keys.SUB_START_COL]?.trim().orEmpty()
        val migratedStartCol = when {
            savedStartCol.isBlank() || savedStartCol == "subscription_start" ->
                GatewayConfig.DEFAULT_START_DATE_COLUMN
            else -> savedStartCol
        }

        val savedEndCol = prefs[Keys.SUB_END_COL]?.trim().orEmpty()
        val migratedEndCol = when {
            savedEndCol.isBlank() || savedEndCol == "subscription_end" ->
                GatewayConfig.DEFAULT_END_DATE_COLUMN
            else -> savedEndCol
        }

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
            lastSyncWarning = prefs[Keys.LAST_SYNC_WARNING],
            lastOtpChannel = prefs[Keys.LAST_OTP_CHANNEL],
            profilesTableName = migratedProfiles,
            subscriptionsTableName = migratedSubscriptions,
            plansTableName = migratedPlans,
            subNameColumn = migratedNameCol,
            subPhoneColumn = prefs[Keys.SUB_PHONE_COL]?.ifBlank { GatewayConfig.DEFAULT_PHONE_COLUMN }
                ?: GatewayConfig.DEFAULT_PHONE_COLUMN,
            subPlanColumn = migratedPlanCol,
            subStartDateColumn = migratedStartCol,
            subEndDateColumn = migratedEndCol,
            subStatusColumn = prefs[Keys.SUB_STATUS_COL]?.ifBlank { GatewayConfig.DEFAULT_STATUS_COLUMN }
                ?: GatewayConfig.DEFAULT_STATUS_COLUMN,
            subOptOutColumn = prefs[Keys.SUB_OPTOUT_COL]?.ifBlank { GatewayConfig.DEFAULT_OPT_OUT_COLUMN }
                ?: GatewayConfig.DEFAULT_OPT_OUT_COLUMN,
            renewalTemplate = prefs[Keys.RENEWAL_TEMPLATE]?.ifBlank {
                GatewayConfig.DEFAULT_RENEWAL_TEMPLATE
            } ?: GatewayConfig.DEFAULT_RENEWAL_TEMPLATE,
            edgeFunctionName = prefs[Keys.EDGE_FUNCTION_NAME]?.trim()?.ifBlank {
                GatewayConfig.DEFAULT_EDGE_FUNCTION_NAME
            } ?: GatewayConfig.DEFAULT_EDGE_FUNCTION_NAME,
            otpFunctionName = prefs[Keys.OTP_FUNCTION_NAME]?.trim()?.ifBlank {
                GatewayConfig.DEFAULT_OTP_FUNCTION_NAME
            } ?: GatewayConfig.DEFAULT_OTP_FUNCTION_NAME,
            useEdgeFunctionForSubscribers = prefs[Keys.USE_EDGE_FUNCTION] ?: true,
            rewardGatewayEnabled = prefs[Keys.REWARD_GATEWAY_ENABLED] ?: false,
            rewardFunctionName = prefs[Keys.REWARD_FUNCTION_NAME]?.trim()?.ifBlank {
                GatewayConfig.DEFAULT_REWARD_FUNCTION_NAME
            } ?: GatewayConfig.DEFAULT_REWARD_FUNCTION_NAME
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
        profilesTableName: String,
        subscriptionsTableName: String,
        plansTableName: String,
        nameColumn: String,
        phoneColumn: String,
        planColumn: String,
        startDateColumn: String,
        endDateColumn: String,
        statusColumn: String,
        optOutColumn: String,
        renewalTemplate: String,
        edgeFunctionName: String = GatewayConfig.DEFAULT_EDGE_FUNCTION_NAME,
        useEdgeFunctionForSubscribers: Boolean = true
    ) {
        context.gatewayDataStore.edit { prefs ->
            val cleanProfiles = profilesTableName.trim()
            prefs[Keys.PROFILES_TABLE] = if (cleanProfiles.isBlank() || cleanProfiles.equals("subscribers", true)) {
                GatewayConfig.DEFAULT_PROFILES_TABLE
            } else cleanProfiles

            val cleanSubs = subscriptionsTableName.trim()
            prefs[Keys.SUBSCRIPTIONS_TABLE] = if (cleanSubs.isBlank() || cleanSubs.equals("subscribers", true)) {
                GatewayConfig.DEFAULT_SUBSCRIPTIONS_TABLE
            } else cleanSubs

            prefs[Keys.PLANS_TABLE] = plansTableName.trim().ifBlank { GatewayConfig.DEFAULT_PLANS_TABLE }
            prefs[Keys.SUB_NAME_COL] = nameColumn.trim().ifBlank { GatewayConfig.DEFAULT_NAME_COLUMN }
            prefs[Keys.SUB_PHONE_COL] = phoneColumn.trim().ifBlank { GatewayConfig.DEFAULT_PHONE_COLUMN }
            prefs[Keys.SUB_PLAN_COL] = planColumn.trim().ifBlank { GatewayConfig.DEFAULT_PLAN_NAME_COLUMN }
            prefs[Keys.SUB_START_COL] = startDateColumn.trim().ifBlank { GatewayConfig.DEFAULT_START_DATE_COLUMN }
            prefs[Keys.SUB_END_COL] = endDateColumn.trim().ifBlank { GatewayConfig.DEFAULT_END_DATE_COLUMN }
            prefs[Keys.SUB_STATUS_COL] = statusColumn.trim().ifBlank { GatewayConfig.DEFAULT_STATUS_COLUMN }
            prefs[Keys.SUB_OPTOUT_COL] = optOutColumn.trim().ifBlank { GatewayConfig.DEFAULT_OPT_OUT_COLUMN }
            prefs[Keys.RENEWAL_TEMPLATE] = renewalTemplate.trim().ifBlank {
                GatewayConfig.DEFAULT_RENEWAL_TEMPLATE
            }
            prefs[Keys.EDGE_FUNCTION_NAME] = edgeFunctionName.trim().ifBlank {
                GatewayConfig.DEFAULT_EDGE_FUNCTION_NAME
            }
            prefs[Keys.USE_EDGE_FUNCTION] = useEdgeFunctionForSubscribers
            prefs.remove(Keys.LEGACY_SUBSCRIBERS_TABLE)
        }
    }

    suspend fun setSelectedSubscriptionId(subId: Int) {
        context.gatewayDataStore.edit { it[Keys.SELECTED_SUB_ID] = subId }
    }

    suspend fun setGatewayEnabled(enabled: Boolean) {
        context.gatewayDataStore.edit { it[Keys.GATEWAY_ENABLED] = enabled }
    }

    suspend fun updateRewardGatewaySettings(
        enabled: Boolean,
        functionName: String
    ) {
        context.gatewayDataStore.edit { prefs ->
            prefs[Keys.REWARD_GATEWAY_ENABLED] = enabled
            prefs[Keys.REWARD_FUNCTION_NAME] = functionName.trim().ifBlank {
                GatewayConfig.DEFAULT_REWARD_FUNCTION_NAME
            }
        }
    }

    suspend fun recordSyncResult(
        timestamp: Long,
        error: String?,
        warning: String? = null,
        otpChannel: String? = null
    ) {
        context.gatewayDataStore.edit { prefs ->
            prefs[Keys.LAST_SYNC_AT] = timestamp
            if (error.isNullOrBlank()) {
                prefs.remove(Keys.LAST_SYNC_ERROR)
            } else {
                prefs[Keys.LAST_SYNC_ERROR] = error
            }
            if (warning.isNullOrBlank()) {
                prefs.remove(Keys.LAST_SYNC_WARNING)
            } else {
                prefs[Keys.LAST_SYNC_WARNING] = warning
            }
            if (!otpChannel.isNullOrBlank()) {
                prefs[Keys.LAST_OTP_CHANNEL] = otpChannel
            }
        }
    }
}
