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
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

data class RemoteOtpRequest(
    val remoteId: String,
    val phoneRaw: String,
    val otpCode: String,
    val customMessage: String?,
    val requestType: String = "OTP",
    val recipientName: String? = null,
    val rewardType: String? = null,
    val rewardValue: String? = null,
    val rewardReason: String? = null,
    val rewardDetails: String? = null,
    val sourceApp: String? = null,
    val authorized: Boolean = true,
    val rawStatus: String = "pending",
    val authFlagAllowed: Boolean = true,
    val sourceAppAllowed: Boolean = true,
    val rawAuthFlag: String? = null,
    val templateKey: String? = null,
    val templateVersion: Int? = null,
    val purpose: String? = null,
    val expiryMinutes: String? = null
) {
    val isRewardRequest: Boolean
        get() = requestType.equals("REWARD", ignoreCase = true) ||
            requestType.contains("مكاف") ||
            !rewardType.isNullOrBlank() ||
            !rewardValue.isNullOrBlank()
}

/**
 * Internal API exception carrying raw HTTP/PostgREST metadata solely for retry/fallback
 * decisions and sanitized Logcat logging — NEVER shown verbatim to end users.
 */
class RemoteApiException(
    override val message: String,
    val httpCode: Int = 0,
    val errorCode: String? = null,
    val rawBody: String = ""
) : IllegalStateException(message)

data class GatewayHealthState(
    val pendingCount: Int = 0,
    val processingCount: Int = 0,
    val stuckProcessingCount: Int = 0,
    val checkedAtMillis: Long? = null,
    val isAvailable: Boolean = false,
    val errorArabic: String? = null
)

sealed class RemoteDispatchClaimResult {
    data object Claimed : RemoteDispatchClaimResult()
    data object AlreadyClaimed : RemoteDispatchClaimResult()
    data object TableNotConfigured : RemoteDispatchClaimResult()
    data class Error(val messageArabic: String) : RemoteDispatchClaimResult()
}

data class OtpFetchResult(
    val requests: List<RemoteOtpRequest>,
    val channel: String,
    val usedDirectAnonRest: Boolean,
    val droppedMalformedCount: Int = 0,
    val unauthorizedPendingCount: Int = 0,
    val untrustedSourceCount: Int = 0,
    val warning: String? = null
)

