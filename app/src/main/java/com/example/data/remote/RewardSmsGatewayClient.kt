package com.example.data.remote

import com.example.data.local.GatewayConfig
import com.example.data.local.SupabaseKeySecurity
import com.example.util.SafeLog
import com.squareup.moshi.JsonAdapter
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Locale
import javax.net.ssl.SSLException

data class RemoteRewardSmsRequest(
    val id: String,
    val requestId: String? = null,
    val phoneRaw: String,
    val recipientName: String? = null,
    val rewardType: String? = null,
    val rewardValue: String? = null,
    val rewardReason: String? = null,
    val rewardDetails: String? = null,
    val customMessage: String? = null,
    val rawMessageType: String? = null,
    val sourceApp: String? = null,
    val authorized: Boolean = false,
    val authFlagAllowed: Boolean = false,
    val sourceAllowed: Boolean = false,
    val remoteRetryCount: Int = 0,
    val maxRetries: Int = 3,
    val templateKey: String? = null,
    val templateVersion: Int? = null
) {
    /**
     * Unique internal tracking ID generated locally by Smart SMS Gateway.
     * NOTE: This is NOT a telecom carrier message ID (Android SmsManager does not return one).
     */
    val internalTrackingId: String
        get() {
            val base = requestId?.trim()?.takeIf { it.isNotBlank() } ?: id.trim()
            return "gw-rwd-${base.replace(Regex("[^a-zA-Z0-9_-]"), "-").take(80)}"
        }
}

/**
 * Isolated HTTPS client for the dedicated `reward-sms-gateway` Edge Function,
 * strictly scoped to `public.reward_sms_requests`.
 * - Never sends `service_role` keys from Android.
 * - Never accesses `otp_requests`, `profiles`, `subscriptions`, or rewards tables.
 * - Always authenticates via `x-gateway-token` (`REWARD_SMS_GATEWAY_TOKEN`).
 */
