package com.example.data.templates

import com.example.data.remote.MessageTemplatesClient

enum class ReadyTemplateCategory(val labelArabic: String) {
    ALL("الكل"),
    WELCOME("الترحيب والحساب"),
    SUBSCRIPTIONS("الاشتراكات"),
    PAYMENTS("المدفوعات"),
    REWARDS("المكافآت"),
    GENERAL("إدارية وعامة")
}

data class ReadyTemplateVariable(
    val key: String,
    val labelArabic: String,
    val hintArabic: String
)

data class ReadyMessageTemplate(
    val id: String,
    val name: String,
    val category: ReadyTemplateCategory,
    val body: String,
    val description: String = "",
    val requiredVars: List<String> = emptyList(),
    val optionalVars: List<String> = emptyList(),
    val channel: String = "sms",
    val isActive: Boolean = true
) {
    val isSmsAllowed: Boolean
        get() = MessageTemplatesClient.isSmsChannel(channel)

    val placeholders: List<String> =
        (requiredVars + ReadyMessageCatalog.extractPlaceholders(body) + optionalVars)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
}

/**
 * Utility helper for template variable extraction, rendering, filtering, and SMS segmentation.
 * All hardcoded local Arabic message templates have been intentionally removed so Supabase
 * public.message_templates is the sole approved source of message texts.
 */
object ReadyMessageCatalog {

    private val placeholderRegex = Regex("\\{([a-zA-Z0-9_]+)\\}")

    val variableDefinitions: Map<String, ReadyTemplateVariable> = mapOf(
        "code" to ReadyTemplateVariable(
            key = "code",
            labelArabic = "رمز التحقق",
            hintArabic = "مثال: 482910"
        ),
        "otp_code" to ReadyTemplateVariable(
            key = "otp_code",
            labelArabic = "رمز التحقق",
            hintArabic = "مثال: 482910"
        ),
        "name" to ReadyTemplateVariable(
            key = "name",
            labelArabic = "اسم المستلم",
            hintArabic = "مثال: أحمد محمد"
        ),
        "plan" to ReadyTemplateVariable(
            key = "plan",
            labelArabic = "اسم الباقة / الخطة",
            hintArabic = "مثال: الباقة الذهبية"
        ),
        "amount" to ReadyTemplateVariable(
            key = "amount",
            labelArabic = "المبلغ",
            hintArabic = "مثال: 5000 ريال"
        ),
        "date" to ReadyTemplateVariable(
            key = "date",
            labelArabic = "التاريخ",
            hintArabic = "مثال: 2026-12-31"
        ),
        "end_date" to ReadyTemplateVariable(
            key = "end_date",
            labelArabic = "تاريخ الانتهاء",
            hintArabic = "مثال: 2026-12-31"
        ),
        "days" to ReadyTemplateVariable(
            key = "days",
            labelArabic = "الأيام المتبقية",
            hintArabic = "مثال: 3"
        ),
        "points" to ReadyTemplateVariable(
            key = "points",
            labelArabic = "عدد النقاط / قيمة المكافأة",
            hintArabic = "مثال: 250 نقطة"
        ),
        "reward_type" to ReadyTemplateVariable(
            key = "reward_type",
            labelArabic = "نوع المكافأة",
            hintArabic = "مثال: نقاط إحالة"
        ),
        "reward_value" to ReadyTemplateVariable(
            key = "reward_value",
            labelArabic = "قيمة المكافأة",
            hintArabic = "مثال: 100 نقطة"
        ),
        "reason" to ReadyTemplateVariable(
            key = "reason",
            labelArabic = "السبب",
            hintArabic = "مثال: دعوة صديق"
        ),
        "details" to ReadyTemplateVariable(
            key = "details",
            labelArabic = "التفاصيل",
            hintArabic = "تفاصيل إضافية"
        )
    )

    // No local templates are bundled. All templates MUST be loaded from Supabase public.message_templates.
    val templates: List<ReadyMessageTemplate> = emptyList()

    fun extractPlaceholders(body: String): List<String> {
        return placeholderRegex.findAll(body)
            .map { it.groupValues[1] }
            .distinct()
            .toList()
    }

    fun findUnfilledPlaceholders(text: String): List<String> {
        return extractPlaceholders(text)
    }

    fun getVariableDefinition(key: String): ReadyTemplateVariable {
        return variableDefinitions[key] ?: ReadyTemplateVariable(
            key = key,
            labelArabic = key,
            hintArabic = "أدخل قيمة {$key}"
        )
    }

    fun renderTemplate(body: String, values: Map<String, String>): String {
        return placeholderRegex.replace(body) { match ->
            val key = match.groupValues[1]
            val value = values[key]?.trim()
            if (!value.isNullOrEmpty()) value else match.value
        }
    }

    fun filterTemplates(
        category: ReadyTemplateCategory,
        query: String,
        source: List<ReadyMessageTemplate> = templates
    ): List<ReadyMessageTemplate> {
        val cleanQuery = query.trim().lowercase()
        return source.filter { template ->
            val matchesCategory = category == ReadyTemplateCategory.ALL || template.category == category
            if (!matchesCategory) return@filter false
            if (cleanQuery.isEmpty()) return@filter true
            template.name.lowercase().contains(cleanQuery) ||
                template.id.lowercase().contains(cleanQuery) ||
                template.category.labelArabic.lowercase().contains(cleanQuery) ||
                template.description.lowercase().contains(cleanQuery) ||
                template.body.lowercase().contains(cleanQuery)
        }
    }

    fun findById(id: String, source: List<ReadyMessageTemplate> = templates): ReadyMessageTemplate? =
        source.firstOrNull { it.id == id }

    fun estimateSmsSegments(text: String): Int {
        if (text.isEmpty()) return 0
        val isBasicAscii = text.all { it.code < 128 }
        return if (isBasicAscii) {
            if (text.length <= 160) 1 else (text.length + 152) / 153
        } else {
            if (text.length <= 70) 1 else (text.length + 66) / 67
        }
    }
}