class SupabaseClient(
    private val okHttpClient: OkHttpClient = defaultOkHttpClient()
) {
    private val moshi: Moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    private val listOfMapsType = Types.newParameterizedType(
        List::class.java,
        Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java)
    )
    private val listAdapter: JsonAdapter<List<Map<String, Any?>>> =
        moshi.adapter(listOfMapsType)

    private val mapType = Types.newParameterizedType(
        Map::class.java,
        String::class.java,
        Any::class.java
    )
    private val mapAdapter: JsonAdapter<Map<String, Any?>> = moshi.adapter(mapType)

    private val identifierRegex = Regex("^[a-zA-Z_][a-zA-Z0-9_]*$")
    private val edgeFunctionRegex = Regex("^[a-zA-Z0-9][a-zA-Z0-9_-]*$")

    fun validateUrlAndIdentifier(config: GatewayConfig): String? {
        val baseErr = validateBaseUrlOnly(config.supabaseUrl)
        if (baseErr != null) return baseErr

        if (!identifierRegex.matches(config.tableName)) return "اسم الجدول غير صالح"
        if (!identifierRegex.matches(config.phoneColumn)) return "اسم عمود الهاتف غير صالح"
        if (!identifierRegex.matches(config.codeColumn)) return "اسم عمود الرمز غير صالح"
        if (!identifierRegex.matches(config.statusColumn)) return "اسم عمود الحالة غير صالح"
        if (!identifierRegex.matches(config.messageColumn)) return "اسم عمود الرسالة غير صالح"
        return null
    }

    fun validateSubscribersConfig(config: GatewayConfig): String? {
        val baseErr = validateBaseUrlOnly(config.supabaseUrl)
        if (baseErr != null) return baseErr

        if (config.useEdgeFunctionForSubscribers && !edgeFunctionRegex.matches(config.edgeFunctionName.trim())) {
            return "اسم دالة Edge Function غير صالح (مثال: get-subscribers)"
        }
        if (!identifierRegex.matches(config.profilesTableName)) return "اسم جدول الملفات الشخصية (profiles) غير صالح"
        if (!identifierRegex.matches(config.subscriptionsTableName)) return "اسم جدول الاشتراكات (subscriptions) غير صالح"
        if (!identifierRegex.matches(config.plansTableName)) return "اسم جدول الباقات (subscription_plans) غير صالح"
        if (!identifierRegex.matches(config.subNameColumn)) return "اسم عمود اسم المشترك غير صالح"
        if (!identifierRegex.matches(config.subPhoneColumn)) return "اسم عمود هاتف المشترك غير صالح"
        if (!identifierRegex.matches(config.subPlanColumn)) return "اسم عمود اسم الباقة غير صالح"
        if (!identifierRegex.matches(config.subStartDateColumn)) return "اسم عمود تاريخ الاشتراك غير صالح"
        if (!identifierRegex.matches(config.subEndDateColumn)) return "اسم عمود تاريخ الانتهاء غير صالح"
        if (!identifierRegex.matches(config.subStatusColumn)) return "اسم عمود حالة الاشتراك غير صالح"
        if (!identifierRegex.matches(config.subOptOutColumn)) return "اسم عمود إلغاء الاشتراك غير صالح"
        if (config.subPhoneColumn.lowercase() in setOf("email", "user_email", "mail", "contact_email", "e_mail")) {
            return "لا يُسمح باختيار عمود البريد الإلكتروني كعمود لرقم الهاتف"
        }
        return null
    }

    private fun validateBaseUrlOnly(rawInput: String): String? {
        val rawUrl = rawInput.trim()
        if (rawUrl.isBlank()) return "يرجى إدخال رابط مشروع Supabase"
        if (!rawUrl.startsWith("https://", ignoreCase = true)) {
            return "يجب أن يبدأ رابط Supabase ببروتوكول HTTPS الآمن (https://)"
        }
        val parsed = rawUrl.toHttpUrlOrNull()
            ?: return "صيغة رابط Supabase غير صحيحة"

        val host = parsed.host.lowercase()
        if (host == "localhost" || host == "127.0.0.1" || host == "::1" ||
            host.startsWith("10.") || host.startsWith("192.168.") || host == "169.254.169.254"
        ) {
            return "لا يُسمح باستخدام عناوين محلية أو داخلية غير آمنة"
        }
        val isPrivateLocal = runCatching {
            val addr = InetAddress.getByName(host)
            addr.isLoopbackAddress || addr.isSiteLocalAddress || addr.isLinkLocalAddress
        }.getOrDefault(false)
        if (isPrivateLocal && !host.contains(".")) {
            return "عنوان الخادم غير مسموح به"
        }
        return null
    }

    suspend fun testConnection(
        config: GatewayConfig,
        apiKey: String,
        gatewayToken: String = ""
    ): Result<String> =
        withContext(Dispatchers.IO) {
            validateUrlAndIdentifier(config)?.let {
                return@withContext Result.failure(IllegalArgumentException(it))
            }
            if (apiKey.isBlank()) {
                return@withContext Result.failure(IllegalArgumentException("يرجى إدخال مفتاح Supabase API"))
            }
            if (SupabaseKeySecurity.isServiceRoleKey(apiKey)) {
                return@withContext Result.failure(IllegalArgumentException(SupabaseKeySecurity.SERVICE_ROLE_FORBIDDEN_MESSAGE))
            }

            val cleanToken = gatewayToken.trim()
            val edgeNote = if (config.useEdgeFunctionForSubscribers && cleanToken.isNotBlank() &&
                !SupabaseKeySecurity.isServiceRoleKey(cleanToken)
            ) {
                val otpFnName = config.otpFunctionName.trim().ifBlank { GatewayConfig.DEFAULT_OTP_FUNCTION_NAME }
                val legacyFnName = config.edgeFunctionName.trim().ifBlank { GatewayConfig.DEFAULT_EDGE_FUNCTION_NAME }

                val dedicatedCheck = callEdgeFunction(
                    config = config,
                    anonApiKey = apiKey,
                    gatewayToken = cleanToken,
                    fnName = otpFnName,
                    payload = mapOf(
                        "action" to "fetch_pending_otp",
                        "tableName" to config.tableName,
                        "statusCol" to config.statusColumn,
                        "limit" to 5
                    )
                )
                if (dedicatedCheck.isSuccess) {
                    val json = dedicatedCheck.getOrThrow()
                    @Suppress("UNCHECKED_CAST")
                    val rows = (json["requests"] as? List<*>)
                        ?.mapNotNull { it as? Map<String, Any?> }
                        .orEmpty()
                    val parsed = rows.mapNotNull { parseRemoteRequestRow(it, config) }
                    val serverUnauth = (json["unauthorizedPendingCount"] as? Number)?.toInt() ?: 0
                    val serverUntrusted = (json["untrustedSourceCount"] as? Number)?.toInt() ?: 0
                    val extraDiag = buildServerAuthDiagnosticSummary(serverUnauth, serverUntrusted)
                    val authWarning = buildAuthDiagnosticSummary(parsed)
                    val dropped = rows.size - parsed.size
                    val droppedNote = if (dropped > 0) "\nتنبيه: تم تخطي $dropped صف بدون معرّف (id) صالح." else ""
                    return@withContext Result.success(
                        "تم الاتصال بجدول «${config.tableName}» عبر الدالة المستقلة «$otpFnName» بنجاح (الطلبات المعلقة المصرح بها: ${parsed.size})$authWarning$extraDiag$droppedNote"
                    )
                }
                val dedicatedErr = dedicatedCheck.exceptionOrNull()
                if (!shouldFallbackFromEdgeToRest(dedicatedErr)) {
                    return@withContext Result.failure(
                        dedicatedErr ?: IllegalStateException("تعذر التحقق من مسار OTP عبر «$otpFnName»")
                    )
                }

                // Fallback compatibility check against legacy get-subscribers Edge Function
                val legacyCheck = callEdgeFunction(
                    config = config,
                    anonApiKey = apiKey,
                    gatewayToken = cleanToken,
                    fnName = legacyFnName,
                    payload = mapOf(
                        "action" to "fetch_pending_requests",
                        "tableName" to config.tableName,
                        "statusCol" to config.statusColumn,
                        "limit" to 5
                    )
                )
                if (legacyCheck.isSuccess) {
                    @Suppress("UNCHECKED_CAST")
                    val rows = (legacyCheck.getOrThrow()["requests"] as? List<*>)
                        ?.mapNotNull { it as? Map<String, Any?> }
                        .orEmpty()
                    val parsed = rows.mapNotNull { parseRemoteRequestRow(it, config) }
                    val authWarning = buildAuthDiagnosticSummary(parsed)
                    return@withContext Result.success(
                        "تم الاتصال بجدول «${config.tableName}» عبر دالة «$legacyFnName» بنجاح (الطلبات المعلقة المرئية: ${parsed.size})$authWarning\nملاحظة: يوصى بنشر الدالة المستقلة «$otpFnName»."
                    )
                }
                val edgeErr = legacyCheck.exceptionOrNull()
                if (!shouldFallbackFromEdgeToRest(edgeErr)) {
                    return@withContext Result.failure(
                        edgeErr ?: IllegalStateException("تعذر التحقق من مسار OTP عبر Edge Function")
                    )
                }
                "\nتنبيه: دالة «$otpFnName» ودالة «$legacyFnName» غير منشورتين — تم الفحص عبر anon REST مباشرة."
            } else if (config.useEdgeFunctionForSubscribers && cleanToken.isBlank()) {
                "\nتنبيه: رمز SMS_GATEWAY_TOKEN غير محفوظ — تم الفحص عبر anon REST مباشرة."
            } else {
                ""
            }

            val baseUrl = config.supabaseUrl.trim().trimEnd('/').toHttpUrlOrNull()
                ?: return@withContext Result.failure(IllegalArgumentException("رابط Supabase غير صالح"))

            val url = baseUrl.newBuilder()
                .addPathSegment("rest")
                .addPathSegment("v1")
                .addPathSegment(config.tableName)
                .addQueryParameter("select", "id,${config.statusColumn}")
                .addQueryParameter("limit", "1")
                .build()

            val request = Request.Builder()
                .url(url)
                .get()
                .header("apikey", apiKey)
                .header("Authorization", "Bearer $apiKey")
                .header("Accept", "application/json")
                .build()

            runCatching {
                okHttpClient.newCall(request).execute().use { response ->
                    val errBody = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        throw RemoteApiException(
                            message = mapHttpError(response.code, errBody, config.tableName),
                            httpCode = response.code,
                            rawBody = errBody
                        )
                    }
                    val pendingCheck = fetchPendingViaRestWithMeta(config, apiKey, 5)
                    val pendingNote = pendingCheck.getOrNull()?.let { meta ->
                        val rlsWarn = if (meta.requests.isEmpty()) {
                            "\nتحذير RLS: أعاد الاستعلام بمفتاح anon عدداً (0) من الصفوف. إذا كانت لديك طلبات فعلية في «${config.tableName}» فغالباً سياسة RLS تحجب القراءة عن anon بصمت (HTTP 200 []). انشر دالة «${config.otpFunctionName}» واضبط SMS_GATEWAY_TOKEN بدلاً من فتح الجدول للقراءة العامة."
                        } else {
                            ""
                        }
                        " — الطلبات المعلقة الجاهزة للقراءة عبر anon REST: ${meta.requests.size}${buildAuthDiagnosticSummary(meta.requests)}$rlsWarn"
                    }.orEmpty()
                    "تم الوصول إلى خادم Supabase وجدول «${config.tableName}»$pendingNote$edgeNote"
                }
            }.recoverCatching { throw mapNetworkException(it) }
        }

    suspend fun fetchPendingRequests(
        config: GatewayConfig,
        apiKey: String,
        limit: Int = 20,
        gatewayToken: String = ""
    ): Result<List<RemoteOtpRequest>> = fetchPendingRequestsWithMeta(
        config = config,
        apiKey = apiKey,
        limit = limit,
        gatewayToken = gatewayToken
    ).map { it.requests }

    suspend fun fetchPendingRequestsWithMeta(
        config: GatewayConfig,
        apiKey: String,
        limit: Int = 20,
        gatewayToken: String = ""
    ): Result<OtpFetchResult> = withContext(Dispatchers.IO) {
        validateUrlAndIdentifier(config)?.let {
            return@withContext Result.failure(IllegalArgumentException(it))
        }
        if (apiKey.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("مفتاح Supabase غير مضبوط"))
        }
        if (SupabaseKeySecurity.isServiceRoleKey(apiKey)) {
            return@withContext Result.failure(IllegalArgumentException(SupabaseKeySecurity.SERVICE_ROLE_FORBIDDEN_MESSAGE))
        }

        val cleanToken = gatewayToken.trim()
        var fallbackNote: String? = null
        if (config.useEdgeFunctionForSubscribers && cleanToken.isNotBlank() && !SupabaseKeySecurity.isServiceRoleKey(cleanToken)) {
            val otpFnName = config.otpFunctionName.trim().ifBlank { GatewayConfig.DEFAULT_OTP_FUNCTION_NAME }
            val dedicatedResult = callEdgeFunction(
                config = config,
                anonApiKey = apiKey,
                gatewayToken = cleanToken,
                fnName = otpFnName,
                payload = mapOf(
                    "action" to "fetch_pending_otp",
                    "tableName" to config.tableName,
                    "statusCol" to config.statusColumn,
                    "limit" to limit.coerceIn(1, 50)
                )
            )
            if (dedicatedResult.isSuccess) {
                val json = dedicatedResult.getOrThrow()
                @Suppress("UNCHECKED_CAST")
                val rows = (json["requests"] as? List<*>)
                    ?.mapNotNull { it as? Map<String, Any?> }
                    .orEmpty()
                val parsed = rows.mapNotNull { parseRemoteRequestRow(it, config) }
                val dropped = rows.size - parsed.size
                val serverUnauth = (json["unauthorizedPendingCount"] as? Number)?.toInt() ?: 0
                val serverUntrusted = (json["untrustedSourceCount"] as? Number)?.toInt() ?: 0
                val warnParts = buildList {
                    if (dropped > 0) add("تم تخطي $dropped صف بدون معرّف id صالح")
                    if (serverUnauth > 0) add("يوجد $serverUnauth طلب معلق غير مصرح به (is_authorized=false أو null)")
                    if (serverUntrusted > 0) add("يوجد $serverUntrusted طلب معلق من مصدر غير معتمد")
                }
                return@withContext Result.success(
                    OtpFetchResult(
                        requests = parsed,
                        channel = otpFnName,
                        usedDirectAnonRest = false,
                        droppedMalformedCount = dropped,
                        unauthorizedPendingCount = serverUnauth,
                        untrustedSourceCount = serverUntrusted,
                        warning = warnParts.joinToString(" | ").ifBlank { null }
                    )
                )
            }
            if (!shouldFallbackFromEdgeToRest(dedicatedResult.exceptionOrNull())) {
                return@withContext Result.failure(dedicatedResult.exceptionOrNull()!!)
            }

            // Backwards-compatible fallback to legacy get-subscribers Edge Function if otp-sms-gateway is not yet deployed
            val legacyFnName = config.edgeFunctionName.trim().ifBlank { GatewayConfig.DEFAULT_EDGE_FUNCTION_NAME }
            val legacyResult = callEdgeFunction(
                config = config,
                anonApiKey = apiKey,
                gatewayToken = cleanToken,
                fnName = legacyFnName,
                payload = mapOf(
                    "action" to "fetch_pending_requests",
                    "tableName" to config.tableName,
                    "statusCol" to config.statusColumn,
                    "limit" to limit.coerceIn(1, 50)
                )
            )
            if (legacyResult.isSuccess) {
                @Suppress("UNCHECKED_CAST")
                val rows = (legacyResult.getOrThrow()["requests"] as? List<*>)
                    ?.mapNotNull { it as? Map<String, Any?> }
                    .orEmpty()
                val parsed = rows.mapNotNull { parseRemoteRequestRow(it, config) }
                val dropped = rows.size - parsed.size
                return@withContext Result.success(
                    OtpFetchResult(
                        requests = parsed,
                        channel = legacyFnName,
                        usedDirectAnonRest = false,
                        droppedMalformedCount = dropped,
                        warning = if (dropped > 0) "تم تخطي $dropped صف بدون معرّف id صالح" else null
                    )
                )
            }
            if (!shouldFallbackFromEdgeToRest(legacyResult.exceptionOrNull())) {
                return@withContext Result.failure(legacyResult.exceptionOrNull()!!)
            }
            fallbackNote = "دالتا «$otpFnName» و«$legacyFnName» غير منشورتين (404) — تم الرجوع لقراءة anon REST."
        } else if (config.useEdgeFunctionForSubscribers && cleanToken.isBlank()) {
            fallbackNote = "لم يُضبط رمز SMS_GATEWAY_TOKEN — تُستخدم قراءة anon REST المباشرة."
        }

        val restFallback = fetchPendingViaRestWithMeta(config, apiKey, limit)
        restFallback.map { meta ->
            val warnParts = buildList {
                if (meta.droppedMalformedCount > 0) {
                    add("تم تخطي ${meta.droppedMalformedCount} صف بدون معرّف id صالح")
                }
                if (meta.requests.isEmpty()) {
                    add("لا توجد صفوف مرئية عبر anon REST (قد يكون RLS يحجب القراءة بـ HTTP 200 [])")
                    fallbackNote?.let { add(it) }
                }
            }
            meta.copy(warning = warnParts.joinToString(" — ").ifBlank { null })
        }
    }

    private fun fetchPendingViaRestWithMeta(
        config: GatewayConfig,
        apiKey: String,
        limit: Int
    ): Result<OtpFetchResult> {
        val lowerAttempt = queryPendingRowsRest(
            config = config,
            apiKey = apiKey,
            statusValue = "pending",
            limit = limit,
            orderByCreatedAt = true
        )
        val firstRows = if (lowerAttempt.isSuccess) {
            lowerAttempt
        } else {
            if (isMissingColumnError(lowerAttempt.exceptionOrNull(), "created_at")) {
                queryPendingRowsRest(
                    config = config,
                    apiKey = apiKey,
                    statusValue = "pending",
                    limit = limit,
                    orderByCreatedAt = false
                )
            } else {
                lowerAttempt
            }
        }

        if (firstRows.isFailure) return firstRows
        val found = firstRows.getOrThrow()
        if (found.requests.isNotEmpty() || found.droppedMalformedCount > 0) return Result.success(found)

        // Secondary check for uppercase 'PENDING' rows inserted by hooks with different casing
        val upperAttempt = queryPendingRowsRest(
            config = config,
            apiKey = apiKey,
            statusValue = "PENDING",
            limit = limit,
            orderByCreatedAt = false
        )
        return if (upperAttempt.isSuccess) upperAttempt else Result.success(found)
    }

    private fun queryPendingRowsRest(
        config: GatewayConfig,
        apiKey: String,
        statusValue: String,
        limit: Int,
        orderByCreatedAt: Boolean
    ): Result<OtpFetchResult> {
        val baseUrl = config.supabaseUrl.trim().trimEnd('/').toHttpUrlOrNull()
            ?: return Result.failure(IllegalArgumentException("رابط Supabase غير صالح"))

        val urlBuilder = baseUrl.newBuilder()
            .addPathSegment("rest")
            .addPathSegment("v1")
            .addPathSegment(config.tableName)
            .addQueryParameter(config.statusColumn, "eq.$statusValue")
            .addQueryParameter("limit", limit.toString())
        if (orderByCreatedAt) {
            urlBuilder.addQueryParameter("order", "created_at.asc")
        }

        val request = Request.Builder()
            .url(urlBuilder.build())
            .get()
            .header("apikey", apiKey)
            .header("Authorization", "Bearer $apiKey")
            .header("Accept", "application/json")
            .build()

        return runCatching {
            okHttpClient.newCall(request).execute().use { response ->
                val bodyStr = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw RemoteApiException(
                        message = mapHttpError(response.code, bodyStr, config.tableName),
                        httpCode = response.code,
                        rawBody = bodyStr
                    )
                }
                val rows = listAdapter.fromJson(bodyStr).orEmpty()
                val parsed = rows.mapNotNull { parseRemoteRequestRow(it, config) }
                OtpFetchResult(
                    requests = parsed,
                    channel = "rest_anon",
                    usedDirectAnonRest = true,
                    droppedMalformedCount = rows.size - parsed.size
                )
            }
        }.recoverCatching { throw mapNetworkException(it) }
    }

    internal fun parseRemoteRequestRow(
        row: Map<String, Any?>,
        config: GatewayConfig
    ): RemoteOtpRequest? {
        val idVal = row["id"]?.let { normalizeId(it) } ?: return null
        val phoneVal = row[config.phoneColumn]?.toString()?.trim().orEmpty()
        val codeVal = row[config.codeColumn]?.toString()?.trim().orEmpty()
        val messageColumnCandidates = buildList {
            if (config.messageColumn.isNotBlank()) add(config.messageColumn)
            addAll(listOf("message_body", "message", "body", "sms_body", "text"))
        }.distinct()
        val msgVal = messageColumnCandidates.firstNotNullOfOrNull { key ->
            row[key]?.toString()
                ?.replace("\r\n", "\n")
                ?.replace("\r", "\n")
                ?.takeIf { it.isNotBlank() }
                ?.trim()
        }

        val rawType = listOf("request_type", "message_type", "type")
            .firstNotNullOfOrNull { row[it]?.toString()?.trim()?.takeIf { s -> s.isNotEmpty() } }
            ?: "OTP"

        val recipientName = listOf("recipient_name", "user_name", "beneficiary_name", "display_name")
            .firstNotNullOfOrNull { row[it]?.toString()?.trim()?.takeIf { s -> s.isNotEmpty() } }

        val rewardType = listOf("reward_type", "bonus_type")
            .firstNotNullOfOrNull { row[it]?.toString()?.trim()?.takeIf { s -> s.isNotEmpty() } }
        val rewardValue = listOf("reward_value", "bonus_value", "amount")
            .firstNotNullOfOrNull { row[it]?.let { v -> normalizeScalar(v) }?.takeIf { s -> s.isNotEmpty() } }
        val rewardReason = listOf("reward_reason", "reason")
            .firstNotNullOfOrNull { row[it]?.toString()?.trim()?.takeIf { s -> s.isNotEmpty() } }
        val rewardDetails = listOf("reward_details", "details", "description")
            .firstNotNullOfOrNull { row[it]?.toString()?.trim()?.takeIf { s -> s.isNotEmpty() } }

        val rawSourceApp = listOf("source_app", "origin", "app_source")
            .firstNotNullOfOrNull { row[it]?.toString()?.let(::normalizeSourceApp) }

        val hasExplicitAuthKey = row.containsKey("is_authorized") || row.containsKey("authorized")
        val explicitAuthFlag = row["is_authorized"] ?: row["authorized"]
        val rawAuthFlagStr = explicitAuthFlag?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            ?: if (hasExplicitAuthKey && explicitAuthFlag == null) "null" else null
        val authFlagOk = when {
            !hasExplicitAuthKey -> true
            explicitAuthFlag == null -> false
            explicitAuthFlag is Boolean -> explicitAuthFlag
            explicitAuthFlag is String -> {
                val lowered = normalizeSourceApp(explicitAuthFlag)?.lowercase(Locale.ROOT).orEmpty()
                when (lowered) {
                    "false", "0", "f", "no", "off", "" -> false
                    else -> true
                }
            }
            explicitAuthFlag is Number -> explicitAuthFlag.toInt() != 0
            else -> false
        }
        val sourceAllowed = rawSourceApp == null ||
            rawSourceApp.lowercase(Locale.ROOT) in ALLOWED_SOURCE_APPS

        val rawStatusVal = row[config.statusColumn]?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: "pending"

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
        val purpose = listOf("purpose", "event_type", "otp_type", "action_type", "flow_type", "category")
            .firstNotNullOfOrNull { row[it]?.toString()?.trim()?.takeIf { s -> s.isNotEmpty() } }
        val expiryMinutes = listOf("expiry_minutes", "expires_in_minutes", "otp_expiry_minutes", "ttl_minutes")
            .firstNotNullOfOrNull { row[it]?.let { v -> normalizeScalar(v) }?.takeIf { s -> s.isNotEmpty() } }

        return RemoteOtpRequest(
            remoteId = idVal,
            phoneRaw = phoneVal,
            otpCode = codeVal,
            customMessage = msgVal,
            requestType = rawType,
            recipientName = recipientName,
            rewardType = rewardType,
            rewardValue = rewardValue,
            rewardReason = rewardReason,
            rewardDetails = rewardDetails,
            sourceApp = rawSourceApp,
            authorized = authFlagOk && sourceAllowed,
            rawStatus = rawStatusVal,
            authFlagAllowed = authFlagOk,
            sourceAppAllowed = sourceAllowed,
            rawAuthFlag = rawAuthFlagStr,
            templateKey = templateKey,
            templateVersion = templateVersion,
            purpose = purpose,
            expiryMinutes = expiryMinutes
        )
    }

    private fun buildAuthDiagnosticSummary(rows: List<RemoteOtpRequest>): String {
        val blockedByFlag = rows.count { it.sourceAppAllowed && !it.authFlagAllowed }
        val blockedBySource = rows.count { !it.sourceAppAllowed }
        return buildList {
            if (blockedByFlag > 0) {
                add("تنبيه: $blockedByFlag طلب معلق قيمته is_authorized=false رغم أن المصدر معتمد")
            }
            if (blockedBySource > 0) {
                val names = rows.filter { !it.sourceAppAllowed }
                    .mapNotNull { it.sourceApp }
                    .distinct()
                    .take(3)
                    .joinToString("، ")
                add("تنبيه: $blockedBySource طلب معلق من مصدر غير معتمد ($names)")
            }
        }.joinToString(" | ").let { if (it.isNotEmpty()) "\n$it" else "" }
    }

    private fun buildServerAuthDiagnosticSummary(unauthorizedCount: Int, untrustedCount: Int): String {
        return buildList {
            if (unauthorizedCount > 0) {
                add("تنبيه: يوجد $unauthorizedCount طلب معلق محجوب لأن is_authorized=false أو null")
            }
            if (untrustedCount > 0) {
                add("تنبيه: يوجد $untrustedCount طلب معلق محجوب بسبب مصدر غير معتمد")
            }
        }.joinToString(" | ").let { if (it.isNotEmpty()) "\n$it" else "" }
    }

    suspend fun claimRequest(
        config: GatewayConfig,
        apiKey: String,
        remoteId: String,
        deviceId: String,
        gatewayToken: String = "",
        expectedPendingStatus: String = "pending"
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        val safePendingStatus = expectedPendingStatus.trim().ifBlank { "pending" }
        val cleanToken = gatewayToken.trim()
        if (config.useEdgeFunctionForSubscribers && cleanToken.isNotBlank() &&
            !SupabaseKeySecurity.isServiceRoleKey(apiKey) && !SupabaseKeySecurity.isServiceRoleKey(cleanToken)
        ) {
            val otpFnName = config.otpFunctionName.trim().ifBlank { GatewayConfig.DEFAULT_OTP_FUNCTION_NAME }
            val dedicatedClaim = callEdgeFunction(
                config = config,
                anonApiKey = apiKey,
                gatewayToken = cleanToken,
                fnName = otpFnName,
                payload = mapOf(
                    "action" to "claim_otp",
                    "tableName" to config.tableName,
                    "statusCol" to config.statusColumn,
                    "remoteId" to remoteId,
                    "gatewayId" to deviceId,
                    "expectedStatus" to safePendingStatus
                )
            ).map { json -> json["claimed"] as? Boolean ?: false }

            if (dedicatedClaim.isSuccess || !shouldFallbackFromEdgeToRest(dedicatedClaim.exceptionOrNull())) {
                return@withContext dedicatedClaim
            }

            val legacyFnName = config.edgeFunctionName.trim().ifBlank { GatewayConfig.DEFAULT_EDGE_FUNCTION_NAME }
            val edgeClaim = callEdgeFunction(
                config = config,
                anonApiKey = apiKey,
                gatewayToken = cleanToken,
                fnName = legacyFnName,
                payload = mapOf(
                    "action" to "claim_request",
                    "tableName" to config.tableName,
                    "statusCol" to config.statusColumn,
                    "remoteId" to remoteId,
                    "gatewayId" to deviceId,
                    "expectedStatus" to safePendingStatus
                )
            ).map { json -> json["claimed"] as? Boolean ?: false }

            if (edgeClaim.isSuccess || !shouldFallbackFromEdgeToRest(edgeClaim.exceptionOrNull())) {
                return@withContext edgeClaim
            }
        }

        val fullPayload = mapOf(
            config.statusColumn to "processing",
            "gateway_id" to deviceId
        )
        val firstAttempt = patchRow(
            config = config,
            apiKey = apiKey,
            remoteId = remoteId,
            onlyWhenPending = true,
            payload = fullPayload,
            expectedPendingStatus = safePendingStatus
        )
        if (firstAttempt.isSuccess) {
            return@withContext Result.success(firstAttempt.getOrDefault(false))
        }
        if (isMissingColumnError(firstAttempt.exceptionOrNull(), "gateway_id")) {
            return@withContext patchRow(
                config = config,
                apiKey = apiKey,
                remoteId = remoteId,
                onlyWhenPending = true,
                payload = mapOf(config.statusColumn to "processing"),
                expectedPendingStatus = safePendingStatus
            )
        }
        firstAttempt
    }

    suspend fun reportStatus(
        config: GatewayConfig,
        apiKey: String,
        remoteId: String,
        remoteStatus: String,
        errorMessage: String?,
        retryCount: Int,
        simLabel: String?,
        sentAtIso: String?,
        gatewayToken: String = "",
        attemptId: String? = null,
        isUncertain: Boolean = false,
        gatewayId: String? = null,
        templateKey: String? = null,
        templateVersion: Int? = null,
        providerMessageId: String? = null
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val cleanToken = gatewayToken.trim()
        val cleanGatewayId = gatewayId?.trim()?.takeIf { it.isNotEmpty() }
        val cleanTemplateKey = templateKey?.trim()?.takeIf { it.isNotEmpty() }
        val cleanProviderMsgId = providerMessageId?.trim()?.takeIf { it.isNotEmpty() }
        if (config.useEdgeFunctionForSubscribers && cleanToken.isNotBlank() &&
            !SupabaseKeySecurity.isServiceRoleKey(apiKey) && !SupabaseKeySecurity.isServiceRoleKey(cleanToken)
        ) {
            val otpFnName = config.otpFunctionName.trim().ifBlank { GatewayConfig.DEFAULT_OTP_FUNCTION_NAME }
            val dedicatedReport = callEdgeFunction(
                config = config,
                anonApiKey = apiKey,
                gatewayToken = cleanToken,
                fnName = otpFnName,
                payload = buildMap {
                    put("action", "report_otp_status")
                    put("tableName", config.tableName)
                    put("statusCol", config.statusColumn)
                    put("remoteId", remoteId)
                    put("remoteStatus", remoteStatus)
                    put("retryCount", retryCount)
                    put("errorMessage", errorMessage)
                    if (sentAtIso != null) put("sentAtIso", sentAtIso)
                    if (simLabel != null) put("simLabel", simLabel)
                    if (cleanGatewayId != null) put("gatewayId", cleanGatewayId)
                    if (!attemptId.isNullOrBlank()) put("attemptId", attemptId)
                    if (isUncertain) put("isUncertain", true)
                    if (cleanTemplateKey != null) put("templateKey", cleanTemplateKey)
                    if (templateVersion != null) put("templateVersion", templateVersion)
                    if (cleanProviderMsgId != null) put("providerMessageId", cleanProviderMsgId)
                }
            )
            if (dedicatedReport.isSuccess) {
                val updated = dedicatedReport.getOrThrow()["updated"] as? Boolean ?: true
                return@withContext if (updated) {
                    Result.success(Unit)
                } else {
                    Result.failure(
                        IllegalStateException(
                            "لم يتم تحديث حالة الطلب ($remoteId) إلى «$remoteStatus» في «${config.tableName}» عبر «$otpFnName» (0 صفوف متأثرة). تحقق من وجود الصف أو أنه لم يُرسل مسبقاً."
                        )
                    )
                }
            }
            if (!shouldFallbackFromEdgeToRest(dedicatedReport.exceptionOrNull())) {
                return@withContext Result.failure(dedicatedReport.exceptionOrNull()!!)
            }

            val legacyFnName = config.edgeFunctionName.trim().ifBlank { GatewayConfig.DEFAULT_EDGE_FUNCTION_NAME }
            val edgeReport = callEdgeFunction(
                config = config,
                anonApiKey = apiKey,
                gatewayToken = cleanToken,
                fnName = legacyFnName,
                payload = buildMap {
                    put("action", "report_status")
                    put("tableName", config.tableName)
                    put("statusCol", config.statusColumn)
                    put("remoteId", remoteId)
                    put("remoteStatus", remoteStatus)
                    put("retryCount", retryCount)
                    put("errorMessage", errorMessage)
                    if (sentAtIso != null) put("sentAtIso", sentAtIso)
                    if (simLabel != null) put("simLabel", simLabel)
                }
            )
            if (edgeReport.isSuccess) {
                val updated = edgeReport.getOrThrow()["updated"] as? Boolean ?: true
                return@withContext if (updated) {
                    Result.success(Unit)
                } else {
                    Result.failure(
                        IllegalStateException(
                            "لم يتم تحديث حالة الطلب ($remoteId) إلى «$remoteStatus» في «${config.tableName}» (0 صفوف متأثرة). تحقق من وجود الصف."
                        )
                    )
                }
            }
            if (!shouldFallbackFromEdgeToRest(edgeReport.exceptionOrNull())) {
                return@withContext Result.failure(edgeReport.exceptionOrNull()!!)
            }
        }

        val fullPayload = buildMap<String, Any?> {
            put(config.statusColumn, remoteStatus)
            put("retry_count", retryCount)
            put("error_message", errorMessage)
            if (sentAtIso != null) put("sent_at", sentAtIso)
            if (simLabel != null) put("sim_info", simLabel)
            if (cleanGatewayId != null) put("gateway_id", cleanGatewayId)
            if (!attemptId.isNullOrBlank()) put("attempt_id", attemptId)
            if (isUncertain) put("is_uncertain", true)
            if (cleanTemplateKey != null) put("template_key", cleanTemplateKey)
            if (templateVersion != null) put("template_version", templateVersion)
            if (cleanProviderMsgId != null) put("provider_message_id", cleanProviderMsgId)
        }
        val firstAttempt = patchRow(
            config = config,
            apiKey = apiKey,
            remoteId = remoteId,
            onlyWhenPending = false,
            payload = fullPayload
        )
        if (firstAttempt.isSuccess) {
            return@withContext if (firstAttempt.getOrDefault(false)) {
                Result.success(Unit)
            } else {
                Result.failure(
                    IllegalStateException(
                        "لم يتم تحديث حالة الطلب ($remoteId) في «${config.tableName}» (أعاد الخادم 0 صفوف): تحقق من صلاحيات التحديث أو مطابقة المعرّف."
                    )
                )
            }
        }
        val firstErrRaw = (firstAttempt.exceptionOrNull() as? RemoteApiException)?.rawBody
            ?: firstAttempt.exceptionOrNull()?.message.orEmpty()
        val hasMissingColCode = firstErrRaw.contains("PGRST204", ignoreCase = true) ||
            firstErrRaw.contains("42703", ignoreCase = true) ||
            firstErrRaw.contains("does not exist", ignoreCase = true)
        val optionalCols = listOf(
            "provider_message_id", "template_version", "template_key",
            "attempt_id", "is_uncertain", "gateway_id", "sim_info",
            "retry_count", "error_message", "sent_at"
        )
        val offendingCols = optionalCols.filter { firstErrRaw.contains(it, ignoreCase = true) }.toSet()
        if (!hasMissingColCode && offendingCols.isEmpty()) {
            return@withContext Result.failure(firstAttempt.exceptionOrNull()!!)
        }
        val reducedPayload = if (offendingCols.isNotEmpty()) {
            fullPayload.filterKeys { it !in offendingCols }
        } else {
            // Unknown missing optional column: preserve core status + sent_at + error_message first
            fullPayload.filterKeys { it == config.statusColumn || it == "sent_at" || it == "error_message" || it == "retry_count" }
        }
        if (reducedPayload.size > 1) {
            val reducedAttempt = patchRow(
                config = config,
                apiKey = apiKey,
                remoteId = remoteId,
                onlyWhenPending = false,
                payload = reducedPayload
            )
            if (reducedAttempt.isSuccess) {
                return@withContext if (reducedAttempt.getOrDefault(false)) {
                    Result.success(Unit)
                } else {
                    Result.failure(
                        IllegalStateException(
                            "لم يتم تحديث حالة الطلب ($remoteId) في «${config.tableName}» (أعاد Supabase 0 صفوف): تحقق من صلاحية UPDATE في سياسة RLS أو مطابقة المعرّف."
                        )
                    )
                }
            }
        }
        val minimalAttempt = patchRow(
            config = config,
            apiKey = apiKey,
            remoteId = remoteId,
            onlyWhenPending = false,
            payload = mapOf(config.statusColumn to remoteStatus)
        )
        if (minimalAttempt.isFailure) {
            return@withContext Result.failure(minimalAttempt.exceptionOrNull()!!)
        }
        if (minimalAttempt.getOrDefault(false)) {
            Result.success(Unit)
        } else {
            Result.failure(
                IllegalStateException(
                    "لم يتم تحديث حالة الطلب ($remoteId) في «${config.tableName}» (أعاد Supabase 0 صفوف): تحقق من صلاحية UPDATE في سياسة RLS."
                )
            )
        }
    }

    private fun shouldFallbackFromEdgeToRest(error: Throwable?): Boolean {
        if (error is RemoteApiException) {
            return error.httpCode == 404 ||
                error.errorCode.equals("UNKNOWN_ACTION", ignoreCase = true) ||
                error.rawBody.contains("UNKNOWN_ACTION", ignoreCase = true) ||
                error.rawBody.contains("Unsupported action", ignoreCase = true)
        }
        val msg = error?.message.orEmpty()
        return msg.contains("(404)") ||
            msg.contains("غير منشورة بعد", ignoreCase = true) ||
            msg.contains("UNKNOWN_ACTION", ignoreCase = true) ||
            msg.contains("Unsupported action", ignoreCase = true)
    }

    private fun isMissingColumnError(error: Throwable?, columnName: String): Boolean {
        val raw = (error as? RemoteApiException)?.rawBody ?: error?.message.orEmpty()
        return raw.contains(columnName, ignoreCase = true) ||
            raw.contains("PGRST204", ignoreCase = true) ||
            raw.contains("42703", ignoreCase = true)
    }

    /**
     * Calls `public.otp_gateway_health()` RPC (and falls back to `otp-sms-gateway` `action: "health"`
     * when the RPC is not exposed to anon and a gateway token is configured).
     */
    suspend fun fetchGatewayHealth(
        config: GatewayConfig,
        apiKey: String,
        gatewayToken: String = "",
        checkedAtMillis: Long = System.currentTimeMillis()
    ): GatewayHealthState = withContext(Dispatchers.IO) {
        val baseUrl = config.supabaseUrl.trim().trimEnd('/').toHttpUrlOrNull()
        if (baseUrl == null || apiKey.isBlank() || SupabaseKeySecurity.isServiceRoleKey(apiKey)) {
            return@withContext GatewayHealthState(
                checkedAtMillis = checkedAtMillis,
                isAvailable = false,
                errorArabic = "إعدادات الاتصال غير مكتملة"
            )
        }

        val rpcUrl = baseUrl.newBuilder()
            .addPathSegment("rest")
            .addPathSegment("v1")
            .addPathSegment("rpc")
            .addPathSegment("otp_gateway_health")
            .build()

        val rpcReq = Request.Builder()
            .url(rpcUrl)
            .post("{}".toRequestBody("application/json; charset=utf-8".toMediaType()))
            .header("apikey", apiKey)
            .header("Authorization", "Bearer $apiKey")
            .header("Accept", "application/json")
            .header("Content-Type", "application/json")
            .build()

        val rpcResult = runCatching {
            okHttpClient.newCall(rpcReq).execute().use { response ->
                val respStr = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw RemoteApiException(
                        message = mapHttpError(response.code, respStr, "otp_gateway_health"),
                        httpCode = response.code,
                        rawBody = respStr
                    )
                }
                parseGatewayHealthJson(respStr, checkedAtMillis)
            }
        }
        if (rpcResult.isSuccess) {
            return@withContext rpcResult.getOrThrow()
        }

        val cleanToken = gatewayToken.trim()
        if (cleanToken.isNotBlank() && !SupabaseKeySecurity.isServiceRoleKey(cleanToken)) {
            val otpFnName = config.otpFunctionName.trim().ifBlank { GatewayConfig.DEFAULT_OTP_FUNCTION_NAME }
            val edgeHealth = callEdgeFunction(
                config = config,
                anonApiKey = apiKey,
                gatewayToken = cleanToken,
                fnName = otpFnName,
                payload = mapOf(
                    "action" to "health",
                    "tableName" to config.tableName,
                    "statusCol" to config.statusColumn
                )
            )
            if (edgeHealth.isSuccess) {
                val json = edgeHealth.getOrThrow()
                return@withContext GatewayHealthState(
                    pendingCount = parseCountField(json["pending"] ?: json["pendingAuthorizedCount"]),
                    processingCount = parseCountField(json["processing"] ?: json["processingCount"]),
                    stuckProcessingCount = parseCountField(json["stuck_processing"] ?: json["stuckProcessingCount"]),
                    checkedAtMillis = checkedAtMillis,
                    isAvailable = true
                )
            }
        }

        GatewayHealthState(
            checkedAtMillis = checkedAtMillis,
            isAvailable = false,
            errorArabic = "تعذر تحديث حالة طابور الخادم حالياً"
        )
    }

    internal fun parseGatewayHealthJson(rawJson: String, checkedAtMillis: Long): GatewayHealthState {
        val trimmed = rawJson.trim()
        val obj: Map<String, Any?> = when {
            trimmed.startsWith("[") -> {
                listAdapter.fromJson(trimmed)?.firstOrNull().orEmpty()
            }
            trimmed.startsWith("{") -> {
                mapAdapter.fromJson(trimmed).orEmpty()
            }
            else -> emptyMap()
        }
        return GatewayHealthState(
            pendingCount = parseCountField(obj["pending"] ?: obj["pending_count"] ?: obj["pendingAuthorizedCount"]),
            processingCount = parseCountField(obj["processing"] ?: obj["processing_count"] ?: obj["processingCount"]),
            stuckProcessingCount = parseCountField(
                obj["stuck_processing"] ?: obj["stuck_processing_count"] ?: obj["stuckProcessingCount"]
            ),
            checkedAtMillis = checkedAtMillis,
            isAvailable = obj.isNotEmpty()
        )
    }

    private fun parseCountField(raw: Any?): Int = when (raw) {
        is Number -> raw.toInt().coerceAtLeast(0)
        is String -> raw.trim().toIntOrNull()?.coerceAtLeast(0) ?: 0
        else -> 0
    }

    private fun patchRow(
        config: GatewayConfig,
        apiKey: String,
        remoteId: String,
        onlyWhenPending: Boolean,
        payload: Map<String, Any?>,
        expectedPendingStatus: String = "pending"
    ): Result<Boolean> {
        val baseUrl = config.supabaseUrl.trim().trimEnd('/').toHttpUrlOrNull()
            ?: return Result.failure(IllegalArgumentException("رابط Supabase غير صالح"))

        val urlBuilder = baseUrl.newBuilder()
            .addPathSegment("rest")
            .addPathSegment("v1")
            .addPathSegment(config.tableName)
            .addQueryParameter("id", "eq.$remoteId")

        if (onlyWhenPending) {
            urlBuilder.addQueryParameter(config.statusColumn, "eq.$expectedPendingStatus")
        }

        val json = mapAdapter.toJson(payload)
        val body = json.toRequestBody("application/json; charset=utf-8".toMediaType())

        val request = Request.Builder()
            .url(urlBuilder.build())
            .patch(body)
            .header("apikey", apiKey)
            .header("Authorization", "Bearer $apiKey")
            .header("Content-Type", "application/json")
            .header("Prefer", "return=representation")
            .build()

        return runCatching {
            okHttpClient.newCall(request).execute().use { response ->
                val respStr = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw RemoteApiException(
                        message = mapHttpError(response.code, respStr, config.tableName),
                        httpCode = response.code,
                        rawBody = respStr
                    )
                }
                val rows = listAdapter.fromJson(respStr).orEmpty()
                rows.isNotEmpty()
            }
        }.recoverCatching { throw mapNetworkException(it) }
    }

    /**
     * Fetches authorized subscriber data from `profiles`, `subscriptions`, and `subscription_plans`.
     * By default (`config.useEdgeFunctionForSubscribers == true`), calls the secure server-side
     * Supabase Edge Function (`/functions/v1/<edgeFunctionName>`) authenticated with `x-gateway-token`,
     * so `anon` is NEVER granted access to `profiles` and `service_role` is NEVER embedded in Android.
     */
    suspend fun fetchSubscribers(
        config: GatewayConfig,
        apiKey: String,
        gatewayToken: String = "",
        pageSize: Int = 1000,
        nowMillis: Long = System.currentTimeMillis()
    ): Result<SubscriberFetchResult> = withContext(Dispatchers.IO) {
        validateSubscribersConfig(config)?.let {
            return@withContext Result.failure(IllegalArgumentException(it))
        }
        if (apiKey.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("يرجى إدخال مفتاح Supabase anon العام أولاً"))
        }
        if (SupabaseKeySecurity.isServiceRoleKey(apiKey)) {
            return@withContext Result.failure(IllegalArgumentException(SupabaseKeySecurity.SERVICE_ROLE_FORBIDDEN_MESSAGE))
        }

        if (config.useEdgeFunctionForSubscribers) {
            return@withContext fetchSubscribersViaEdgeFunction(
                config = config,
                anonApiKey = apiKey,
                gatewayToken = gatewayToken,
                nowMillis = nowMillis
            )
        }

        val profilesRes = fetchAllRowsReadOnly(config, apiKey, config.profilesTableName, pageSize)
        if (profilesRes.isFailure) {
            return@withContext Result.failure(profilesRes.exceptionOrNull()!!)
        }
        val profiles = profilesRes.getOrThrow()

        val subsRes = fetchAllRowsReadOnly(config, apiKey, config.subscriptionsTableName, pageSize)
        if (subsRes.isFailure) {
            return@withContext Result.failure(subsRes.exceptionOrNull()!!)
        }
        val subscriptions = subsRes.getOrThrow()

        val plansRes = fetchAllRowsReadOnly(config, apiKey, config.plansTableName, pageSize)
        if (plansRes.isFailure) {
            return@withContext Result.failure(plansRes.exceptionOrNull()!!)
        }
        val plans = plansRes.getOrThrow()

        // Optional cross-device coordination tables (read-only check; never blocks core subscriber fetch)
        val optOutsRes = fetchOptionalRemoteOptOuts(config, apiKey)
        val dispatchTableExists = checkOptionalTableExists(config, apiKey, DISPATCHES_TABLE)
        val coordinatorReady = optOutsRes.first && dispatchTableExists

        val merged = SubscriptionDateParser.mergeTables(
            profiles = profiles,
            subscriptions = subscriptions,
            plans = plans,
            remoteOptOutPhones = optOutsRes.second,
            nameCol = config.subNameColumn,
            phoneCol = config.subPhoneColumn,
            planNameCol = config.subPlanColumn,
            startCol = config.subStartDateColumn,
            endCol = config.subEndDateColumn,
            statusCol = config.subStatusColumn,
            optOutCol = config.subOptOutColumn,
            nowMillis = nowMillis
        )

        Result.success(
            SubscriberFetchResult(
                subscribers = merged,
                profilesCount = profiles.size,
                subscriptionsCount = subscriptions.size,
                plansCount = plans.size,
                remoteOptOuts = optOutsRes.second,
                crossDeviceCoordinatorReady = coordinatorReady
            )
        )
    }

    private fun fetchSubscribersViaEdgeFunction(
        config: GatewayConfig,
        anonApiKey: String,
        gatewayToken: String,
        nowMillis: Long
    ): Result<SubscriberFetchResult> {
        val cleanToken = gatewayToken.trim()
        if (cleanToken.isBlank()) {
            return Result.failure(
                IllegalArgumentException(
                    "يرجى إدخال رمز بوابة المشتركين (SMS_GATEWAY_TOKEN) في قسم ربط المشتركين بالإعدادات. " +
                        "لا يُسمح بقراءة جدول profiles مباشرة باستخدام مفتاح anon."
                )
            )
        }
        if (SupabaseKeySecurity.isServiceRoleKey(cleanToken)) {
            return Result.failure(IllegalArgumentException(SupabaseKeySecurity.SERVICE_ROLE_FORBIDDEN_MESSAGE))
        }

        val fnName = config.edgeFunctionName.trim().ifBlank { GatewayConfig.DEFAULT_EDGE_FUNCTION_NAME }
        val payload = mapOf(
            "action" to "list",
            "profilesTable" to config.profilesTableName,
            "subscriptionsTable" to config.subscriptionsTableName,
            "plansTable" to config.plansTableName,
            "nameCol" to config.subNameColumn,
            "phoneCol" to config.subPhoneColumn,
            "optOutCol" to config.subOptOutColumn
        )

        return callEdgeFunction(config, anonApiKey, cleanToken, fnName, payload).mapCatching { json ->
            @Suppress("UNCHECKED_CAST")
            val profiles = (json["profiles"] as? List<*>)
                ?.mapNotNull { it as? Map<String, Any?> }
                .orEmpty()
            @Suppress("UNCHECKED_CAST")
            val subscriptions = (json["subscriptions"] as? List<*>)
                ?.mapNotNull { it as? Map<String, Any?> }
                .orEmpty()
            @Suppress("UNCHECKED_CAST")
            val plans = (json["plans"] as? List<*>)
                ?.mapNotNull { it as? Map<String, Any?> }
                .orEmpty()
            val remoteOptOuts = (json["remoteOptOuts"] as? List<*>)
                ?.mapNotNull { it?.toString()?.trim()?.takeIf { s -> s.isNotEmpty() } }
                ?.toSet()
                .orEmpty()
            val coordinatorReady = json["crossDeviceCoordinatorReady"] as? Boolean ?: false

            val merged = SubscriptionDateParser.mergeTables(
                profiles = profiles,
                subscriptions = subscriptions,
                plans = plans,
                remoteOptOutPhones = remoteOptOuts,
                nameCol = config.subNameColumn,
                phoneCol = config.subPhoneColumn,
                planNameCol = config.subPlanColumn,
                startCol = config.subStartDateColumn,
                endCol = config.subEndDateColumn,
                statusCol = config.subStatusColumn,
                optOutCol = config.subOptOutColumn,
                nowMillis = nowMillis
            )

            SubscriberFetchResult(
                subscribers = merged,
                profilesCount = profiles.size,
                subscriptionsCount = subscriptions.size,
                plansCount = plans.size,
                remoteOptOuts = remoteOptOuts,
                crossDeviceCoordinatorReady = coordinatorReady
            )
        }
    }

    private fun callEdgeFunction(
        config: GatewayConfig,
        anonApiKey: String,
        gatewayToken: String,
        fnName: String,
        payload: Map<String, Any?>
    ): Result<Map<String, Any?>> {
        val baseUrl = config.supabaseUrl.trim().trimEnd('/').toHttpUrlOrNull()
            ?: return Result.failure(IllegalArgumentException("رابط Supabase غير صالح"))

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
            .header("x-gateway-token", gatewayToken)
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
                        message = mapEdgeFunctionError(response.code, respStr, fnName),
                        httpCode = response.code,
                        errorCode = errCode,
                        rawBody = respStr
                    )
                }
                mapAdapter.fromJson(respStr) ?: emptyMap()
            }
        }.recoverCatching { throw mapNetworkException(it) }
    }

    private fun fetchAllRowsReadOnly(
        config: GatewayConfig,
        apiKey: String,
        tableName: String,
        pageSize: Int = 1000,
        maxPages: Int = 10
    ): Result<List<Map<String, Any?>>> {
        val baseUrl = config.supabaseUrl.trim().trimEnd('/').toHttpUrlOrNull()
            ?: return Result.failure(IllegalArgumentException("رابط Supabase غير صالح"))

        val safePageSize = pageSize.coerceIn(1, 1000)
        val collected = mutableListOf<Map<String, Any?>>()

        return runCatching {
            for (page in 0 until maxPages) {
                val offset = page * safePageSize
                val url = baseUrl.newBuilder()
                    .addPathSegment("rest")
                    .addPathSegment("v1")
                    .addPathSegment(tableName)
                    .addQueryParameter("select", "*")
                    .addQueryParameter("limit", safePageSize.toString())
                    .addQueryParameter("offset", offset.toString())
                    .build()

                val request = Request.Builder()
                    .url(url)
                    .get()
                    .header("apikey", apiKey)
                    .header("Authorization", "Bearer $apiKey")
                    .header("Accept", "application/json")
                    .build()

                okHttpClient.newCall(request).execute().use { response ->
                    val bodyStr = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        throw RemoteApiException(
                            message = mapHttpError(response.code, bodyStr, tableName),
                            httpCode = response.code,
                            rawBody = bodyStr
                        )
                    }
                    val pageRows = listAdapter.fromJson(bodyStr).orEmpty()
                    collected.addAll(pageRows)
                    if (pageRows.size < safePageSize) {
                        return@runCatching collected
                    }
                }
            }
            collected
        }.recoverCatching { throw mapNetworkException(it) }
    }

    /**
     * Reads optional dedicated `sms_opt_outs` table so opt-outs are honored across multiple devices.
     * Returns Pair(tableExists, setOfNormalizedPhones).
     */
    suspend fun fetchRemoteOptOuts(
        config: GatewayConfig,
        apiKey: String,
        gatewayToken: String = ""
    ): Pair<Boolean, Set<String>> = withContext(Dispatchers.IO) {
        if (config.supabaseUrl.isBlank() || apiKey.isBlank() || SupabaseKeySecurity.isServiceRoleKey(apiKey)) {
            return@withContext false to emptySet()
        }
        if (config.useEdgeFunctionForSubscribers) {
            val cleanToken = gatewayToken.trim()
            if (cleanToken.isBlank() || SupabaseKeySecurity.isServiceRoleKey(cleanToken)) {
                return@withContext false to emptySet()
            }
            val fnName = config.edgeFunctionName.trim().ifBlank { GatewayConfig.DEFAULT_EDGE_FUNCTION_NAME }
            val res = callEdgeFunction(
                config = config,
                anonApiKey = apiKey,
                gatewayToken = cleanToken,
                fnName = fnName,
                payload = mapOf(
                    "action" to "list",
                    "profilesTable" to config.profilesTableName,
                    "subscriptionsTable" to config.subscriptionsTableName,
                    "plansTable" to config.plansTableName
                )
            )
            val json = res.getOrNull() ?: return@withContext false to emptySet()
            val phones = (json["remoteOptOuts"] as? List<*>)
                ?.mapNotNull { it?.toString()?.trim()?.takeIf { s -> s.isNotEmpty() } }
                ?.toSet()
                .orEmpty()
            val ready = json["crossDeviceCoordinatorReady"] as? Boolean ?: phones.isNotEmpty()
            return@withContext ready to phones
        }
        fetchOptionalRemoteOptOuts(config, apiKey)
    }

    private fun fetchOptionalRemoteOptOuts(
        config: GatewayConfig,
        apiKey: String
    ): Pair<Boolean, Set<String>> {
        val baseUrl = config.supabaseUrl.trim().trimEnd('/').toHttpUrlOrNull()
            ?: return false to emptySet()

        val url = baseUrl.newBuilder()
            .addPathSegment("rest")
            .addPathSegment("v1")
            .addPathSegment(OPT_OUTS_TABLE)
            .addQueryParameter("select", "phone_normalized")
            .addQueryParameter("limit", "1000")
            .build()

        val request = Request.Builder()
            .url(url)
            .get()
            .header("apikey", apiKey)
            .header("Authorization", "Bearer $apiKey")
            .header("Accept", "application/json")
            .build()

        return runCatching {
            okHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@use false to emptySet<String>()
                }
                val rows = listAdapter.fromJson(response.body?.string().orEmpty()).orEmpty()
                val phones = rows.mapNotNull { row ->
                    row["phone_normalized"]?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                }.toSet()
                true to phones
            }
        }.getOrDefault(false to emptySet())
    }

    private fun checkOptionalTableExists(
        config: GatewayConfig,
        apiKey: String,
        tableName: String
    ): Boolean {
        val baseUrl = config.supabaseUrl.trim().trimEnd('/').toHttpUrlOrNull() ?: return false
        val url = baseUrl.newBuilder()
            .addPathSegment("rest")
            .addPathSegment("v1")
            .addPathSegment(tableName)
            .addQueryParameter("select", "dispatch_key")
            .addQueryParameter("limit", "1")
            .build()

        val request = Request.Builder()
            .url(url)
            .get()
            .header("apikey", apiKey)
            .header("Authorization", "Bearer $apiKey")
            .header("Accept", "application/json")
            .build()

        return runCatching {
            okHttpClient.newCall(request).execute().use { it.isSuccessful }
        }.getOrDefault(false)
    }

    /**
     * Syncs marketing opt-out state to the dedicated `sms_opt_outs` table (never touches `profiles`).
     * Returns `Result.success(true)` when persisted remotely, `Result.success(false)` if table is not created (404).
     */
    suspend fun syncRemoteOptOut(
        config: GatewayConfig,
        apiKey: String,
        phoneNormalized: String,
        subscriberName: String,
        reason: String?,
        optedOut: Boolean,
        gatewayToken: String = ""
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        validateBaseUrlOnly(config.supabaseUrl)?.let {
            return@withContext Result.failure(IllegalArgumentException(it))
        }
        if (apiKey.isBlank() || SupabaseKeySecurity.isServiceRoleKey(apiKey)) {
            return@withContext Result.success(false)
        }
        if (config.useEdgeFunctionForSubscribers) {
            val cleanToken = gatewayToken.trim()
            if (cleanToken.isBlank() || SupabaseKeySecurity.isServiceRoleKey(cleanToken)) {
                return@withContext Result.success(false)
            }
            val fnName = config.edgeFunctionName.trim().ifBlank { GatewayConfig.DEFAULT_EDGE_FUNCTION_NAME }
            val payload = mapOf(
                "action" to "sync_opt_out",
                "phoneNormalized" to phoneNormalized,
                "subscriberName" to subscriberName,
                "reason" to (reason ?: "طلب المشترك عدم استقبال الرسائل التسويقية"),
                "optedOut" to optedOut
            )
            return@withContext callEdgeFunction(config, apiKey, cleanToken, fnName, payload)
                .map { json -> json["synced"] as? Boolean ?: false }
        }
        val baseUrl = config.supabaseUrl.trim().trimEnd('/').toHttpUrlOrNull()
            ?: return@withContext Result.failure(IllegalArgumentException("رابط Supabase غير صالح"))

        runCatching {
            if (optedOut) {
                val url = baseUrl.newBuilder()
                    .addPathSegment("rest")
                    .addPathSegment("v1")
                    .addPathSegment(OPT_OUTS_TABLE)
                    .addQueryParameter("on_conflict", "phone_normalized")
                    .build()

                val payload = mapOf(
                    "phone_normalized" to phoneNormalized,
                    "subscriber_name" to subscriberName,
                    "reason" to (reason ?: "طلب المشترك عدم استقبال الرسائل التسويقية")
                )
                val body = mapAdapter.toJson(payload)
                    .toRequestBody("application/json; charset=utf-8".toMediaType())

                val req = Request.Builder()
                    .url(url)
                    .post(body)
                    .header("apikey", apiKey)
                    .header("Authorization", "Bearer $apiKey")
                    .header("Content-Type", "application/json")
                    .header("Prefer", "resolution=merge-duplicates,return=minimal")
                    .build()

                okHttpClient.newCall(req).execute().use { response ->
                    if (response.code == 404) return@runCatching false
                    if (!response.isSuccessful) {
                        throw IllegalStateException(
                            mapHttpError(response.code, response.body?.string().orEmpty(), OPT_OUTS_TABLE)
                        )
                    }
                    true
                }
            } else {
                val url = baseUrl.newBuilder()
                    .addPathSegment("rest")
                    .addPathSegment("v1")
                    .addPathSegment(OPT_OUTS_TABLE)
                    .addQueryParameter("phone_normalized", "eq.$phoneNormalized")
                    .build()

                val req = Request.Builder()
                    .url(url)
                    .delete()
                    .header("apikey", apiKey)
                    .header("Authorization", "Bearer $apiKey")
                    .build()

                okHttpClient.newCall(req).execute().use { response ->
                    if (response.code == 404) return@runCatching false
                    if (!response.isSuccessful) {
                        throw IllegalStateException(
                            mapHttpError(response.code, response.body?.string().orEmpty(), OPT_OUTS_TABLE)
                        )
                    }
                    true
                }
            }
        }.recoverCatching { throw mapNetworkException(it) }
    }

    /**
     * Atomically claims `(campaign_id, phone_normalized)` across multiple devices via
     * dedicated `sms_campaign_dispatches` table with `ignore-duplicates`.
     * Only the device receiving the inserted row back may invoke `SmsManager`.
     */
    suspend fun claimCampaignDispatchRemotely(
        config: GatewayConfig,
        apiKey: String,
        dispatchKey: String,
        campaignId: String,
        phoneNormalized: String,
        subscriberId: String,
        gatewayId: String,
        gatewayToken: String = ""
    ): RemoteDispatchClaimResult = withContext(Dispatchers.IO) {
        if (config.supabaseUrl.isBlank() || apiKey.isBlank() || SupabaseKeySecurity.isServiceRoleKey(apiKey)) {
            return@withContext RemoteDispatchClaimResult.TableNotConfigured
        }
        if (config.useEdgeFunctionForSubscribers) {
            val cleanToken = gatewayToken.trim()
            if (cleanToken.isBlank() || SupabaseKeySecurity.isServiceRoleKey(cleanToken)) {
                return@withContext RemoteDispatchClaimResult.TableNotConfigured
            }
            val fnName = config.edgeFunctionName.trim().ifBlank { GatewayConfig.DEFAULT_EDGE_FUNCTION_NAME }
            val res = callEdgeFunction(
                config = config,
                anonApiKey = apiKey,
                gatewayToken = cleanToken,
                fnName = fnName,
                payload = mapOf(
                    "action" to "claim_dispatch",
                    "dispatchKey" to dispatchKey,
                    "campaignId" to campaignId,
                    "phoneNormalized" to phoneNormalized,
                    "subscriberId" to subscriberId,
                    "gatewayId" to gatewayId
                )
            )
            if (res.isFailure) {
                return@withContext RemoteDispatchClaimResult.Error(
                    res.exceptionOrNull()?.message ?: "تعذر التحقق من منع التكرار عبر الخادم"
                )
            }
            return@withContext when (res.getOrThrow()["result"]?.toString()) {
                "claimed" -> RemoteDispatchClaimResult.Claimed
                "already_claimed" -> RemoteDispatchClaimResult.AlreadyClaimed
                else -> RemoteDispatchClaimResult.TableNotConfigured
            }
        }
        val baseUrl = config.supabaseUrl.trim().trimEnd('/').toHttpUrlOrNull()
            ?: return@withContext RemoteDispatchClaimResult.Error("رابط Supabase غير صالح")

        val url = baseUrl.newBuilder()
            .addPathSegment("rest")
            .addPathSegment("v1")
            .addPathSegment(DISPATCHES_TABLE)
            .addQueryParameter("on_conflict", "dispatch_key")
            .build()

        val payload = mapOf(
            "dispatch_key" to dispatchKey,
            "campaign_id" to campaignId,
            "phone_normalized" to phoneNormalized,
            "subscriber_id" to subscriberId,
            "gateway_id" to gatewayId,
            "status" to "claimed"
        )
        val body = mapAdapter.toJson(payload)
            .toRequestBody("application/json; charset=utf-8".toMediaType())

        val req = Request.Builder()
            .url(url)
            .post(body)
            .header("apikey", apiKey)
            .header("Authorization", "Bearer $apiKey")
            .header("Content-Type", "application/json")
            .header("Prefer", "resolution=ignore-duplicates,return=representation")
            .build()

        try {
            okHttpClient.newCall(req).execute().use { response ->
                val respStr = response.body?.string().orEmpty()
                if (response.code == 404) {
                    return@withContext RemoteDispatchClaimResult.TableNotConfigured
                }
                if (!response.isSuccessful) {
                    return@withContext RemoteDispatchClaimResult.Error(
                        mapHttpError(response.code, respStr, DISPATCHES_TABLE)
                    )
                }
                val insertedRows = listAdapter.fromJson(respStr).orEmpty()
                if (insertedRows.isNotEmpty()) {
                    RemoteDispatchClaimResult.Claimed
                } else {
                    RemoteDispatchClaimResult.AlreadyClaimed
                }
            }
        } catch (e: Exception) {
            RemoteDispatchClaimResult.Error(mapNetworkException(e).message ?: "خطأ اتصال غير متوقع")
        }
    }

    suspend fun updateCampaignDispatchStatusRemotely(
        config: GatewayConfig,
        apiKey: String,
        dispatchKey: String,
        status: String,
        errorMessage: String?,
        gatewayToken: String = ""
    ) = withContext(Dispatchers.IO) {
        if (config.supabaseUrl.isBlank() || apiKey.isBlank() || SupabaseKeySecurity.isServiceRoleKey(apiKey)) {
            return@withContext
        }
        if (config.useEdgeFunctionForSubscribers) {
            val cleanToken = gatewayToken.trim()
            if (cleanToken.isBlank() || SupabaseKeySecurity.isServiceRoleKey(cleanToken)) {
                return@withContext
            }
            val fnName = config.edgeFunctionName.trim().ifBlank { GatewayConfig.DEFAULT_EDGE_FUNCTION_NAME }
            callEdgeFunction(
                config = config,
                anonApiKey = apiKey,
                gatewayToken = cleanToken,
                fnName = fnName,
                payload = buildMap {
                    put("action", "update_dispatch_status")
                    put("dispatchKey", dispatchKey)
                    put("status", status)
                    if (errorMessage != null) put("errorMessage", errorMessage.take(200))
                }
            )
            return@withContext
        }
        val baseUrl = config.supabaseUrl.trim().trimEnd('/').toHttpUrlOrNull() ?: return@withContext

        val url = baseUrl.newBuilder()
            .addPathSegment("rest")
            .addPathSegment("v1")
            .addPathSegment(DISPATCHES_TABLE)
            .addQueryParameter("dispatch_key", "eq.$dispatchKey")
            .build()

        val payload = buildMap<String, Any?> {
            put("status", status)
            if (errorMessage != null) put("error_message", errorMessage.take(200))
        }
        val body = mapAdapter.toJson(payload)
            .toRequestBody("application/json; charset=utf-8".toMediaType())

        val req = Request.Builder()
            .url(url)
            .patch(body)
            .header("apikey", apiKey)
            .header("Authorization", "Bearer $apiKey")
            .header("Content-Type", "application/json")
            .build()

        runCatching {
            okHttpClient.newCall(req).execute().use { /* best-effort status update */ }
        }
    }

    private fun normalizeId(value: Any): String = normalizeScalar(value)

    private fun normalizeScalar(value: Any): String {
        return when (value) {
            is Double -> {
                val asLong = value.toLong()
                if (value == asLong.toDouble()) asLong.toString() else value.toString()
            }
            else -> value.toString().trim()
        }
    }

    private fun extractPostgrestDetail(body: String): String {
        if (body.isBlank()) return ""
        val parsed = runCatching { mapAdapter.fromJson(body) }.getOrNull() ?: return body.take(140)
        val msg = parsed["message"]?.toString()?.trim().orEmpty()
        val hint = parsed["hint"]?.toString()?.trim().orEmpty()
        val code = parsed["code"]?.toString()?.trim().orEmpty()
        return buildList {
            if (code.isNotBlank()) add(code)
            if (msg.isNotBlank()) add(msg)
            if (hint.isNotBlank()) add("تلميح: $hint")
        }.joinToString(" — ").take(180)
    }

    fun mapEdgeFunctionError(code: Int, body: String, functionName: String): String {
        val parsed = runCatching { mapAdapter.fromJson(body) }.getOrNull()
        val errCode = parsed?.get("code")?.toString()?.trim().orEmpty()
        SafeLog.w("SupabaseClient", "Edge function '$functionName' failed: HTTP $code code=$errCode body=${body.take(240)}")

        return when {
            code == 404 ->
                "خدمة البوابة غير متاحة حالياً — يرجى التحقق من نشر دالة «$functionName» ثم إعادة المحاولة."
            code == 401 && errCode == "INVALID_GATEWAY_TOKEN" ->
                "فشل التحقق من رمز البوابة — تأكد من مطابقة رمز SMS_GATEWAY_TOKEN في الإعدادات مع الخادم."
            (code == 401 || code == 403) &&
                (errCode == "42501" || body.contains("42501") || body.contains("permission denied", ignoreCase = true)) ->
                "تم رفض الوصول إلى البيانات بسبب الصلاحيات — يرجى مراجعة إعدادات الخادم الآمن وإعادة المحاولة."
            code == 401 ->
                "غير مصرح بالاتصال بالخدمة حالياً — تحقق من مفتاح الاتصال ورمز البوابة ثم أعد المحاولة."
            code == 403 ->
                "تم رفض الوصول إلى الخدمة حالياً — تحقق من صلاحيات الإعدادات ثم أعد المحاولة."
            code == 500 && errCode == "GATEWAY_TOKEN_NOT_CONFIGURED" ->
                "إعدادات رمز البوابة غير مكتملة على الخادم — يرجى إكمال التهيئة ثم إعادة المحاولة."
            code == 500 && errCode == "SERVER_MISCONFIGURED" ->
                "إعدادات الخادم غير مكتملة حالياً — يرجى مراجعة تهيئة الخدمة ثم إعادة المحاولة."
            code in 500..599 ->
                "حدث خطأ مؤقت في الخادم — يرجى إعادة المحاولة لاحقاً."
            else ->
                "تعذر الاتصال بالخدمة حالياً — يرجى إعادة المحاولة."
        }
    }

    fun mapHttpError(code: Int, body: String, tableName: String? = null): String {
        val target = tableName?.let { "«$it»" } ?: "البيانات المطلوبة"
        val isPermissionDenied = body.contains("42501") ||
            body.contains("permission denied", ignoreCase = true)
        SafeLog.w("SupabaseClient", "REST error on '$tableName': HTTP $code body=${body.take(240)}")

        return when {
            isPermissionDenied -> {
                val lowerTable = tableName?.lowercase(Locale.ROOT).orEmpty()
                if (lowerTable == "profiles" || lowerTable == "subscriptions" || lowerTable == "subscription_plans") {
                    "لا تتوفر صلاحية لقراءة بيانات المشتركين مباشرة — تأكد من تفعيل الاتصال الآمن عبر الخادم وحفظ رمز البوابة."
                } else {
                    "لا تتوفر صلاحية للوصول إلى $target مباشرة — تأكد من حفظ رمز SMS_GATEWAY_TOKEN لاستخدام البوابة الآمنة ثم أعد المحاولة."
                }
            }
            code == 400 ->
                "تعذر معالجة طلب قراءة $target — يرجى التحقق من صحة الإعدادات ثم إعادة المحاولة."
            code == 401 ->
                "فشل التحقق من صلاحية الاتصال — تحقق من مفتاح API في الإعدادات ثم أعد المحاولة."
            code == 403 ->
                "تم رفض الوصول إلى $target بسبب الصلاحيات — يرجى مراجعة إعدادات الخادم الآمن."
            code == 404 ->
                "الخدمة أو البيانات المطلوبة ($target) غير متاحة حالياً — يرجى التحقق من الإعدادات."
            code in 500..599 ->
                "حدث خطأ مؤقت في الخادم أثناء الاتصال — يرجى إعادة المحاولة لاحقاً."
            else ->
                "تعذر الاتصال بالخادم حالياً — يرجى إعادة المحاولة."
        }
    }

    private fun mapNetworkException(t: Throwable): Throwable {
        if (t is RemoteApiException) return t
        SafeLog.w("SupabaseClient", "Network error: ${t.javaClass.simpleName}: ${t.message}")
        return when (t) {
            is UnknownHostException ->
                IllegalStateException("تعذر الوصول إلى الخادم: تحقق من اتصال الإنترنت وصحة الرابط")
            is SocketTimeoutException ->
                IllegalStateException("انتهت مهلة الاتصال بالخادم: حاول مجدداً")
            is ConnectException ->
                IllegalStateException("تعذر إنشاء اتصال بالخادم")
            is SSLException ->
                IllegalStateException("فشل التحقق من شهادة الأمان (HTTPS) للخادم")
            else -> t
        }
    }

    companion object {
        const val OPT_OUTS_TABLE = "sms_opt_outs"
        const val DISPATCHES_TABLE = "sms_campaign_dispatches"

        val ALLOWED_SOURCE_APPS = setOf(
            "smart_worker",
            "smart_worker_account",
            "smart_worker_app",
            "smart-worker",
            "smartworker",
            "worker_account",
            "حساب العامل الذكي"
        )

        private val INVISIBLE_CHARS_REGEX = Regex("[\\u200B-\\u200F\\u202A-\\u202E\\u2060\\uFEFF]")

        fun normalizeSourceApp(raw: String?): String? {
            if (raw == null) return null
            var cleaned = raw
                .replace('\u00A0', ' ')
                .replace(INVISIBLE_CHARS_REGEX, "")
                .trim()
                .replace(Regex("\\s+"), " ")
            if (cleaned.length >= 2 &&
                ((cleaned.startsWith("\"") && cleaned.endsWith("\"")) ||
                    (cleaned.startsWith("'") && cleaned.endsWith("'")))
            ) {
                cleaned = cleaned.substring(1, cleaned.length - 1).trim()
            }
            return cleaned.takeIf { it.isNotEmpty() }
        }

        val EDGE_FUNCTION_DEPLOY_COMMANDS = """
            supabase login
            supabase link --project-ref <PROJECT_REF>
            supabase secrets set SMS_GATEWAY_TOKEN="<STRONG_RANDOM_TOKEN_MIN_16_CHARS>"
            supabase functions deploy otp-sms-gateway --no-verify-jwt
            supabase functions deploy get-subscribers --no-verify-jwt
        """.trimIndent()

        fun defaultOkHttpClient(): OkHttpClient {
            return OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .writeTimeout(20, TimeUnit.SECONDS)
                .build()
        }
    }
}
