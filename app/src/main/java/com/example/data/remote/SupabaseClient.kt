package com.example.data.remote

import com.example.data.local.GatewayConfig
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
import java.net.InetAddress
import java.util.concurrent.TimeUnit

data class RemoteOtpRequest(
    val remoteId: String,
    val phoneRaw: String,
    val otpCode: String,
    val customMessage: String?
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

    fun validateUrlAndIdentifier(config: GatewayConfig): String? {
        val rawUrl = config.supabaseUrl.trim()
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
        val isPrivate172 = runCatching {
            val addr = InetAddress.getByName(host)
            addr.isLoopbackAddress || addr.isSiteLocalAddress || addr.isLinkLocalAddress
        }.getOrDefault(false)
        if (isPrivate172 && !host.contains(".")) {
            return "عنوان الخادم غير مسموح به"
        }

        val identifierRegex = Regex("^[a-zA-Z_][a-zA-Z0-9_]*$")
        if (!identifierRegex.matches(config.tableName)) return "اسم الجدول غير صالح"
        if (!identifierRegex.matches(config.phoneColumn)) return "اسم عمود الهاتف غير صالح"
        if (!identifierRegex.matches(config.codeColumn)) return "اسم عمود الرمز غير صالح"
        if (!identifierRegex.matches(config.statusColumn)) return "اسم عمود الحالة غير صالح"
        if (!identifierRegex.matches(config.messageColumn)) return "اسم عمود الرسالة غير صالح"
        return null
    }

    suspend fun testConnection(config: GatewayConfig, apiKey: String): Result<String> =
        withContext(Dispatchers.IO) {
            validateUrlAndIdentifier(config)?.let {
                return@withContext Result.failure(IllegalArgumentException(it))
            }
            if (apiKey.isBlank()) {
                return@withContext Result.failure(IllegalArgumentException("يرجى إدخال مفتاح Supabase API"))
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
                    if (!response.isSuccessful) {
                        val errBody = response.body?.string().orEmpty()
                        throw IllegalStateException(mapHttpError(response.code, errBody))
                    }
                    "تم الاتصال بـ Supabase والتحقق من جدول «${config.tableName}» بنجاح"
                }
            }
        }

    suspend fun fetchPendingRequests(
        config: GatewayConfig,
        apiKey: String,
        limit: Int = 20
    ): Result<List<RemoteOtpRequest>> = withContext(Dispatchers.IO) {
        validateUrlAndIdentifier(config)?.let {
            return@withContext Result.failure(IllegalArgumentException(it))
        }
        if (apiKey.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("مفتاح Supabase غير مضبوط"))
        }

        val baseUrl = config.supabaseUrl.trim().trimEnd('/').toHttpUrlOrNull()
            ?: return@withContext Result.failure(IllegalArgumentException("رابط Supabase غير صالح"))

        val url = baseUrl.newBuilder()
            .addPathSegment("rest")
            .addPathSegment("v1")
            .addPathSegment(config.tableName)
            .addQueryParameter(config.statusColumn, "eq.pending")
            .addQueryParameter("order", "created_at.asc")
            .addQueryParameter("limit", limit.toString())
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
                val bodyStr = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw IllegalStateException(mapHttpError(response.code, bodyStr))
                }
                val rows = listAdapter.fromJson(bodyStr).orEmpty()
                rows.mapNotNull { row ->
                    val idVal = row["id"]?.let { normalizeId(it) } ?: return@mapNotNull null
                    val phoneVal = row[config.phoneColumn]?.toString()?.trim().orEmpty()
                    val codeVal = row[config.codeColumn]?.toString()?.trim().orEmpty()
                    val msgVal = row[config.messageColumn]?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                    RemoteOtpRequest(
                        remoteId = idVal,
                        phoneRaw = phoneVal,
                        otpCode = codeVal,
                        customMessage = msgVal
                    )
                }
            }
        }
    }

    suspend fun claimRequest(
        config: GatewayConfig,
        apiKey: String,
        remoteId: String,
        deviceId: String
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        val fullPayload = mapOf(
            config.statusColumn to "processing",
            "gateway_id" to deviceId
        )
        val firstAttempt = patchRow(
            config = config,
            apiKey = apiKey,
            remoteId = remoteId,
            onlyWhenPending = true,
            payload = fullPayload
        )
        if (firstAttempt.isSuccess) {
            return@withContext Result.success(firstAttempt.getOrDefault(false))
        }
        val err = firstAttempt.exceptionOrNull()?.message.orEmpty()
        // Fallback if user's table does not have optional gateway_id column
        if (err.contains("gateway_id", ignoreCase = true) || err.contains("PGRST204")) {
            return@withContext patchRow(
                config = config,
                apiKey = apiKey,
                remoteId = remoteId,
                onlyWhenPending = true,
                payload = mapOf(config.statusColumn to "processing")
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
        sentAtIso: String?
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val fullPayload = buildMap<String, Any?> {
            put(config.statusColumn, remoteStatus)
            put("retry_count", retryCount)
            put("error_message", errorMessage)
            if (sentAtIso != null) put("sent_at", sentAtIso)
            if (simLabel != null) put("sim_info", simLabel)
        }
        val firstAttempt = patchRow(
            config = config,
            apiKey = apiKey,
            remoteId = remoteId,
            onlyWhenPending = false,
            payload = fullPayload
        )
        if (firstAttempt.isSuccess) {
            return@withContext Result.success(Unit)
        }
        // Fallback to minimal status update if optional audit columns are absent in table
        val minimalAttempt = patchRow(
            config = config,
            apiKey = apiKey,
            remoteId = remoteId,
            onlyWhenPending = false,
            payload = mapOf(config.statusColumn to remoteStatus)
        )
        minimalAttempt.map { Unit }
    }

    private fun patchRow(
        config: GatewayConfig,
        apiKey: String,
        remoteId: String,
        onlyWhenPending: Boolean,
        payload: Map<String, Any?>
    ): Result<Boolean> {
        val baseUrl = config.supabaseUrl.trim().trimEnd('/').toHttpUrlOrNull()
            ?: return Result.failure(IllegalArgumentException("رابط Supabase غير صالح"))

        val urlBuilder = baseUrl.newBuilder()
            .addPathSegment("rest")
            .addPathSegment("v1")
            .addPathSegment(config.tableName)
            .addQueryParameter("id", "eq.$remoteId")

        if (onlyWhenPending) {
            urlBuilder.addQueryParameter(config.statusColumn, "eq.pending")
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
                    throw IllegalStateException(mapHttpError(response.code, respStr))
                }
                val rows = listAdapter.fromJson(respStr).orEmpty()
                rows.isNotEmpty()
            }
        }
    }

    fun validateSubscribersConfig(config: GatewayConfig): String? {
        val baseErr = validateBaseUrlOnly(config.supabaseUrl)
        if (baseErr != null) return baseErr

        val identifierRegex = Regex("^[a-zA-Z_][a-zA-Z0-9_]*$")
        if (!identifierRegex.matches(config.subscribersTableName)) return "اسم جدول المشتركين غير صالح"
        if (!identifierRegex.matches(config.subNameColumn)) return "اسم عمود اسم المشترك غير صالح"
        if (!identifierRegex.matches(config.subPhoneColumn)) return "اسم عمود هاتف المشترك غير صالح"
        if (!identifierRegex.matches(config.subPlanColumn)) return "اسم عمود الباقة غير صالح"
        if (!identifierRegex.matches(config.subStartDateColumn)) return "اسم عمود تاريخ الاشتراك غير صالح"
        if (!identifierRegex.matches(config.subEndDateColumn)) return "اسم عمود تاريخ الانتهاء غير صالح"
        if (!identifierRegex.matches(config.subOptOutColumn)) return "اسم عمود إلغاء الاشتراك غير صالح"

        val selectRegex = Regex("^[a-zA-Z0-9_*,():.\\s-]+$")
        if (!selectRegex.matches(config.subSelectQuery)) return "صيغة استعلام select غير صالحة"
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
        val isPrivate172 = runCatching {
            val addr = InetAddress.getByName(host)
            addr.isLoopbackAddress || addr.isSiteLocalAddress || addr.isLinkLocalAddress
        }.getOrDefault(false)
        if (isPrivate172 && !host.contains(".")) {
            return "عنوان الخادم غير مسموح به"
        }
        return null
    }

    /**
     * Read-only GET query against existing subscriber/subscription tables in Supabase.
     * Never modifies or deletes user records.
     */
    suspend fun fetchSubscribers(
        config: GatewayConfig,
        apiKey: String,
        limit: Int = 1000,
        nowMillis: Long = System.currentTimeMillis()
    ): Result<List<SubscriberInfo>> = withContext(Dispatchers.IO) {
        validateSubscribersConfig(config)?.let {
            return@withContext Result.failure(IllegalArgumentException(it))
        }
        if (apiKey.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("يرجى إدخال مفتاح Supabase API أولاً"))
        }

        val baseUrl = config.supabaseUrl.trim().trimEnd('/').toHttpUrlOrNull()
            ?: return@withContext Result.failure(IllegalArgumentException("رابط Supabase غير صالح"))

        val url = baseUrl.newBuilder()
            .addPathSegment("rest")
            .addPathSegment("v1")
            .addPathSegment(config.subscribersTableName)
            .addQueryParameter("select", config.subSelectQuery.ifBlank { "*" })
            .addQueryParameter("limit", limit.toString())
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
                val bodyStr = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw IllegalStateException(mapHttpError(response.code, bodyStr))
                }
                val rows = listAdapter.fromJson(bodyStr).orEmpty()
                rows.mapNotNull { row ->
                    SubscriptionDateParser.fromRawRow(
                        row = row,
                        nameCol = config.subNameColumn,
                        phoneCol = config.subPhoneColumn,
                        planCol = config.subPlanColumn,
                        startCol = config.subStartDateColumn,
                        endCol = config.subEndDateColumn,
                        optOutCol = config.subOptOutColumn,
                        nowMillis = nowMillis
                    )
                }
            }
        }
    }

    private fun normalizeId(value: Any): String {
        return when (value) {
            is Double -> {
                val asLong = value.toLong()
                if (value == asLong.toDouble()) asLong.toString() else value.toString()
            }
            else -> value.toString().trim()
        }
    }

    private fun mapHttpError(code: Int, body: String): String {
        return when (code) {
            401, 403 -> "فشل المصادقة مع Supabase ($code): تحقق من مفتاح API وصلاحيات RLS"
            404 -> "الجدول غير موجود في Supabase (404)"
            400 -> "طلب غير صالح من Supabase (400): ${body.take(120)}"
            in 500..599 -> "خطأ مؤقت في خادم Supabase ($code)"
            else -> "خطأ اتصال Supabase ($code)"
        }
    }

    companion object {
        fun defaultOkHttpClient(): OkHttpClient {
            return OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .writeTimeout(20, TimeUnit.SECONDS)
                .build()
        }
    }
}
