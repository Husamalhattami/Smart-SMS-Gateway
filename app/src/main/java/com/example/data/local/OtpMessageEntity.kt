package com.example.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

enum class SmsMessageType {
    OTP,
    REWARD,
    INVITATION,
    REFERRAL,
    ADMIN_REWARD,
    SUBSCRIPTION,
    SECURITY,
    ADMIN,
    RENEWAL,
    CAMPAIGN
}

enum class SmsSourceQueue {
    OTP_REQUESTS,
    REWARD_SMS_REQUESTS
}

@Entity(
    tableName = "otp_messages",
    indices = [
        Index(value = ["remoteId"], unique = true),
        Index(value = ["status", "nextRetryAt"]),
        Index(value = ["createdAt"]),
        Index(value = ["campaignId", "phoneNormalized"], unique = true)
    ]
)
data class OtpMessageEntity(
    @PrimaryKey val id: String,
    val remoteId: String? = null,
    val phoneRaw: String,
    val phoneNormalized: String,
    val otpCode: String,
    val messageBody: String,
    val status: OtpStatus = OtpStatus.PENDING,
    val retryCount: Int = 0,
    val maxRetries: Int = 3,
    val lastError: String? = null,
    val simSubscriptionId: Int = -1,
    val simLabel: String? = null,
    val smsDispatched: Boolean = false,
    val isTestMessage: Boolean = false,
    val syncedToSupabase: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val sentAt: Long? = null,
    val deliveredAt: Long? = null,
    val nextRetryAt: Long? = null,
    val messageType: String = SmsMessageType.OTP.name,
    val campaignId: String? = null,
    val recipientName: String? = null,
    val sourceQueue: String = SmsSourceQueue.OTP_REQUESTS.name,
    val remoteRequestId: String? = null,
    val externalMessageId: String? = null,
    val attemptId: String? = null,
    val attemptStartedAt: Long? = null,
    val isUncertainOutcome: Boolean = false,
    val templateKey: String? = null,
    val templateVersion: Int? = null,
    val providerMessageId: String? = null
)

data class MessageCounts(
    val sentCount: Int = 0,
    val pendingCount: Int = 0,
    val failedCount: Int = 0
)
