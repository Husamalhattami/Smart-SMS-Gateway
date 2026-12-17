package com.example.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "otp_messages",
    indices = [
        Index(value = ["remoteId"], unique = true),
        Index(value = ["status", "nextRetryAt"]),
        Index(value = ["createdAt"])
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
    val nextRetryAt: Long? = null
)

data class MessageCounts(
    val sentCount: Int = 0,
    val pendingCount: Int = 0,
    val failedCount: Int = 0
)