class RewardSmsGatewayClient(
    private val okHttpClient: OkHttpClient = SupabaseClient.defaultOkHttpClient()
) {
    private val moshi: Moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    private val mapType = Types.newParameterizedType(
        Map::class.java,
        String::class.java,
        Any::class.java
    )
    private val mapAdapter: JsonAdapter<Map<String, Any?>> = moshi.adapter(mapType)
    private val edgeFunctionRegex = Regex("^[a-zA-Z0-9][a-zA-Z0-9_-]*$")

    fun validateConfig(config: GatewayConfig, anonApiKey: String, rewardToken: String): String? {
        val rawUrl = config.supabaseUrl.trim()
        if (rawUrl.isBlank()) return "يرجى إدخال رابط مشروع Supabase أولاً"
        if (!rawUrl.startsWith("https://", ignoreCase = true)) {
            return "يجب أن يبدأ رابط Supabase ببروتوكول HTTPS الآمن"
        }
        val parsed = rawUrl.toHttpUrlOrNull() ?: return "صيغة رابط Supabase غير صحيحة"
        val host = parsed.host.lowercase(Locale.ROOT)
        if (host == "localhost" || host == "127.0.0.1" || host == "::1" ||
            host.startsWith("10.") || host.startsWith("192.168.") || host == "169.254.169.254"
        ) {
            return "لا يُسمح باستخدام عناوين محلية غير آمنة"
        }
        val fnName = config.rewardFunctionName.trim().ifBlank { GatewayConfig.DEFAULT_REWARD_FUNCTION_NAME }
        if (!edgeFunctionRegex.matches(fnName)) {
            return "اسم دالة المكافآت غير صالح (مثال: reward-sms-gateway)"
        }
        if (anonApiKey.isBlank()) return "يرجى إدخال مفتاح Supabase anon العام أولاً"
        if (SupabaseKeySecurity.isServiceRoleKey(anonApiKey)) {
            return SupabaseKeySecurity.SERVICE_ROLE_FORBIDDEN_MESSAGE
        }
        if (rewardToken.trim().isBlank()) {
            return "يرجى إدخال رمز REWARD_SMS_GATEWAY_TOKEN في إعدادات بوابة المكافآت"
        }
        if (SupabaseKeySecurity.isServiceRoleKey(rewardToken)) {
            return SupabaseKeySecurity.SERVICE_ROLE_FORBIDDEN_MESSAGE
        }
        return null
    }

    suspend fun testConnection(
        config: GatewayConfig,
        anonApiKey: String,
        rewardToken: String
    ): Result<String> = withContext(Dispatchers.IO) {
        fetchPendingRewards(config, anonApiKey, rewardToken, limit = 1)
            .map { rows ->
                val fnName = config.rewardFunctionName.trim().ifBlank { GatewayConfig.DEFAULT_REWARD_FUNCTION_NAME }
                "تم الاتصال بدالة «$fnName» والتحقق من جدول reward_sms_requests بنجاح (طلبات جاهزة حالياً: ${rows.size})"
            }
    }

    suspend fun fetchPendingRewards(
        config: GatewayConfig,
        anonApiKey: String,
        rewardToken: String,
        limit: Int = 20
    ): Result<List<RemoteRewardSmsRequest>> = withContext(Dispatchers.IO) {
        validateConfig(config, anonApiKey, rewardToken)?.let {
            return@withContext Result.failure(IllegalArgumentException(it))
        }
        callFunction(
            config = config,
            anonApiKey = anonApiKey,
            rewardToken = rewardToken.trim(),
            payload = mapOf(
                "action" to "fetch_pending_rewards",
                "limit" to limit.coerceIn(1, 50)
            )
        ).map { json ->
            @Suppress("UNCHECKED_CAST")
            val rows = (json["requests"] as? List<*>)
                ?.mapNotNull { it as? Map<String, Any?> }
                .orEmpty()
            rows.mapNotNull { parseRewardRow(it, config.maxRetries) }
        }
    }

    suspend fun claimRewardRequest(
        config: GatewayConfig,
        anonApiKey: String,
        rewardToken: String,
        remoteRowId: String,
        deviceId: String
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        validateConfig(config, anonApiKey, rewardToken)?.let {
            return@withContext Result.failure(IllegalArgumentException(it))
        }
        callFunction(
            config = config,
            anonApiKey = anonApiKey,
            rewardToken = rewardToken.trim(),
            payload = mapOf(
                "action" to "claim_reward_request",
                "remoteId" to remoteRowId,
                "gatewayId" to deviceId
            )
        ).map { json -> json["claimed"] as? Boolean ?: false }
    }

    suspend fun reportRewardStatus(
        config: GatewayConfig,
        anonApiKey: String,
        rewardToken: String,
        remoteRowId: String,
        status: String,
        retryCount: Int,
        errorMessage: String?,
        externalMessageId: String?,
        gatewayId: String?,
        simLabel: String?,
        sentAtIso: String?,
        nextRetryAtIso: String?,
        templateKey: String? = null,
        templateVersion: Int? = null,
        providerMessageId: String? = null
    ): Result<Unit> = withContext(Dispatchers.IO) {
        validateConfig(config, anonApiKey, rewardToken)?.let {
            return@withContext Result.failure(IllegalArgumentException(it))
        }
        val payload = buildMap<String, Any?> {
            put("action", "report_reward_status")
            put("remoteId", remoteRowId)
            put("status", status.uppercase(Locale.ROOT))
            put("retryCount", retryCount.coerceAtLeast(0))
            put("errorMessage", errorMessage)
            if (!externalMessageId.isNullOrBlank()) put("externalMessageId", externalMessageId)
            if (!providerMessageId.isNullOrBlank()) put("providerMessageId", providerMessageId)
            if (!templateKey.isNullOrBlank()) put("templateKey", templateKey)
            if (templateVersion != null) put("templateVersion", templateVersion)
            if (!gatewayId.isNullOrBlank()) put("gatewayId", gatewayId)
            if (!simLabel.isNullOrBlank()) put("simLabel", simLabel)
            if (!sentAtIso.isNullOrBlank()) put("sentAtIso", sentAtIso)
            put("nextRetryAtIso", nextRetryAtIso)
        }
        callFunction(config, anonApiKey, rewardToken.trim(), payload).map { Unit }
    }

    internal fun parseRewardRow(
        row: Map<String, Any?>,
        defaultMaxRetries: Int
    ): RemoteRewardSmsRequest? {
        val id = row["id"]?.let { normalizeScalar(it) }?.takeIf { it.isNotBlank() } ?: return null
        val requestId = row["request_id"]?.let { normalizeScalar(it) }?.takeIf { it.isNotBlank() }
        val phone = row["phone"]?.toString()?.trim().orEmpty()
        val recipientName = listOf("recipient_name", "user_name", "beneficiary_name", "display_name")
            .firstNotNullOfOrNull { row[it]?.toString()?.trim()?.takeIf { s -> s.isNotEmpty() } }
        val rewardType = row["reward_type"]?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        val rewardValue = row["reward_value"]?.let { normalizeScalar(it) }?.takeIf { it.isNotEmpty() }
        val rewardReason = row["reward_reason"]?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        val rewardDetails = row["reward_details"]?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        val customMessage = listOf("message", "message_body", "body", "sms_body", "text")
            .firstNotNullOfOrNull { key ->
                row[key]?.toString()
                    ?.replace("\r\n", "\n")
                    ?.replace("\r", "\n")
                    ?.takeIf { it.isNotBlank() }
                    ?.trim()
            }
        val rawMessageType = listOf("message_type", "event_type", "category", "notification_type", "sms_type", "type")
            .firstNotNullOfOrNull { key ->
                row[key]?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            }
        val sourceApp = SupabaseClient.normalizeSourceApp(row["source_app"]?.toString())

        val authFlag = row["is_authorized"] ?: row["authorized"]
        val authOk = when (authFlag) {
            is Boolean -> authFlag
            is String -> authFlag.trim().equals("true", ignoreCase = true) || authFlag.trim() == "1"
            is Number -> authFlag.toInt() == 1
            else -> false
        }
        // Fail-closed: blank, null, or unknown source_app is always rejected
        val sourceAllowed = sourceApp != null &&
            sourceApp.lowercase(Locale.ROOT) in SupabaseClient.ALLOWED_SOURCE_APPS

        val remoteRetries = parseIntField(row["retry_count"], 0).coerceAtLeast(0)
        val maxRetries = parseIntField(row["max_retries"], defaultMaxRetries).coerceIn(0, 10)

        val templateKey = listOf("template_key", "message_template_key")
            .firstNotNullOfOrNull { row[it]?.toString()?.trim()?.takeIf { s -> s.isNotEmpty() } }
        val templateVersion = listOf("template_version", "version")
            .firstNotNullOfOrNull { key ->
                when (val raw = row[key]) {
                    is Number -> raw.toInt()
                    is String -> raw.trim().toIntOrNull()
                    else -> null
                }
            }

        return RemoteRewardSmsRequest(
            id = id,
            requestId = requestId,
            phoneRaw = phone,
            recipientName = recipientName,
            rewardType = rewardType,
            rewardValue = rewardValue,
            rewardReason = rewardReason,
            rewardDetails = rewardDetails,
            customMessage = customMessage,
            rawMessageType = rawMessageType,
            sourceApp = sourceApp,
            authorized = authOk && sourceAllowed,
            authFlagAllowed = authOk,
            sourceAllowed = sourceAllowed,
            remoteRetryCount = remoteRetries,
            maxRetries = maxRetries,
            templateKey = templateKey,
            templateVersion = templateVersion
        )
    }

    private fun callFunction(
        config: GatewayConfig,
        anonApiKey: String,
        rewardToken: String,
        payload: Map<String, Any?>
    ): Result<Map<String, Any?>> {
        val baseUrl = config.supabaseUrl.trim().trimEnd('/').toHttpUrlOrNull()
            ?: return Result.failure(IllegalArgumentException("رابط Supabase غير صالح"))
        val fnName = config.rewardFunctionName.trim().ifBlank { GatewayConfig.DEFAULT_REWARD_FUNCTION_NAME }
        val url = baseUrl.newBuilder()
            .addPathSegment("functions")
            .addPathSegment("v1")
            .addPathSegment(fnName)
            .build()

        val body = mapAdapter.toJson(payload)
            .toRequestBody("application/json; charset=utf-8".toMediaType())

        val request = Request.Builder()
            .url(url)
            .post(body)
            .header("apikey", anonApiKey)
            .header("Authorization", "Bearer $anonApiKey")
            .header("x-gateway-token", rewardToken)
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .build()

        return runCatching {
            okHttpClient.newCall(request).execute().use { response ->
                val respStr = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val parsedErr = runCatching { mapAdapter.fromJson(respStr) }.getOrNull()
                    val errCode = parsedErr?.get("code")?.toString()?.trim()
                    throw RemoteApiException(
                        message = mapFunctionError(response.code, respStr, fnName),
                        httpCode = response.code,
                        errorCode = errCode,
                        rawBody = respStr
                    )
                }
                mapAdapter.fromJson(respStr) ?: emptyMap()
            }
        }.recoverCatching { throw mapNetworkException(it) }
    }

    private fun mapFunctionError(code: Int, body: String, fnName: String): String {
        val parsed = runCatching { mapAdapter.fromJson(body) }.getOrNull()
        val errCode = parsed?.get("code")?.toString()?.trim().orEmpty()
        SafeLog.w("RewardGatewayClient", "Function '$fnName' failed: HTTP $code code=$errCode body=${body.take(240)}")

        return when {
            code == 404 ->
                "خدمة رسائل المكافآت غير متاحة حالياً — يرجى التحقق من نشر الدالة ثم إعادة المحاولة."
            code == 401 ->
                "فشل التحقق من رمز بوابة المكافآت — يرجى التأكد من صحة الرمز في الإعدادات ثم إعادة المحاولة."
            code == 500 && errCode == "GATEWAY_TOKEN_NOT_CONFIGURED" ->
                "إعدادات رمز بوابة المكافآت غير مكتملة على الخادم — يرجى مراجعة الإعدادات ثم إعادة المحاولة."
            code in 500..599 ->
                "حدث خطأ مؤقت في خدمة المكافآت — يرجى إعادة المحاولة."
            else ->
                "تعذر الاتصال بخدمة رسائل المكافآت حالياً — يرجى إعادة المحاولة."
        }
    }

    private fun mapNetworkException(t: Throwable): Throwable = when (t) {
        is UnknownHostException ->
            IllegalStateException("تعذر الوصول إلى خادم Supabase لجدول المكافآت: تحقق من الإنترنت")
        is SocketTimeoutException ->
            IllegalStateException("انتهت مهلة الاتصال بدالة المكافآت: حاول مجدداً")
        is ConnectException ->
            IllegalStateException("تعذر إنشاء اتصال بدالة المكافآت")
        is SSLException ->
            IllegalStateException("فشل التحقق من شهادة الأمان (HTTPS) لدالة المكافآت")
        else -> t
    }

    private fun normalizeScalar(value: Any): String = when (value) {
        is Double -> {
            val asLong = value.toLong()
            if (value == asLong.toDouble()) asLong.toString() else value.toString()
        }
        else -> value.toString().trim()
    }

    private fun parseIntField(value: Any?, fallback: Int): Int = when (value) {
        is Number -> value.toInt()
        is String -> value.trim().toIntOrNull() ?: fallback
        else -> fallback
    }
}
