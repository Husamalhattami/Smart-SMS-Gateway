package com.example.data.templates

import com.example.data.remote.MessageTemplatesClient
import java.util.Locale

/**
 * Confirmed `template_key` constants from the live Supabase `public.message_templates` table.
 * Do NOT add unverified/guessed keys here.
 */
object ApprovedTemplateKeys {
    // 3 SMS OTP templates (required_vars: ["OTP_CODE"], optional_vars: ["EXPIRY_MINUTES"])
    const val OTP_ACTIVATION = "OTP_ACTIVATION"
    const val OTP_PASSWORD_RESET = "OTP_PASSWORD_RESET"
    const val OTP_PHONE_VERIFICATION = "OTP_PHONE_VERIFICATION"

    // 6 approved Reward & Referral templates
    const val ADMIN_GRANT_NOTIFICATION = "ADMIN_GRANT_NOTIFICATION"
    const val ADMIN_REWARD_CUSTOM = "ADMIN_REWARD_CUSTOM"
    const val ADMIN_REWARD_DAYS = "ADMIN_REWARD_DAYS"
    const val ADMIN_REWARD_PLAN = "ADMIN_REWARD_PLAN"
    const val ADMIN_REWARD_POINTS = "ADMIN_REWARD_POINTS"
    const val REFERRAL_REWARD_GRANTED = "REFERRAL_REWARD_GRANTED"

    val ALL_OTP_KEYS: Set<String> = setOf(
        OTP_ACTIVATION,
        OTP_PASSWORD_RESET,
        OTP_PHONE_VERIFICATION
    )

    val ALL_REWARD_KEYS: Set<String> = setOf(
        ADMIN_GRANT_NOTIFICATION,
        ADMIN_REWARD_CUSTOM,
        ADMIN_REWARD_DAYS,
        ADMIN_REWARD_PLAN,
        ADMIN_REWARD_POINTS,
        REFERRAL_REWARD_GRANTED
    )

    val OTP_REQUIRED_VARS: List<String> = listOf("OTP_CODE")
    val OTP_OPTIONAL_VARS: List<String> = listOf("EXPIRY_MINUTES")

    /**
     * Resolves an OTP event/purpose (or explicit template_key) to one of the 3 real Supabase OTP keys.
     * Returns null if unknown — never guesses or falls back to a local template.
     */
    fun resolveOtpTemplateKey(
        explicitTemplateKey: String? = null,
        purposeOrEvent: String? = null
    ): String? {
        val explicit = explicitTemplateKey?.trim()?.uppercase(Locale.ROOT).orEmpty()
        if (explicit in ALL_OTP_KEYS) return explicit

        val raw = purposeOrEvent?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (raw.isBlank()) return null

        return when {
            raw in setOf("otp_activation", "activation", "activate", "account_activation", "signup", "register") ||
                raw.contains("تفعيل") -> OTP_ACTIVATION

            raw in setOf("otp_password_reset", "password_reset", "reset_password", "forgot_password", "reset") ||
                raw.contains("استعادة") || raw.contains("إعادة تعيين") || raw.contains("كلمة المرور") ->
                OTP_PASSWORD_RESET

            raw in setOf("otp_phone_verification", "phone_verification", "verify_phone", "phone_verify", "verify") ||
                raw.contains("تحقق") && raw.contains("هاتف") || raw.contains("تأكيد") && raw.contains("رقم") ->
                OTP_PHONE_VERIFICATION

            else -> null
        }
    }

