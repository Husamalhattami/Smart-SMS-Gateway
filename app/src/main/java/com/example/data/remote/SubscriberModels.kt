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
    EXPIRED("منتهي"),
    NO_SUBSCRIPTION("بدون اشتراك")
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
    val localOptOut: Boolean = false,
    val phoneVerified: Boolean = true,
    val phoneVerificationKnown: Boolean = false,
    val phoneSource: String? = null,
    val remoteStatusRaw: String? = null,
    val activeSubscriptionId: String? = null,
    val subscriptionCount: Int = 0
) {
    val isOptedOut: Boolean
        get() = remoteOptOut || localOptOut

    val hasValidPhone: Boolean
        get() = phoneNormalized != null

    val isPhoneConfirmedForSms: Boolean
        get() = hasValidPhone && (!phoneVerificationKnown || phoneVerified)

    val canReceiveSms: Boolean
        get() = isPhoneConfirmedForSms && !isOptedOut

    val smsBlockReason: String?
        get() = when {
            isOptedOut -> "ألغى استقبال الرسائل التسويقية"
            phoneRaw.contains('@') -> "لا يمكن استخدام البريد الإلكتروني كرقم هاتف"
            phoneNormalized == null -> "لا يوجد رقم هاتف صالح"
            phoneVerificationKnown && !phoneVerified -> "رقم الهاتف غير مؤكد في الحساب"
            else -> null
        }
}

data class SubscriberFetchResult(
    val subscribers: List<SubscriberInfo>,
    val profilesCount: Int,
    val subscriptionsCount: Int,
    val plansCount: Int,
    val remoteOptOuts: Set<String>,
    val crossDeviceCoordinatorReady: Boolean
)

data class SubscriberStats(
    val total: Int = 0,
    val active: Int = 0,
    val expiringSoon: Int = 0,
    val expired: Int = 0,
    val noSubscription: Int = 0
)

private data class ResolvedSubscription(
    val subscriptionId: String?,
    val planName: String,
    val startDateMillis: Long?,
    val endDateMillis: Long?,
    val daysRemaining: Int?,
    val status: SubscriptionStatus,
    val statusHint: String?,
    val remoteOptOut: Boolean
)

object SubscriptionDateParser {

    private val emailColumnNames = setOf(
        "email", "user_email", "mail", "contact_email", "e_mail", "auth_email"
    )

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

