package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

class OtpTypeConverters {
    @TypeConverter
    fun fromStatus(status: OtpStatus): String = status.name

    @TypeConverter
    fun toStatus(value: String): OtpStatus =
        runCatching { OtpStatus.valueOf(value) }.getOrDefault(OtpStatus.PENDING)
}

@Database(
    entities = [OtpMessageEntity::class, CampaignEntity::class, OptOutEntity::class],
    version = 5,
    exportSchema = false
)
@TypeConverters(OtpTypeConverters::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun otpMessageDao(): OtpMessageDao
    abstract fun campaignDao(): CampaignDao
    abstract fun optOutDao(): OptOutDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE otp_messages ADD COLUMN messageType TEXT NOT NULL DEFAULT 'OTP'")
                db.execSQL("ALTER TABLE otp_messages ADD COLUMN campaignId TEXT")
                db.execSQL("ALTER TABLE otp_messages ADD COLUMN recipientName TEXT")
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS index_otp_messages_campaignId_phoneNormalized ON otp_messages (campaignId, phoneNormalized)"
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS campaigns (
                        id TEXT NOT NULL PRIMARY KEY,
                        title TEXT NOT NULL,
                        messageBody TEXT NOT NULL,
                        category TEXT NOT NULL,
                        targetAudienceLabel TEXT NOT NULL,
                        totalRecipients INTEGER NOT NULL,
                        skippedOptOutCount INTEGER NOT NULL,
                        skippedDuplicateOrInvalidCount INTEGER NOT NULL,
                        createdAt INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS sms_opt_outs (
                        phoneNormalized TEXT NOT NULL PRIMARY KEY,
                        subscriberName TEXT NOT NULL,
                        reason TEXT,
                        optedOutAt INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE otp_messages ADD COLUMN sourceQueue TEXT NOT NULL DEFAULT 'OTP_REQUESTS'")
                db.execSQL("ALTER TABLE otp_messages ADD COLUMN remoteRequestId TEXT")
                db.execSQL("ALTER TABLE otp_messages ADD COLUMN externalMessageId TEXT")
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE otp_messages ADD COLUMN attemptId TEXT")
                db.execSQL("ALTER TABLE otp_messages ADD COLUMN attemptStartedAt INTEGER")
                db.execSQL("ALTER TABLE otp_messages ADD COLUMN isUncertainOutcome INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE otp_messages ADD COLUMN templateKey TEXT")
                db.execSQL("ALTER TABLE otp_messages ADD COLUMN templateVersion INTEGER")
                db.execSQL("ALTER TABLE otp_messages ADD COLUMN providerMessageId TEXT")
            }
        }

        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "otp_sms_gateway.db"
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