    /**
     * Resolves a reward/referral event to one of the 6 confirmed Supabase reward template keys.
     * Returns null if ambiguous — never invents keys or falls back to local templates.
     */
    fun resolveRewardTemplateKey(
        explicitTemplateKey: String? = null,
        rewardType: String? = null,
        messageType: String? = null
    ): String? {
        val explicit = explicitTemplateKey?.trim()?.uppercase(Locale.ROOT).orEmpty()
        if (explicit in ALL_REWARD_KEYS) return explicit

        val typeNorm = messageType?.trim()?.uppercase(Locale.ROOT).orEmpty()
        val rewardNorm = rewardType?.trim()?.lowercase(Locale.ROOT).orEmpty()

        if (typeNorm in setOf("REFERRAL", "REFERRAL_REWARD", "INVITE_REWARD", "REFERRAL_BONUS") ||
            rewardNorm.contains("referral") || rewardNorm.contains("إحالة") ||
            rewardNorm.contains("دعوة") || rewardNorm.contains("invite")
        ) {
            return REFERRAL_REWARD_GRANTED
        }

        return when {
            rewardNorm.contains("point") || rewardNorm.contains("نقط") || rewardNorm.contains("نقاط") ->
                ADMIN_REWARD_POINTS
            rewardNorm.contains("day") || rewardNorm.contains("يوم") || rewardNorm.contains("أيام") || rewardNorm.contains("ايام") ->
                ADMIN_REWARD_DAYS
            rewardNorm.contains("plan") || rewardNorm.contains("باقة") || rewardNorm.contains("اشتراك") ->
                ADMIN_REWARD_PLAN
            rewardNorm.contains("custom") || rewardNorm.contains("مخصص") ->
                ADMIN_REWARD_CUSTOM
            typeNorm in setOf("ADMIN_GRANT", "GRANT", "ADMIN_REWARD", "MANUAL_REWARD", "REWARD_ADMIN", "ADMIN_BONUS") ||
                rewardNorm.contains("grant") || rewardNorm.contains("منح") || rewardNorm.contains("منحة") ->
                ADMIN_GRANT_NOTIFICATION
            else -> null
        }
    }
}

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
    val channel: String = "SMS",
    val isActive: Boolean = true,
    val renderRules: Map<String, Map<String, String>> = emptyMap()
) {
    val isSmsAllowed: Boolean
        get() = MessageTemplatesClient.isSmsChannel(channel)

    val placeholders: List<String> =
        (requiredVars + ReadyMessageCatalog.extractPlaceholders(body) + optionalVars)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()

    fun isRequiredVariable(key: String): Boolean {
        val norm = key.trim().uppercase(Locale.ROOT)
        return requiredVars.any { it.trim().uppercase(Locale.ROOT) == norm }
    }

    fun isOptionalVariable(key: String): Boolean {
        val norm = key.trim().uppercase(Locale.ROOT)
        return optionalVars.any { it.trim().uppercase(Locale.ROOT) == norm } && !isRequiredVariable(key)
    }
}

data class TemplateRenderValidationResult(
    val renderedText: String,
    val missingRequiredVars: List<String>,
    val unfilledOptionalVars: List<String>,
    val remainingPlaceholders: List<String>
) {
    val isValidForSend: Boolean
        get() = renderedText.isNotBlank() &&
            missingRequiredVars.isEmpty() &&
            remainingPlaceholders.isEmpty()
}

/**
 * Utility helper for template variable extraction, explicit alias mapping, rendering, filtering,
 * and SMS segmentation. All hardcoded local Arabic message templates have been removed so Supabase
 * `public.message_templates` is the sole approved source of message texts.
 */
object ReadyMessageCatalog {

    private val placeholderRegex = Regex("\\{([a-zA-Z0-9_]+)\\}")
    // Supabase message_templates uses {{?KEY}}...{{/KEY}} for optional sections.
    private val optionalBlockRegex = Regex(
        """\{\{\?([a-zA-Z0-9_]+)\}\}(.*?)\{\{/\1\}\}""",
        setOf(RegexOption.DOT_MATCHES_ALL)
    )

    private val baseDefinitions: Map<String, ReadyTemplateVariable> = mapOf(
        "OTP_CODE" to ReadyTemplateVariable(
            key = "OTP_CODE",
            labelArabic = "رمز التحقق",
            hintArabic = "مثال: 482910"
        ),
        "EXPIRY_MINUTES" to ReadyTemplateVariable(
            key = "EXPIRY_MINUTES",
            labelArabic = "مدة صلاحية الرمز (بالدقائق)",
            hintArabic = "مثال: 5"
        ),
        "NAME" to ReadyTemplateVariable(
            key = "NAME",
            labelArabic = "اسم المستلم",
            hintArabic = "مثال: أحمد محمد"
        ),
        "PLAN" to ReadyTemplateVariable(
            key = "PLAN",
            labelArabic = "اسم الباقة / الخطة",
            hintArabic = "مثال: الباقة الذهبية"
        ),
        "AMOUNT" to ReadyTemplateVariable(
            key = "AMOUNT",
            labelArabic = "المبلغ",
            hintArabic = "مثال: 5000 ريال"
        ),
        "DATE" to ReadyTemplateVariable(
            key = "DATE",
            labelArabic = "التاريخ",
            hintArabic = "مثال: 2026-12-31"
        ),
        "END_DATE" to ReadyTemplateVariable(
            key = "END_DATE",
            labelArabic = "تاريخ الانتهاء",
            hintArabic = "مثال: 2026-12-31"
        ),
        "DAYS" to ReadyTemplateVariable(
            key = "DAYS",
            labelArabic = "عدد الأيام",
            hintArabic = "مثال: 7"
        ),
        "POINTS" to ReadyTemplateVariable(
            key = "POINTS",
            labelArabic = "عدد النقاط",
            hintArabic = "مثال: 250"
        ),
        "REWARD_TYPE" to ReadyTemplateVariable(
            key = "REWARD_TYPE",
            labelArabic = "نوع المكافأة",
            hintArabic = "مثال: نقاط إحالة"
        ),
        "REWARD_VALUE" to ReadyTemplateVariable(
            key = "REWARD_VALUE",
            labelArabic = "قيمة المكافأة",
            hintArabic = "مثال: 100 نقطة"
        ),
        "REASON" to ReadyTemplateVariable(
            key = "REASON",
            labelArabic = "السبب",
            hintArabic = "مثال: دعوة صديق"
        ),
        "DETAILS" to ReadyTemplateVariable(
            key = "DETAILS",
            labelArabic = "التفاصيل",
            hintArabic = "تفاصيل إضافية"
        )
    )

