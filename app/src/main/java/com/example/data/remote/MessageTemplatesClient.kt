package com.example.data.remote

import com.example.data.local.GatewayConfig
import com.example.data.templates.ReadyMessageTemplate
import com.example.data.templates.ReadyTemplateCategory
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Locale
import java.util.concurrent.TimeUnit

data class CentralMessageTemplate(
    val templateKey: String,
    val titleAr: String,
    val categoryRaw: String,
    val bodyTemplate: String,
    val requiredVars: List<String>,
    val optionalVars: List<String>,
    val channel: String,
    val isActive: Boolean,
    val renderRules: Map<String, Map<String, String>> = emptyMap()
) {
    val isSmsAllowed: Boolean
        get() = MessageTemplatesClient.isSmsChannel(channel)

    fun toReadyMessageTemplate(): ReadyMessageTemplate {
        val mappedCategory = MessageTemplatesClient.mapCategory(categoryRaw, templateKey)
        val descParts = buildList {
            add("المفتاح: $templateKey")
            add("القناة: ${channel.ifBlank { "غير محددة" }}")
        }
        return ReadyMessageTemplate(
            id = templateKey,
            name = titleAr.ifBlank { templateKey },
            category = mappedCategory,
            body = bodyTemplate,
            description = descParts.joinToString(" • "),
            requiredVars = requiredVars,
            optionalVars = optionalVars,
            channel = channel,
            isActive = isActive,
            renderRules = renderRules
        )
    }
}

enum class SmsChannelSupport {
    REQUIRED_SMS,
    OPTIONAL_SMS,
    NOT_SMS
}

