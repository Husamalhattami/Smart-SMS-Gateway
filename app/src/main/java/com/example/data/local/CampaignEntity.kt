package com.example.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

enum class CampaignCategory(val labelArabic: String) {
    RENEWAL("تنبيه تجديد"),
    DISCOUNT("تخفيضات"),
    OFFER("عروض"),
    NEW_PLAN("باقات جديدة"),
    FEATURES("مميزات وتحديثات")
}

@Entity(tableName = "campaigns")
data class CampaignEntity(
    @PrimaryKey val id: String,
    val title: String,
    val messageBody: String,
    val category: String,
    val targetAudienceLabel: String,
    val totalRecipients: Int,
    val skippedOptOutCount: Int = 0,
    val skippedDuplicateOrInvalidCount: Int = 0,
    val createdAt: Long = System.currentTimeMillis()
)

data class CampaignSummaryRow(
    val id: String,
    val title: String,
    val messageBody: String,
    val category: String,
    val targetAudienceLabel: String,
    val totalRecipients: Int,
    val skippedOptOutCount: Int,
    val skippedDuplicateOrInvalidCount: Int,
    val createdAt: Long,
    val sentCount: Int,
    val pendingCount: Int,
    val failedCount: Int
)

@Entity(tableName = "sms_opt_outs")
data class OptOutEntity(
    @PrimaryKey val phoneNormalized: String,
    val subscriberName: String,
    val reason: String? = null,
    val optedOutAt: Long = System.currentTimeMillis()
)
