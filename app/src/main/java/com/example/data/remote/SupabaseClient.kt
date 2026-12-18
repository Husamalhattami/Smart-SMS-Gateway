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
import java.net.ConnectException
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

data class RemoteOtpRequest(
    val remoteId: String,
    val phoneRaw: String,
    val otpCode: String,
    val customMessage: String?
)

sealed class RemoteDispatchClaimResult {
    data object Claimed : RemoteDispatchClaimResult()
    data object AlreadyClaimed : RemoteDispatchClaimResult()
    data object TableNotConfigured : RemoteDispatchClaimResult()
    data class Error(val messageArabic: String) : RemoteDispatchClaimResult()
}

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
                    val errBody = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        throw IllegalStateException(mapHttpError(response.code, errBody, config.tableName))
                    }
                    "تم الاتصال بـ Supabase والتحقق من جدول «${config.tableName}» بنجاح"
                }
            }.recoverCatching { throw mapNetworkException(it) }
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
                    throw IllegalStateException(mapHttpError(response.code, bodyStr, config.tableName))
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
        }.recoverCatching { throw mapNetworkException(it) }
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
                    throw IllegalStateException(mapHttpError(response.code, respStr, config.tableName))
                }
                val rows = listAdapter.fromJson(respStr).orEmpty()
                rows.isNotEmpty()
            }
        }.recoverCatching { throw mapNetworkException(it) }
    }

    /**
     * Read-only GET across the three actual tables of «حساب العامل الذكي»:
     * 1. `profiles` (`id`, `display_name`, phone)
     * 2. `subscriptions` (`user_id` -> `profiles.id`, `plan_id` -> `subscription_plans.id`, status, dates)
     * 3. `subscription_plans` (`id`, name/title)
     *
     * Also checks optional cross-device coordination tables (`sms_opt_outs`, `sms_campaign_dispatches`)
     * via read-only GET without failing if they have not been created yet.
     * Never modifies or deletes user records in the 3 core tables.
     */
    suspend fun fetchSubscribers(
        config: GatewayConfig,
        apiKey: String,
        pageSize: Int = 1000,
        nowMillis: Long = System.currentTimeMillis()
    ): Result<SubscriberFetchResult> = withContext(Dispatchers.IO) {
        validateSubscribersConfig(config)?.let {
            return@withContext Result.failure(IllegalArgumentException(it))
        }
        if (apiKey.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("يرجى إدخال مفتاح Supabase API أولاً"))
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
                        throw IllegalStateException(mapHttpError(response.code, bodyStr, tableName))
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
        apiKey: String
    ): Pair<Boolean, Set<String>> = withContext(Dispatchers.IO) {
        if (config.supabaseUrl.isBlank() || apiKey.isBlank()) return@withContext false to emptySet()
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
        optedOut: Boolean
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        validateBaseUrlOnly(config.supabaseUrl)?.let {
            return@withContext Result.failure(IllegalArgumentException(it))
        }
        if (apiKey.isBlank()) return@withContext Result.success(false)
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
        gatewayId: String
    ): RemoteDispatchClaimResult = withContext(Dispatchers.IO) {
        if (config.supabaseUrl.isBlank() || apiKey.isBlank()) {
            return@withContext RemoteDispatchClaimResult.TableNotConfigured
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
        errorMessage: String?
    ) = withContext(Dispatchers.IO) {
        if (config.supabaseUrl.isBlank() || apiKey.isBlank()) return@withContext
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

    private fun normalizeId(value: Any): String {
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

    fun mapHttpError(code: Int, body: String, tableName: String? = null): String {
        val target = tableName?.let { "«$it»" } ?: "الجدول المطلوب"
        val detail = extractPostgrestDetail(body)
        val detailSuffix = if (detail.isNotBlank()) "\nالتفاصيل: $detail" else ""
        return when (code) {
            400 -> "طلب غير صالح من Supabase عند قراءة $target (400): تحقق من أسماء الأعمدة أو صيغة الاستعلام.$detailSuffix"
            401 -> "غير مصرح بالاتصال بـ Supabase (401): مفتاح API غير صحيح أو منتهي الصلاحية.$detailSuffix"
            403 -> "تم رفض الوصول إلى $target (403): تحقق من صلاحيات RLS أو استخدم مفتاح بصلاحيات قراءة مناسبة.$detailSuffix"
            404 -> "الجدول $target غير موجود في Supabase (404): تأكد من وجود الجدول في مخطط public ومطابقة اسمه في الإعدادات.$detailSuffix"
            in 500..599 -> "خطأ مؤقت في خادم Supabase ($code) أثناء قراءة $target.$detailSuffix"
            else -> "خطأ اتصال Supabase ($code) عند قراءة $target.$detailSuffix"
        }
    }

    private fun mapNetworkException(t: Throwable): Throwable {
        return when (t) {
            is UnknownHostException ->
                IllegalStateException("تعذر الوصول إلى خادم Supabase: تحقق من اتصال الإنترنت وصحة الرابط")
            is SocketTimeoutException ->
                IllegalStateException("انتهت مهلة الاتصال بخادم Supabase: حاول مجدداً")
            is ConnectException ->
                IllegalStateException("تعذر إنشاء اتصال بخادم Supabase")
            is SSLException ->
                IllegalStateException("فشل التحقق من شهادة الأمان (HTTPS) لخادم Supabase")
            else -> t
        }
    }

    companion object {
        const val OPT_OUTS_TABLE = "sms_opt_outs"
        const val DISPATCHES_TABLE = "sms_campaign_dispatches"

        val COORDINATION_SQL_SCHEMA = """
            -- جداول مساعدة اختيارية لمنع التكرار وإلغاء الرسائل التسويقية عبر أكثر من جهاز
            -- لا تعدّل أو تحذف جداول profiles أو subscriptions أو subscription_plans

            CREATE TABLE IF NOT EXISTS public.sms_opt_outs (
              phone_normalized text PRIMARY KEY,
              subscriber_name text,
              reason text,
              created_at timestamptz NOT NULL DEFAULT now()
            );

            CREATE TABLE IF NOT EXISTS public.sms_campaign_dispatches (
              dispatch_key text PRIMARY KEY,
              campaign_id text NOT NULL,
              phone_normalized text NOT NULL,
              subscriber_id text,
              gateway_id text,
              status text NOT NULL DEFAULT 'claimed',
              error_message text,
              created_at timestamptz NOT NULL DEFAULT now()
            );

            CREATE INDEX IF NOT EXISTS idx_sms_dispatches_campaign_phone
              ON public.sms_campaign_dispatches (campaign_id, phone_normalized);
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
