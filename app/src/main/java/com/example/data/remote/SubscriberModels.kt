package com.example.data.remote

import com.example.util.PhoneNormalizationResult
import com.example.util.PhoneNumberNormalizer
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToInt

enum class SubscriptionStatus(val labelArabic: String) {
    ACTIVE("نشط"),
    EXPIRING_SOON("قريب الانتهاء"),
    EXPIRED("منتهي")
}

data class SubscriberInfo(
    val id: String,
    val name: String,
    val phoneRaw: String,
    val phoneNormalized: String?,
    val planName: String,
    val startDateMillis: Long?,
    val endDateMillis: Long?,
    val startDateFormatted: String,
    val endDateFormatted: String,
    val daysRemaining: Int?,
    val status: SubscriptionStatus,
    val remoteOptOut: Boolean = false,
    val localOptOut: Boolean = false
) {
    val isOptedOut: Boolean
        get() = remoteOptOut || localOptOut
}

data class SubscriberStats(
    val total: Int = 0,
    val active: Int = 0,
    val expiringSoon: Int = 0,
    val expired: Int = 0
)

object SubscriptionDateParser {

    private val dateFormats = listOf(
        "yyyy-MM-dd'T'HH:mm:ss.SSSSSSXXX",
        "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
        "yyyy-MM-dd'T'HH:mm:ssXXX",
        "yyyy-MM-dd'T'HH:mm:ss.SSSSSS'Z'",
        "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
        "yyyy-MM-dd'T'HH:mm:ss'Z'",
        "yyyy-MM-dd'T'HH:mm:ss",
        "yyyy-MM-dd HH:mm:ss",
        "yyyy-MM-dd"
    )

    fun parseToMillis(raw: Any?): Long? {
        if (raw == null) return null
        if (raw is Number) {
            val v = raw.toLong()
            return if (v < 10_000_000_000L) v * 1000L else v
        }
        val text = raw.toString().trim()
        if (text.isBlank() || text.equals("null", ignoreCase = true)) return null

        // Numeric string epoch
        text.toLongOrNull()?.let { v ->
            return if (v < 10_000_000_000L) v * 1000L else v
        }

        // Normalize "+00:00" or "+00" at end if needed
        val normalized = if (text.endsWith("+00")) "${text}:00" else text

        for (pattern in dateFormats) {
            try {
                val sdf = SimpleDateFormat(pattern, Locale.US)
                if (pattern.endsWith("'Z'")) {
                    sdf.timeZone = TimeZone.getTimeZone("UTC")
                }
                val parsed = sdf.parse(normalized)
                if (parsed != null) return parsed.time
            } catch (_: Exception) {
                // try next pattern
            }
        }
        return null
    }

    fun formatDateArabic(millis: Long?): String {
        if (millis == null) return "غير محدد"
        return SimpleDateFormat("yyyy/MM/dd", Locale.US).format(Date(millis))
    }

    fun calculateDaysRemaining(endDateMillis: Long?, nowMillis: Long): Int? {
        if (endDateMillis == null) return null
        val todayStart = startOfDayMillis(nowMillis)
        val endStart = startOfDayMillis(endDateMillis)
        val diff = endStart - todayStart
        return (diff.toDouble() / 86_400_000.0).roundToInt()
    }

    fun resolveStatus(
        daysRemaining: Int?,
        remoteStatusHint: String?
    ): SubscriptionStatus {
        val hint = remoteStatusHint?.lowercase().orEmpty()
        if (daysRemaining != null) {
            return when {
                daysRemaining < 0 -> SubscriptionStatus.EXPIRED
                daysRemaining <= 15 -> SubscriptionStatus.EXPIRING_SOON
                else -> SubscriptionStatus.ACTIVE
            }
        }
        return when {
            hint.contains("expir") || hint.contains("cancel") || hint.contains("منته") ->
                SubscriptionStatus.EXPIRED
            hint.contains("soon") || hint.contains("قريب") ->
                SubscriptionStatus.EXPIRING_SOON
            else -> SubscriptionStatus.ACTIVE
        }
    }

    private fun startOfDayMillis(millis: Long): Long {
        val cal = Calendar.getInstance()
        cal.timeInMillis = millis
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }

