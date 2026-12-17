package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters

class OtpTypeConverters {
    @TypeConverter
    fun fromStatus(status: OtpStatus): String = status.name

    @TypeConverter
    fun toStatus(value: String): OtpStatus =
        runCatching { OtpStatus.valueOf(value) }.getOrDefault(OtpStatus.PENDING)
}

@Database(
    entities = [OtpMessageEntity::class],
    version = 1,
    exportSchema = false
)
@TypeConverters(OtpTypeConverters::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun otpMessageDao(): OtpMessageDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "otp_sms_gateway.db"
                ).build().also { INSTANCE = it }
            }
        }
    }
}
