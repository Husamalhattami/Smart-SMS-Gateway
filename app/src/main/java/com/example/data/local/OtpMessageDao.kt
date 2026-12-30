package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface OtpMessageDao {

    @Query("SELECT * FROM otp_messages ORDER BY createdAt DESC")
    fun observeAllMessages(): Flow<List<OtpMessageEntity>>

    @Query("SELECT * FROM otp_messages WHERE campaignId = :campaignId ORDER BY createdAt DESC")
    fun observeMessagesByCampaign(campaignId: String): Flow<List<OtpMessageEntity>>

    @Query("SELECT * FROM otp_messages WHERE messageType IN ('RENEWAL', 'CAMPAIGN') ORDER BY createdAt DESC")
    fun observeMarketingAndRenewalMessages(): Flow<List<OtpMessageEntity>>

    @Query(
        """
        SELECT 
            COALESCE(SUM(CASE WHEN status = 'SENT' THEN 1 ELSE 0 END), 0) AS sentCount,
            COALESCE(SUM(CASE WHEN status IN ('PENDING', 'SENDING', 'RETRY_WAIT') THEN 1 ELSE 0 END), 0) AS pendingCount,
            COALESCE(SUM(CASE WHEN status = 'FAILED' THEN 1 ELSE 0 END), 0) AS failedCount
        FROM otp_messages
        """
    )
    fun observeCounts(): Flow<MessageCounts>

    @Query(
        """
        SELECT 
            COALESCE(SUM(CASE WHEN status = 'SENT' THEN 1 ELSE 0 END), 0) AS sentCount,
            COALESCE(SUM(CASE WHEN status IN ('PENDING', 'SENDING', 'RETRY_WAIT') THEN 1 ELSE 0 END), 0) AS pendingCount,
            COALESCE(SUM(CASE WHEN status = 'FAILED' THEN 1 ELSE 0 END), 0) AS failedCount
        FROM otp_messages
        """
    )
    suspend fun getCountsSnapshot(): MessageCounts

    @Query("SELECT * FROM otp_messages WHERE remoteId = :remoteId LIMIT 1")
    suspend fun getByRemoteId(remoteId: String): OtpMessageEntity?

    @Query("SELECT * FROM otp_messages WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): OtpMessageEntity?

    @Query("SELECT EXISTS(SELECT 1 FROM otp_messages WHERE campaignId = :campaignId AND phoneNormalized = :phoneNormalized)")
    suspend fun existsInCampaign(campaignId: String, phoneNormalized: String): Boolean

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(entity: OtpMessageEntity): Long

    @Update
    suspend fun update(entity: OtpMessageEntity)

    @Query(
        """
        SELECT * FROM otp_messages 
        WHERE status = 'PENDING' 
           OR (status = 'RETRY_WAIT' AND (nextRetryAt IS NULL OR nextRetryAt <= :now))
        ORDER BY 
            CASE
                WHEN messageType = 'OTP' THEN 0
                WHEN sourceQueue = 'REWARD_SMS_REQUESTS' OR messageType IN ('REWARD', 'INVITATION', 'REFERRAL', 'ADMIN_REWARD', 'SUBSCRIPTION', 'SECURITY', 'ADMIN') THEN 1
                WHEN messageType = 'RENEWAL' THEN 2
                ELSE 3
            END ASC,
            createdAt ASC
        LIMIT :limit
        """
    )
    suspend fun getDueMessages(now: Long, limit: Int = 25): List<OtpMessageEntity>

    @Query(
        """
        SELECT * FROM otp_messages
        WHERE messageType = 'OTP'
          AND phoneNormalized = :phoneNormalized
          AND otpCode = :otpCode
          AND (
              status IN ('SENT', 'SENDING', 'PENDING', 'RETRY_WAIT')
              OR (status = 'FAILED' AND isUncertainOutcome = 1)
          )
          AND createdAt >= :sinceMillis
        LIMIT 1
        """
    )
    suspend fun findRecentDuplicateOtp(
        phoneNormalized: String,
        otpCode: String,
        sinceMillis: Long
    ): OtpMessageEntity?

    @Query(
        """
        SELECT MIN(nextRetryAt) FROM otp_messages
        WHERE status = 'RETRY_WAIT' AND nextRetryAt IS NOT NULL
        """
    )
    suspend fun getNextRetryAt(): Long?

    @Query(
        """
        SELECT * FROM otp_messages 
        WHERE status = 'SENDING' AND updatedAt < :staleBefore
        """
    )
    suspend fun getStaleSendingMessages(staleBefore: Long): List<OtpMessageEntity>

    @Query(
        """
        SELECT * FROM otp_messages 
        WHERE status = 'PENDING'
          AND remoteId IS NOT NULL
          AND messageType = 'OTP'
          AND createdAt < :olderThan
        """
    )
    suspend fun getStalePendingRemoteOtpMessages(olderThan: Long): List<OtpMessageEntity>

    @Query(
        """
        SELECT * FROM otp_messages 
        WHERE remoteId IS NOT NULL 
          AND syncedToSupabase = 0 
          AND status IN ('SENT', 'FAILED', 'RETRY_WAIT')
        ORDER BY updatedAt ASC
        LIMIT 25
        """
    )
    suspend fun getUnsyncedStatusMessages(): List<OtpMessageEntity>

    @Query("DELETE FROM otp_messages WHERE status = 'SENT'")
    suspend fun clearSentLogs()

    @Query("DELETE FROM otp_messages WHERE id = :id")
    suspend fun deleteById(id: String)
}
