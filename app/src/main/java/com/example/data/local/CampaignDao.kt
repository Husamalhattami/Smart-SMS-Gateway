package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface CampaignDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(campaign: CampaignEntity)

    @Query(
        """
        SELECT 
            c.id,
            c.title,
            c.messageBody,
            c.category,
            c.targetAudienceLabel,
            c.totalRecipients,
            c.skippedOptOutCount,
            c.skippedDuplicateOrInvalidCount,
            c.createdAt,
            COALESCE(SUM(CASE WHEN m.status = 'SENT' THEN 1 ELSE 0 END), 0) AS sentCount,
            COALESCE(SUM(CASE WHEN m.status IN ('PENDING', 'SENDING', 'RETRY_WAIT') THEN 1 ELSE 0 END), 0) AS pendingCount,
            COALESCE(SUM(CASE WHEN m.status = 'FAILED' THEN 1 ELSE 0 END), 0) AS failedCount
        FROM campaigns c
        LEFT JOIN otp_messages m ON m.campaignId = c.id
        GROUP BY c.id
        ORDER BY c.createdAt DESC
        """
    )
    fun observeCampaignSummaries(): Flow<List<CampaignSummaryRow>>

    @Query("DELETE FROM campaigns WHERE id = :campaignId")
    suspend fun deleteById(campaignId: String)
}

@Dao
interface OptOutDao {

    @Query("SELECT * FROM sms_opt_outs ORDER BY optedOutAt DESC")
    fun observeAll(): Flow<List<OptOutEntity>>

    @Query("SELECT phoneNormalized FROM sms_opt_outs")
    suspend fun getAllOptedOutPhones(): List<String>

    @Query("SELECT EXISTS(SELECT 1 FROM sms_opt_outs WHERE phoneNormalized = :phoneNormalized)")
    suspend fun isOptedOut(phoneNormalized: String): Boolean

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: OptOutEntity)

    @Query("DELETE FROM sms_opt_outs WHERE phoneNormalized = :phoneNormalized")
    suspend fun remove(phoneNormalized: String)
}