    fun fromRawRow(
        row: Map<String, Any?>,
        nameCol: String,
        phoneCol: String,
        planCol: String,
        startCol: String,
        endCol: String,
        optOutCol: String,
        nowMillis: Long
    ): SubscriberInfo? {
        val id = row["id"]?.let { normalizeId(it) }
            ?: row["user_id"]?.let { normalizeId(it) }
            ?: return null

        val name = resolveString(row, listOf(nameCol, "full_name", "name", "username", "display_name"))
            .ifBlank { "مشترك #$id" }

        val phoneRaw = resolveString(row, listOf(phoneCol, "phone", "phone_number", "mobile", "whatsapp"))
        val normalizedPhone = when (val norm = PhoneNumberNormalizer.normalize(phoneRaw)) {
            is PhoneNormalizationResult.Valid -> norm.e164
            is PhoneNormalizationResult.Invalid -> null
        }

        val planName = resolvePlanName(row, planCol).ifBlank { "الباقة القياسية" }

        val startMillis = resolveAny(row, listOf(startCol, "subscription_start", "start_date", "created_at"))
            ?.let { parseToMillis(it) }
        val endMillis = resolveAny(row, listOf(endCol, "subscription_end", "expires_at", "end_date", "expiry_date"))
            ?.let { parseToMillis(it) }

        val daysRemaining = calculateDaysRemaining(endMillis, nowMillis)
        val statusHint = resolveString(row, listOf("status", "subscription_status", "state"))
        val status = resolveStatus(daysRemaining, statusHint)

        val remoteOptOut = resolveBoolean(
            row,
            listOf(optOutCol, "marketing_opt_out", "sms_opt_out", "unsubscribed")
        )

        return SubscriberInfo(
            id = id,
            name = name,
            phoneRaw = phoneRaw,
            phoneNormalized = normalizedPhone,
            planName = planName,
            startDateMillis = startMillis,
            endDateMillis = endMillis,
            startDateFormatted = formatDateArabic(startMillis),
            endDateFormatted = formatDateArabic(endMillis),
            daysRemaining = daysRemaining,
            status = status,
            remoteOptOut = remoteOptOut
        )
    }

    fun renderSubscriberMessage(template: String, subscriber: SubscriberInfo): String {
        val daysText = when {
            subscriber.daysRemaining == null -> "غير محدد"
            subscriber.daysRemaining < 0 -> "0"
            else -> subscriber.daysRemaining.toString()
        }
        return template
            .replace("{name}", subscriber.name)
            .replace("{plan}", subscriber.planName)
            .replace("{end_date}", subscriber.endDateFormatted)
            .replace("{days}", daysText)
    }

    private fun resolveAny(row: Map<String, Any?>, candidates: List<String>): Any? {
        for (key in candidates) {
            if (key.isBlank()) continue
            val value = row[key]
            if (value != null && value.toString().isNotBlank() && !value.toString().equals("null", true)) {
                return value
            }
        }
        return null
    }

    private fun resolveString(row: Map<String, Any?>, candidates: List<String>): String {
        return resolveAny(row, candidates)?.toString()?.trim().orEmpty()
    }

    @Suppress("UNCHECKED_CAST")
    private fun resolvePlanName(row: Map<String, Any?>, planCol: String): String {
        val direct = resolveString(row, listOf(planCol, "plan_name", "package_name", "plan_type", "plan", "tier"))
        if (direct.isNotBlank()) return direct
        // Support joined Supabase foreign tables like plans(name) or packages(title)
        val nestedPlan = row["plans"] as? Map<String, Any?> ?: row["packages"] as? Map<String, Any?>
        if (nestedPlan != null) {
            return resolveString(nestedPlan, listOf("name", "title", "plan_name"))
        }
        return ""
    }

    private fun resolveBoolean(row: Map<String, Any?>, candidates: List<String>): Boolean {
        val raw = resolveAny(row, candidates) ?: return false
        return when (raw) {
            is Boolean -> raw
            is Number -> raw.toInt() != 0
            else -> raw.toString().trim().lowercase() in setOf("true", "1", "yes", "t")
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
}
