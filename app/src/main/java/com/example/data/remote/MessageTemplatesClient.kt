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
    val isActive: Boolean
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
            isActive = isActive
        )
    }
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
            selectColumns = "template_key,title_ar,category,body_template,required_vars,optional_vars,channel,is_active"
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
                    selectColumns = "template_key,title_ar,category,body_template,required_vars,optional_vars,channel"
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
            isActive = active
        )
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

        /**
         * Strictly checks whether a DB template channel allows dispatch via SIM SMS.
         * Blank, push-only, email-only, whatsapp-only, or in_app-only templates are blocked.
         */
        fun isSmsChannel(channel: String?): Boolean {
            val normalized = channel?.trim()?.lowercase(Locale.ROOT).orEmpty()
            if (normalized.isBlank()) return false
            if (normalized == "sms" || normalized == "all" || normalized == "both") return true
            val tokens = normalized.split(",", "|", "/", ";", " ", "+")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            return "sms" in tokens
        }

        fun mapCategory(rawCategory: String, templateKey: String): ReadyTemplateCategory {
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
                    combined.contains("مكافأ") || combined.contains("إحالة") || combined.contains("دعوة") ->
                    ReadyTemplateCategory.REWARDS
                else -> ReadyTemplateCategory.GENERAL
            }
        }
    }
}