        text.toLongOrNull()?.let { v ->
            return if (v < 10_000_000_000L) v * 1000L else v
        }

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
        remoteStatusHint: String?,
        hasSubscription: Boolean = true
    ): SubscriptionStatus {
        if (!hasSubscription) return SubscriptionStatus.NO_SUBSCRIPTION

        val hint = remoteStatusHint?.trim()?.lowercase().orEmpty()

        // Explicit cancellation / suspension / inactive / past_due / expired status wins over future end date
        val explicitlyEnded = hint in setOf(
            "expired", "cancelled", "canceled", "inactive", "suspended", "revoked", "past_due",
            "منتهي", "منته", "ملغي", "موقوف"
        ) || (hint.contains("cancel") || hint.contains("revok") || hint.contains("suspend") ||
            hint.contains("ملغ") || hint.contains("موقف") || hint.contains("منته") ||
            (hint.contains("expir") && !hint.contains("expiring")))
        if (explicitlyEnded) return SubscriptionStatus.EXPIRED

        if (daysRemaining != null) {
            return when {
                daysRemaining < 0 -> SubscriptionStatus.EXPIRED
                daysRemaining <= 15 -> SubscriptionStatus.EXPIRING_SOON
                else -> SubscriptionStatus.ACTIVE
            }
        }

        return when {
            hint.contains("soon") || hint.contains("expiring") || hint.contains("قريب") ->
                SubscriptionStatus.EXPIRING_SOON
            hint == "pending" || hint == "unpaid" || hint == "none" ->
                SubscriptionStatus.NO_SUBSCRIPTION
            hint.contains("active") || hint.contains("trial") || hint.contains("paid") || hint.contains("نشط") ->
                SubscriptionStatus.ACTIVE
            else -> SubscriptionStatus.ACTIVE
        }
    }

    private fun statusPriority(status: SubscriptionStatus): Int = when (status) {
        SubscriptionStatus.ACTIVE -> 3
        SubscriptionStatus.EXPIRING_SOON -> 2
        SubscriptionStatus.EXPIRED -> 1
        SubscriptionStatus.NO_SUBSCRIPTION -> 0
    }

    /**
     * Merges the three real Supabase tables:
     * - `profiles` (`id`, `display_name`, phone column, opt-out column)
     * - `subscriptions` (`user_id` -> `profiles.id`, `plan_id` -> `subscription_plans.id`, status, start/end dates)
     * - `subscription_plans` (`id`, name/title)
     *
     * Deduplicates so each user appears strictly ONCE, selecting the most relevant subscription
     * when a user has multiple rows in `subscriptions`.
     */
    fun mergeTables(
        profiles: List<Map<String, Any?>>,
        subscriptions: List<Map<String, Any?>>,
        plans: List<Map<String, Any?>>,
        remoteOptOutPhones: Set<String> = emptySet(),
        nameCol: String = "display_name",
        phoneCol: String = "phone",
        planNameCol: String = "name",
        startCol: String = "starts_at",
        endCol: String = "ends_at",
        statusCol: String = "status",
        optOutCol: String = "marketing_opt_out",
        nowMillis: Long = System.currentTimeMillis()
    ): List<SubscriberInfo> {
        val plansById = buildMap<String, Map<String, Any?>> {
            for (plan in plans) {
                val planId = plan["id"]?.let { normalizeId(it) } ?: continue
                put(planId, plan)
            }
        }

        val subscriptionsByUserId = mutableMapOf<String, MutableList<Map<String, Any?>>>()
        for (sub in subscriptions) {
            val userId = resolveAny(sub, listOf("user_id", "profile_id"))?.let { normalizeId(it) }
                ?: continue
            subscriptionsByUserId.getOrPut(userId) { mutableListOf() }.add(sub)
        }

        val results = mutableListOf<SubscriberInfo>()
        val processedUserIds = mutableSetOf<String>()

        for (profile in profiles) {
            val userId = profile["id"]?.let { normalizeId(it) } ?: continue
            if (!processedUserIds.add(userId)) continue

            val userSubs = subscriptionsByUserId[userId].orEmpty()
            val bestSubPair = pickBestSubscription(
                userSubs = userSubs,
                plansById = plansById,
                planNameCol = planNameCol,
                startCol = startCol,
                endCol = endCol,
                statusCol = statusCol,
                optOutCol = optOutCol,
                nowMillis = nowMillis
            )

            results.add(
                buildSubscriberInfo(
                    userId = userId,
                    profile = profile,
                    selectedSubRow = bestSubPair?.first,
                    resolvedSub = bestSubPair?.second,
                    subscriptionCount = userSubs.size,
                    remoteOptOutPhones = remoteOptOutPhones,
                    nameCol = nameCol,
                    phoneCol = phoneCol,
                    optOutCol = optOutCol
                )
            )
        }

        // Also handle any subscription whose user_id isn't in the returned profiles list (deduplicated)
        for ((userId, userSubs) in subscriptionsByUserId) {
            if (!processedUserIds.add(userId)) continue
            val bestSubPair = pickBestSubscription(
                userSubs = userSubs,
                plansById = plansById,
                planNameCol = planNameCol,
                startCol = startCol,
                endCol = endCol,
                statusCol = statusCol,
                optOutCol = optOutCol,
                nowMillis = nowMillis
            )
            results.add(
                buildSubscriberInfo(
                    userId = userId,
                    profile = null,
                    selectedSubRow = bestSubPair?.first,
                    resolvedSub = bestSubPair?.second,
                    subscriptionCount = userSubs.size,
                    remoteOptOutPhones = remoteOptOutPhones,
                    nameCol = nameCol,
                    phoneCol = phoneCol,
                    optOutCol = optOutCol
                )
            )
        }

        return results.sortedWith(
            compareByDescending<SubscriberInfo> { statusPriority(it.status) }
                .thenBy { it.daysRemaining ?: Int.MAX_VALUE }
                .thenBy { it.name.lowercase(Locale.ROOT) }
        )
    }

    private fun pickBestSubscription(
        userSubs: List<Map<String, Any?>>,
        plansById: Map<String, Map<String, Any?>>,
        planNameCol: String,
        startCol: String,
        endCol: String,
        statusCol: String,
        optOutCol: String,
        nowMillis: Long
    ): Pair<Map<String, Any?>, ResolvedSubscription>? {
        if (userSubs.isEmpty()) return null

        val evaluated = userSubs.map { sub ->
            val subId = sub["id"]?.let { normalizeId(it) }
            val planId = resolveAny(sub, listOf("plan_id", "subscription_plan_id"))?.let { normalizeId(it) }
            val planRow = planId?.let { plansById[it] }
            val planName = resolvePlanNameFromJoin(sub, planRow, planNameCol)

            val startMillis = resolveAny(
                sub,
                listOf(startCol, "starts_at", "start_date", "started_at", "subscription_start", "current_period_start", "created_at")
            )?.let { parseToMillis(it) }

            val endMillis = resolveAny(
                sub,
                listOf(endCol, "ends_at", "end_date", "expires_at", "subscription_end", "expiry_date", "current_period_end")
            )?.let { parseToMillis(it) }

            val daysRemaining = calculateDaysRemaining(endMillis, nowMillis)
            val statusHint = resolveString(sub, listOf(statusCol, "status", "subscription_status", "state"))
            val status = resolveStatus(
                daysRemaining = daysRemaining,
                remoteStatusHint = statusHint,
                hasSubscription = true
            )
            val subOptOut = resolveBoolean(sub, listOf(optOutCol, "marketing_opt_out", "sms_opt_out", "unsubscribed"))

            sub to ResolvedSubscription(
                subscriptionId = subId,
                planName = planName,
                startDateMillis = startMillis,
                endDateMillis = endMillis,
                daysRemaining = daysRemaining,
                status = status,
                statusHint = statusHint.ifBlank { null },
                remoteOptOut = subOptOut
            )
        }

        return evaluated.maxWithOrNull(
            compareBy<Pair<Map<String, Any?>, ResolvedSubscription>> { statusPriority(it.second.status) }
                .thenBy { it.second.endDateMillis ?: Long.MIN_VALUE }
                .thenBy { it.second.startDateMillis ?: Long.MIN_VALUE }
        )
    }

    private fun buildSubscriberInfo(
        userId: String,
        profile: Map<String, Any?>?,
        selectedSubRow: Map<String, Any?>?,
        resolvedSub: ResolvedSubscription?,
        subscriptionCount: Int,
        remoteOptOutPhones: Set<String>,
        nameCol: String,
        phoneCol: String,
        optOutCol: String
    ): SubscriberInfo {
        val name = (profile?.let {
            resolveString(it, listOf(nameCol, "display_name", "full_name", "name", "username"))
        }?.takeIf { it.isNotBlank() && !it.contains('@') })
            ?: (selectedSubRow?.let {
                resolveString(it, listOf(nameCol, "display_name", "full_name", "name"))
            }?.takeIf { it.isNotBlank() && !it.contains('@') })
            ?: "مشترك #${userId.take(8)}"

        val phoneResult = resolvePhoneStrict(profile, selectedSubRow, phoneCol)
        val normalizedPhone = when (val norm = PhoneNumberNormalizer.normalize(phoneResult.rawPhone)) {
            is PhoneNormalizationResult.Valid -> norm.e164
            is PhoneNormalizationResult.Invalid -> null
        }

        val verificationInfo = resolvePhoneVerification(
            row = when {
                phoneResult.source?.startsWith("profiles.") == true -> profile
                phoneResult.source?.startsWith("subscriptions.") == true -> selectedSubRow
                else -> profile ?: selectedSubRow
            }
        )

        val profileOptOut = profile?.let {
            resolveBoolean(it, listOf(optOutCol, "marketing_opt_out", "sms_opt_out", "unsubscribed"))
        } ?: false
        val remotePhoneOptOut = normalizedPhone != null && normalizedPhone in remoteOptOutPhones
        val remoteOptOut = profileOptOut || (resolvedSub?.remoteOptOut == true) || remotePhoneOptOut

        val planName = resolvedSub?.planName?.ifBlank { "باقة غير محددة" } ?: "بدون اشتراك"
        val status = resolvedSub?.status ?: SubscriptionStatus.NO_SUBSCRIPTION

        return SubscriberInfo(
            id = userId,
            name = name,
            phoneRaw = phoneResult.rawPhone,
            phoneNormalized = normalizedPhone,
            planName = planName,
            startDateMillis = resolvedSub?.startDateMillis,
            endDateMillis = resolvedSub?.endDateMillis,
            startDateFormatted = formatDateArabic(resolvedSub?.startDateMillis),
            endDateFormatted = formatDateArabic(resolvedSub?.endDateMillis),
            daysRemaining = resolvedSub?.daysRemaining,
            status = status,
            remoteOptOut = remoteOptOut,
            phoneVerified = verificationInfo.first,
            phoneVerificationKnown = verificationInfo.second,
            phoneSource = phoneResult.source,
            remoteStatusRaw = resolvedSub?.statusHint,
            activeSubscriptionId = resolvedSub?.subscriptionId,
            subscriptionCount = subscriptionCount
        )
    }

    private data class PhoneResolution(val rawPhone: String, val source: String?)

    /**
     * Resolves phone strictly from phone-like columns and NEVER treats an email column
     * or email-formatted string (containing '@') as a phone number.
     */
    private fun resolvePhoneStrict(
        profile: Map<String, Any?>?,
        subscription: Map<String, Any?>?,
        configuredPhoneCol: String
    ): PhoneResolution {
        val candidateCols = buildList {
            if (configuredPhoneCol.isNotBlank() && configuredPhoneCol.lowercase() !in emailColumnNames) {
                add(configuredPhoneCol)
            }
            addAll(listOf("phone", "phone_number", "mobile", "mobile_number", "whatsapp", "contact_phone", "tel"))
        }.distinct()

        if (profile != null) {
            for (col in candidateCols) {
                val valStr = profile[col]?.toString()?.trim().orEmpty()
                if (valStr.isBlank() || valStr.equals("null", true)) continue
                if (valStr.contains('@')) continue
                return PhoneResolution(valStr, "profiles.$col")
            }
        }
        if (subscription != null) {
            for (col in candidateCols) {
                val valStr = subscription[col]?.toString()?.trim().orEmpty()
                if (valStr.isBlank() || valStr.equals("null", true)) continue
                if (valStr.contains('@')) continue
                return PhoneResolution(valStr, "subscriptions.$col")
            }
        }
        return PhoneResolution("", null)
    }

    /**
     * Checks whether the Supabase record carries explicit phone verification fields.
     * Returns Pair(isVerified, hasExplicitVerificationField).
     */
    private fun resolvePhoneVerification(row: Map<String, Any?>?): Pair<Boolean, Boolean> {
        if (row == null) return true to false
        val boolFields = listOf("phone_verified", "is_phone_verified", "phone_confirmed", "is_verified")
        for (field in boolFields) {
            if (row.containsKey(field)) {
                val raw = row[field]
                if (raw == null) return false to true
                val verified = when (raw) {
                    is Boolean -> raw
                    is Number -> raw.toInt() != 0
                    else -> raw.toString().trim().lowercase() in setOf("true", "1", "yes", "t")
                }
                return verified to true
            }
        }
        val timestampFields = listOf("phone_confirmed_at", "phone_verified_at")
        for (field in timestampFields) {
            if (row.containsKey(field)) {
                val raw = row[field]?.toString()?.trim().orEmpty()
                val verified = raw.isNotBlank() && !raw.equals("null", ignoreCase = true)
                return verified to true
            }
        }
        return true to false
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

    private fun startOfDayMillis(millis: Long): Long {
        val cal = Calendar.getInstance()
        cal.timeInMillis = millis
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal.timeInMillis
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
    private fun resolvePlanNameFromJoin(
        subRow: Map<String, Any?>,
        planRow: Map<String, Any?>?,
        planNameCol: String
    ): String {
        if (planRow != null) {
            val joined = resolveString(
                planRow,
                listOf(planNameCol, "name", "name_ar", "title", "title_ar", "label", "plan_name")
            )
            if (joined.isNotBlank()) return joined
        }
        // Fallback if PostgREST ever embedded subscription_plans inside subRow
        val embedded = subRow["subscription_plans"] as? Map<String, Any?>
            ?: subRow["plans"] as? Map<String, Any?>
        if (embedded != null) {
            val embName = resolveString(
                embedded,
                listOf(planNameCol, "name", "name_ar", "title", "title_ar", "plan_name")
            )
            if (embName.isNotBlank()) return embName
        }
        val direct = resolveString(subRow, listOf("plan_name", "package_name", "plan_type", "tier"))
        return direct.ifBlank { "باقة غير محددة" }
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