class MessageTemplatesClient(
    private val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()
) {
    private val moshi = Moshi.Builder().build()
    private val listMapType = Types.newParameterizedType(
        List::class.java,
        Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java)
    )
    private val listAdapter = moshi.adapter<List<Map<String, Any?>>>(listMapType)

    /**
     * Fetches approved active templates strictly from Supabase public.message_templates
     * using the anon key and RLS SELECT policy (no hardcoded secrets/tokens).
     * Never falls back to local hardcoded templates.
     */
    suspend fun fetchTemplates(
        config: GatewayConfig,
        apiKey: String
    ): Result<List<CentralMessageTemplate>> = withContext(Dispatchers.IO) {
        val rawUrl = config.supabaseUrl.trim().trimEnd('/')
        if (rawUrl.isBlank()) {
            return@withContext Result.failure(
                IllegalStateException("تعذر جلب القوالب: رابط Supabase غير مضبوط في الإعدادات.")
            )
        }
        val cleanKey = apiKey.trim()
        if (cleanKey.isBlank()) {
            return@withContext Result.failure(
                IllegalStateException("تعذر جلب القوالب: مفتاح Supabase (anon) غير مضبوط في الإعدادات.")
            )
        }
        val baseHttpUrl = rawUrl.toHttpUrlOrNull()
        if (baseHttpUrl == null || !baseHttpUrl.isHttps) {
            return@withContext Result.failure(
                IllegalStateException("تعذر جلب القوالب: يجب استخدام رابط HTTPS صالح لمشروع Supabase.")
            )
        }

        val firstAttempt = executeSelect(
            baseHttpUrl = baseHttpUrl,
            apiKey = cleanKey,
            selectColumns = "template_key,title_ar,category,body_template,required_vars,optional_vars,channel,is_active,render_rules"
        )
        val result = if (firstAttempt.isFailure) {
            val msg = firstAttempt.exceptionOrNull()?.message.orEmpty()
            if (msg.contains("is_active", ignoreCase = true) ||
                msg.contains("PGRST204", ignoreCase = true) ||
                msg.contains("42703", ignoreCase = true)
            ) {
                executeSelect(
                    baseHttpUrl = baseHttpUrl,
                    apiKey = cleanKey,
                    selectColumns = "template_key,title_ar,category,body_template,required_vars,optional_vars,channel,render_rules"
                )
            } else {
                firstAttempt
            }
        } else {
            firstAttempt
        }

        result.mapCatching { list ->
            if (list.isEmpty()) {
                throw IllegalStateException(
                    "لم يتم العثور على قوالب مفعّلة في جدول public.message_templates. تحقق من البيانات أو سياسة القراءة (RLS)."
                )
            }
            list
        }
    }

    suspend fun fetchTemplateByKey(
        config: GatewayConfig,
        apiKey: String,
        templateKey: String
    ): Result<CentralMessageTemplate> = withContext(Dispatchers.IO) {
        val cleanKey = templateKey.trim()
        if (cleanKey.isBlank()) {
            return@withContext Result.failure(
                IllegalStateException("مفتاح القالب (template_key) غير محدد.")
            )
        }
        fetchTemplates(config, apiKey).mapCatching { list ->
            list.firstOrNull { it.templateKey.equals(cleanKey, ignoreCase = true) }
                ?: throw IllegalStateException(
                    "لم يتم العثور على القالب المعتمد ($cleanKey) مفعّلاً في جدول public.message_templates."
                )
        }
    }

    private fun executeSelect(
        baseHttpUrl: okhttp3.HttpUrl,
        apiKey: String,
        selectColumns: String
    ): Result<List<CentralMessageTemplate>> {
        val url = baseHttpUrl.newBuilder()
            .addPathSegment("rest")
            .addPathSegment("v1")
            .addPathSegment(TABLE_NAME)
            .addQueryParameter("select", selectColumns)
            .addQueryParameter("order", "category.asc,template_key.asc")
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
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw IllegalStateException(mapHttpError(response.code, body))
                }
                val rows = listAdapter.fromJson(body).orEmpty()
                rows.mapNotNull(::parseRow).filter { it.isActive }
            }
        }.recoverCatching { t ->
            throw mapNetworkError(t)
        }
    }

    internal fun parseRow(row: Map<String, Any?>): CentralMessageTemplate? {
        val key = row["template_key"]?.toString()?.trim().orEmpty()
        val body = row["body_template"]?.toString()
            ?.replace("\r\n", "\n")
            ?.replace("\r", "\n")
            ?.trim()
            .orEmpty()
        if (key.isBlank() || body.isBlank()) return null

        val title = row["title_ar"]?.toString()?.trim().orEmpty().ifBlank { key }
        val category = row["category"]?.toString()?.trim().orEmpty()
        val channel = row["channel"]?.toString()?.trim().orEmpty()
        val required = parseStringList(row["required_vars"])
        val optional = parseStringList(row["optional_vars"])
        val renderRules = parseRenderRules(row["render_rules"])
        val active = when (val flag = row["is_active"]) {
            null -> true
            is Boolean -> flag
            is String -> !flag.trim().lowercase(Locale.ROOT).let { it == "false" || it == "0" || it == "f" || it == "no" }
            is Number -> flag.toInt() != 0
            else -> true
        }
        return CentralMessageTemplate(
            templateKey = key,
            titleAr = title,
            categoryRaw = category,
            bodyTemplate = body,
            requiredVars = required,
            optionalVars = optional,
            channel = channel,
            isActive = active,
            renderRules = renderRules
        )
    }

    private fun parseRenderRules(raw: Any?): Map<String, Map<String, String>> {
        val outer = raw as? Map<*, *> ?: return emptyMap()
        return outer.entries.mapNotNull { (rawKey, rawRule) ->
            val key = rawKey?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val ruleMap = rawRule as? Map<*, *> ?: return@mapNotNull null
            val values = ruleMap.entries.mapNotNull { (rawValue, rawResult) ->
                val value = rawValue?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                val result = rawResult?.toString() ?: return@mapNotNull null
                value to result
            }.toMap()
            key to values
        }.toMap()
    }

    private fun parseStringList(raw: Any?): List<String> {
        return when (raw) {
            is List<*> -> raw.mapNotNull { it?.toString()?.trim()?.takeIf(String::isNotEmpty) }.distinct()
            is String -> raw.trim()
                .removePrefix("[")
                .removeSuffix("]")
                .removePrefix("{")
                .removeSuffix("}")
                .split(",")
                .map { it.trim().trim('"', '\'') }
                .filter { it.isNotEmpty() }
                .distinct()
            else -> emptyList()
        }
    }

    private fun mapHttpError(code: Int, body: String): String {
        val detail = body.take(180).trim()
        return when (code) {
            401, 403 ->
                "تم رفض قراءة جدول public.message_templates (HTTP $code): تحقق من مفتاح anon أو سياسة RLS للقراءة (SELECT)."
            404 ->
                "جدول public.message_templates غير موجود أو غير معرّض عبر API (HTTP 404)."
            else ->
                "فشل تحميل القوالب من Supabase (HTTP $code)${if (detail.isNotBlank()) ": $detail" else ""}"
        }
    }

    private fun mapNetworkError(t: Throwable): Throwable {
        return when (t) {
            is UnknownHostException ->
                IllegalStateException("لا يمكن الوصول إلى Supabase لتحميل القوالب — تحقق من اتصال الإنترنت أو الرابط.")
            is SocketTimeoutException ->
                IllegalStateException("انتهت مهلة الاتصال بـ Supabase أثناء تحميل القوالب.")
            is IOException ->
                IllegalStateException("تعذر الاتصال بقاعدة البيانات لتحميل القوالب: ${t.message ?: "خطأ شبكة"}")
            else -> t
        }
    }

    companion object {
        const val TABLE_NAME = "message_templates"

        private val NEGATED_SMS_PATTERNS = listOf(
            "NO_SMS",
            "NON_SMS",
            "NOT_SMS",
            "WITHOUT_SMS",
            "DISABLE_SMS",
            "SMS_DISABLED"
        )

        /**
         * Classifies the DB `channel` definition accurately:
         * - `SMS`, `IN_APP_AND_SMS`, `ALL`, `BOTH` -> REQUIRED_SMS
         * - `IN_APP_AND_OPTIONAL_SMS` (or any SMS + OPTIONAL) -> OPTIONAL_SMS
         * - blank, `IN_APP`, `IN_APP_ONLY`, `PUSH`, `EMAIL`, `WHATSAPP`, `NO_SMS` -> NOT_SMS
         */
        fun classifyChannel(channel: String?): SmsChannelSupport {
            val normalized = channel?.trim()?.uppercase(Locale.ROOT).orEmpty()
            if (normalized.isBlank()) return SmsChannelSupport.NOT_SMS

            if (NEGATED_SMS_PATTERNS.any { normalized.contains(it) }) {
                return SmsChannelSupport.NOT_SMS
            }

            if (normalized == "SMS" || normalized == "ALL" || normalized == "BOTH" || normalized == "IN_APP_AND_SMS") {
                return SmsChannelSupport.REQUIRED_SMS
            }
            if (normalized == "IN_APP_AND_OPTIONAL_SMS") {
                return SmsChannelSupport.OPTIONAL_SMS
            }

            val tokens = normalized.split(Regex("[^A-Z0-9]+"))
                .filter { it.isNotEmpty() }
            if ("SMS" !in tokens) return SmsChannelSupport.NOT_SMS

            return if ("OPTIONAL" in tokens) {
                SmsChannelSupport.OPTIONAL_SMS
            } else {
                SmsChannelSupport.REQUIRED_SMS
            }
        }

        /**
         * Strictly checks whether a DB template channel allows dispatch via SIM SMS.
         * Supports `SMS`, `IN_APP_AND_SMS`, `IN_APP_AND_OPTIONAL_SMS`, `ALL`, `BOTH`, and SMS-tokenized channels.
         * Blocks blank, `IN_APP`-only, `PUSH`-only, `EMAIL`-only, `WHATSAPP`-only, and negated SMS channels.
         */
        fun isSmsChannel(channel: String?): Boolean {
            return classifyChannel(channel) != SmsChannelSupport.NOT_SMS
        }

        fun channelBadgeArabic(channel: String?): String {
            val raw = channel?.trim().orEmpty().ifBlank { "غير محددة" }
            return when (classifyChannel(channel)) {
                SmsChannelSupport.REQUIRED_SMS -> {
                    if (raw.uppercase(Locale.ROOT).contains("IN_APP")) "SMS + داخل التطبيق" else "SMS"
                }
                SmsChannelSupport.OPTIONAL_SMS -> "SMS اختياري + التطبيق"
                SmsChannelSupport.NOT_SMS -> "غير مخصص لـ SMS ($raw)"
            }
        }

        fun mapCategory(rawCategory: String, templateKey: String): ReadyTemplateCategory {
            val keyUpper = templateKey.trim().uppercase(Locale.ROOT)
            if (keyUpper in setOf("OTP_ACTIVATION", "OTP_PASSWORD_RESET", "OTP_PHONE_VERIFICATION")) {
                return ReadyTemplateCategory.WELCOME
            }
            if (keyUpper in setOf(
                    "ADMIN_GRANT_NOTIFICATION",
                    "ADMIN_REWARD_CUSTOM",
                    "ADMIN_REWARD_DAYS",
                    "ADMIN_REWARD_PLAN",
                    "ADMIN_REWARD_POINTS",
                    "REFERRAL_REWARD_GRANTED"
                )
            ) {
                return ReadyTemplateCategory.REWARDS
            }
            val combined = "${rawCategory.trim().lowercase(Locale.ROOT)} ${templateKey.trim().lowercase(Locale.ROOT)}"
            return when {
                combined.contains("welcome") || combined.contains("register") ||
                    combined.contains("account") || combined.contains("otp") ||
                    combined.contains("auth") || combined.contains("verify") ||
                    combined.contains("ترحيب") || combined.contains("حساب") || combined.contains("تحقق") ->
                    ReadyTemplateCategory.WELCOME
                combined.contains("sub") || combined.contains("renew") ||
                    combined.contains("plan") || combined.contains("expir") ||
                    combined.contains("اشتراك") || combined.contains("باقة") || combined.contains("تجديد") ->
                    ReadyTemplateCategory.SUBSCRIPTIONS
                combined.contains("pay") || combined.contains("bill") ||
                    combined.contains("invoice") || combined.contains("wallet") ||
                    combined.contains("دفع") || combined.contains("دفعة") || combined.contains("مالي") ->
                    ReadyTemplateCategory.PAYMENTS
                combined.contains("reward") || combined.contains("referral") ||
                    combined.contains("invite") || combined.contains("invit") ||
                    combined.contains("point") || combined.contains("bonus") ||
                    combined.contains("grant") ||
                    combined.contains("مكافأ") || combined.contains("إحالة") || combined.contains("دعوة") ->
                    ReadyTemplateCategory.REWARDS
                else -> ReadyTemplateCategory.GENERAL
            }
        }
    }
}