    // Explicit canonical alias groups bridging app field names <-> Supabase DB variable names.
    private val aliasGroups: List<Set<String>> = listOf(
        setOf("OTP_CODE", "CODE"),
        setOf("EXPIRY_MINUTES", "EXPIRES_IN_MINUTES", "TTL_MINUTES"),
        setOf("NAME", "USER_NAME", "RECIPIENT_NAME", "DISPLAY_NAME", "FULL_NAME"),
        setOf("PLAN", "PLAN_NAME"),
        setOf("END_DATE", "EXPIRY_DATE", "DATE"),
        setOf("DAYS", "DAYS_REMAINING", "DURATION_DAYS"),
        setOf("AMOUNT", "PAYMENT_AMOUNT"),
        setOf("POINTS", "POINTS_COUNT", "REWARD_POINTS"),
        setOf("REWARD_TYPE", "BONUS_TYPE"),
        setOf("REWARD_VALUE", "BONUS_VALUE"),
        setOf("REASON", "REWARD_REASON"),
        setOf("DETAILS", "REWARD_DETAILS", "MESSAGE_DETAILS", "DESCRIPTION")
    )

    val variableDefinitions: Map<String, ReadyTemplateVariable> = buildMap {
        putAll(baseDefinitions)
        // Lowercase aliases matching UI/subscriber helper keys
        put("code", baseDefinitions.getValue("OTP_CODE").copy(key = "code"))
        put("otp_code", baseDefinitions.getValue("OTP_CODE").copy(key = "otp_code"))
        put("expiry_minutes", baseDefinitions.getValue("EXPIRY_MINUTES").copy(key = "expiry_minutes"))
        put("name", baseDefinitions.getValue("NAME").copy(key = "name"))
        put("user_name", baseDefinitions.getValue("NAME").copy(key = "user_name"))
        put("recipient_name", baseDefinitions.getValue("NAME").copy(key = "recipient_name"))
        put("plan", baseDefinitions.getValue("PLAN").copy(key = "plan"))
        put("plan_name", baseDefinitions.getValue("PLAN").copy(key = "plan_name"))
        put("amount", baseDefinitions.getValue("AMOUNT").copy(key = "amount"))
        put("date", baseDefinitions.getValue("DATE").copy(key = "date"))
        put("end_date", baseDefinitions.getValue("END_DATE").copy(key = "end_date"))
        put("days", baseDefinitions.getValue("DAYS").copy(key = "days"))
        put("points", baseDefinitions.getValue("POINTS").copy(key = "points"))
        put("reward_type", baseDefinitions.getValue("REWARD_TYPE").copy(key = "reward_type"))
        put("reward_value", baseDefinitions.getValue("REWARD_VALUE").copy(key = "reward_value"))
        put("reason", baseDefinitions.getValue("REASON").copy(key = "reason"))
        put("details", baseDefinitions.getValue("DETAILS").copy(key = "details"))
    }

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
        variableDefinitions[key]?.let { return it }
        val upper = key.trim().uppercase(Locale.ROOT)
        baseDefinitions[upper]?.let { return it.copy(key = key) }
        val groupMatch = aliasGroups.firstOrNull { upper in it }
        if (groupMatch != null) {
            val canonical = groupMatch.firstNotNullOfOrNull { baseDefinitions[it] }
            if (canonical != null) return canonical.copy(key = key)
        }
        return ReadyTemplateVariable(
            key = key,
            labelArabic = key,
            hintArabic = "أدخل قيمة {$key}"
        )
    }

    /**
     * Resolves a variable value using exact key first, then case-insensitive match,
     * then explicit alias group (e.g. `code` -> `OTP_CODE`, `expiry_minutes` -> `EXPIRY_MINUTES`).
     */
    fun resolveVariableValue(key: String, values: Map<String, String>): String? {
        values[key]?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        val upper = key.trim().uppercase(Locale.ROOT)
        values.entries.firstOrNull { it.key.trim().uppercase(Locale.ROOT) == upper }
            ?.value?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { return it }

        val aliases = aliasGroups.firstOrNull { upper in it } ?: return null
        return values.entries.firstOrNull { entry ->
            entry.key.trim().uppercase(Locale.ROOT) in aliases && entry.value.trim().isNotEmpty()
        }?.value?.trim()
    }

    fun renderTemplate(body: String, values: Map<String, String>): String {
        val normalizedBody = body
            .replace("\r\n", "\n")
            .replace("\r", "\n")

        // Remove optional blocks with empty values, or unwrap them when a value is present.
        val withoutOptionalBlocks = optionalBlockRegex.replace(normalizedBody) { match ->
            val key = match.groupValues[1]
            if (resolveVariableValue(key, values).isNullOrBlank()) {
                ""
            } else {
                match.groupValues[2]
            }
        }

        return placeholderRegex.replace(withoutOptionalBlocks) { match ->
            val key = match.groupValues[1]
            resolveVariableValue(key, values) ?: match.value
        }
    }

    /**
     * Renders a DB template while strictly checking `required_vars` and `optional_vars`.
     * - Missing required variables ALWAYS fail validation (`isValidForSend == false`).
     * - Any remaining raw `{VAR}` token in the rendered SMS body also fails validation so
     *   no unreplaced placeholder ever reaches a recipient phone.
     */
    private fun applyRenderRules(
        template: ReadyMessageTemplate,
        values: Map<String, String>
    ): Map<String, String> {
        if (template.renderRules.isEmpty()) return values

        val resolved = values.toMutableMap()
        template.renderRules.forEach { (rawKey, rules) ->
            val key = rawKey.trim()
            val rawValue = resolveVariableValue(key, values) ?: return@forEach
            val mappedValue = rules[rawValue]
                ?: rules["default"]?.replace("{$key}", rawValue)
            if (!mappedValue.isNullOrBlank()) {
                resolved[key] = mappedValue
            }
        }
        return resolved
    }

    fun renderAndValidate(
        template: ReadyMessageTemplate,
        values: Map<String, String>
    ): TemplateRenderValidationResult {
        val resolvedValues = applyRenderRules(template, values)
        val rendered = renderTemplate(template.body, resolvedValues)
        val missingRequired = template.requiredVars.filter { reqVar ->
            resolveVariableValue(reqVar, values).isNullOrBlank()
        }.distinct()
        val unfilledOptional = template.optionalVars.filter { optVar ->
            !template.isRequiredVariable(optVar) &&
                resolveVariableValue(optVar, values).isNullOrBlank()
        }.distinct()
        val remaining = extractPlaceholders(rendered)
        return TemplateRenderValidationResult(
            renderedText = rendered,
            missingRequiredVars = missingRequired,
            unfilledOptionalVars = unfilledOptional,
            remainingPlaceholders = remaining
        )
    }

    /**
     * Copies canonical subscriber/app values into every matching key present in `placeholders`
     * (supporting both lowercase app names and uppercase Supabase DB names).
     */
    fun populateMatchingAliases(
        placeholders: List<String>,
        canonicalValues: Map<String, String>,
        existingValues: Map<String, String>,
        previousCanonicalValues: Map<String, String> = emptyMap()
    ): Map<String, String> {
        val updated = existingValues.toMutableMap()
        val targetKeys = (placeholders + canonicalValues.keys).distinct()
        for (key in targetKeys) {
            val upper = key.trim().uppercase(Locale.ROOT)
            val newVal = resolveVariableValue(key, canonicalValues) ?: continue
            val prevVal = resolveVariableValue(key, previousCanonicalValues)
            val currentVal = updated[key]?.trim().orEmpty()
            val shouldOverwrite = currentVal.isEmpty() || (prevVal != null && currentVal == prevVal)
            if (shouldOverwrite) {
                val matchesExactOrAlias = canonicalValues.keys.any { cKey ->
                    val cUpper = cKey.trim().uppercase(Locale.ROOT)
                    cUpper == upper || aliasGroups.any { upper in it && cUpper in it }
                }
                if (matchesExactOrAlias && key in placeholders) {
                    updated[key] = newVal
                }
            }
        }
        // Keep canonical lowercase keys synced as well when empty or unchanged
        canonicalValues.forEach { (k, v) ->
            val current = updated[k]?.trim().orEmpty()
            val prev = previousCanonicalValues[k]?.trim()
            if (v.isNotBlank() && (current.isEmpty() || (prev != null && current == prev))) {
                updated[k] = v.trim()
            }
        }
        return updated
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
