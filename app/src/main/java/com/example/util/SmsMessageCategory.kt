package com.example.util

import com.example.data.local.SmsMessageType
import java.util.Locale

data class MessageCategoryPresentation(
    val code: String,
    val labelArabic: String
)

object SmsMessageCategoryResolver {

    val REWARD_QUEUE_TYPES = setOf(
        SmsMessageType.REWARD.name,
        SmsMessageType.INVITATION.name,
        SmsMessageType.REFERRAL.name,
        SmsMessageType.ADMIN_REWARD.name,
        SmsMessageType.SUBSCRIPTION.name,
        SmsMessageType.SECURITY.name,
        SmsMessageType.ADMIN.name
    )

    fun resolveType(
        rawType: String?,
        rewardType: String? = null,
        messageBody: String? = null
    ): String {
        val fromRaw = mapExplicitToken(rawType)
        if (fromRaw != null) return fromRaw

        val fromRewardType = mapExplicitToken(rewardType) ?: inferFromKeywords(rewardType)
        if (fromRewardType != null) return fromRewardType

        val fromBody = inferFromKeywords(messageBody)
        if (fromBody != null) return fromBody

        return SmsMessageType.REWARD.name
    }

    fun resolvePresentation(
        messageType: String?,
        rewardType: String? = null,
        messageBody: String? = null
    ): MessageCategoryPresentation {
        val normalized = messageType?.trim()?.uppercase(Locale.ROOT).orEmpty()
        return when (normalized) {
            SmsMessageType.OTP.name -> MessageCategoryPresentation("OTP", "رمز تحقق")
            SmsMessageType.INVITATION.name -> MessageCategoryPresentation("INVITATION", "دعوة")
            SmsMessageType.REFERRAL.name -> MessageCategoryPresentation("REFERRAL", "مكافأة إحالة")
            SmsMessageType.ADMIN_REWARD.name -> MessageCategoryPresentation("ADMIN_REWARD", "مكافأة إدارية")
            SmsMessageType.SUBSCRIPTION.name -> MessageCategoryPresentation("SUBSCRIPTION", "اشتراك")
            SmsMessageType.SECURITY.name -> MessageCategoryPresentation("SECURITY", "تنبيه أمني")
            SmsMessageType.ADMIN.name -> MessageCategoryPresentation("ADMIN", "رسالة إدارية")
            SmsMessageType.RENEWAL.name -> MessageCategoryPresentation("SUBSCRIPTION", "اشتراك")
            SmsMessageType.CAMPAIGN.name -> MessageCategoryPresentation("ADMIN", "رسالة إدارية")
            else -> {
                val inferred = resolveType(normalized.takeIf { it != SmsMessageType.REWARD.name }, rewardType, messageBody)
                if (inferred != SmsMessageType.REWARD.name) {
                    resolvePresentation(inferred)
                } else {
                    MessageCategoryPresentation("REWARD", "مكافأة")
                }
            }
        }
    }

    private fun mapExplicitToken(raw: String?): String? {
        val token = raw?.trim()?.uppercase(Locale.ROOT)?.replace('-', '_')?.replace(' ', '_')
            ?.takeIf { it.isNotEmpty() } ?: return null
        return when (token) {
            "OTP", "VERIFICATION", "VERIFY", "CODE" -> SmsMessageType.OTP.name
            "INVITATION", "INVITE" -> SmsMessageType.INVITATION.name
            "REFERRAL", "REFERRAL_REWARD", "INVITE_REWARD", "REFERRAL_BONUS" -> SmsMessageType.REFERRAL.name
            "ADMIN_REWARD", "MANUAL_REWARD", "REWARD_ADMIN", "ADMIN_BONUS", "BONUS" -> SmsMessageType.ADMIN_REWARD.name
            "SUBSCRIPTION", "SUBSCRIPTION_ACTIVATION", "ACTIVATION", "RENEWAL", "PLAN_ACTIVATION" -> SmsMessageType.SUBSCRIPTION.name
            "SECURITY", "SECURITY_ALERT", "AUTH_ALERT", "ALERT" -> SmsMessageType.SECURITY.name
            "ADMIN", "ADMIN_MESSAGE", "ADMIN_NOTICE", "SYSTEM_ADMIN" -> SmsMessageType.ADMIN.name
            else -> null
        }
    }

    private fun inferFromKeywords(text: String?): String? {
        val t = text?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val lower = t.lowercase(Locale.ROOT)
        return when {
            lower.contains("تنبيه أمني") || lower.contains("أمني") || lower.contains("محاولة دخول") ->
                SmsMessageType.SECURITY.name
            lower.contains("مكافأة إحالة") || lower.contains("إحالة") || lower.contains("احالة") ->
                SmsMessageType.REFERRAL.name
            lower.contains("مكافأة إدارية") || lower.contains("مكافأة ادارية") || lower.contains("إدارة التطبيق") ->
                SmsMessageType.ADMIN_REWARD.name
            lower.contains("دعوة") || lower.contains("مدعو") || lower.contains("انضم إلينا") ->
                SmsMessageType.INVITATION.name
            lower.contains("تفعيل اشتراك") || lower.contains("تجديد اشتراك") || lower.contains("اشتراكك") || lower.contains("اشتراك") ->
                SmsMessageType.SUBSCRIPTION.name
            lower.contains("رسالة إدارية") || lower.contains("رسالة ادارية") || lower.contains("إشعار إداري") ->
                SmsMessageType.ADMIN.name
            else -> null
        }
    }
}
