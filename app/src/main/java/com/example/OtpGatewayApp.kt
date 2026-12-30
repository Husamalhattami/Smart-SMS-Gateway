package com.example

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import com.example.data.local.AndroidKeystoreSecretStorage
import com.example.data.local.AppDatabase
import com.example.data.local.GatewayPreferences
import com.example.data.local.SecretStorage
import com.example.data.remote.MessageTemplatesClient
import com.example.data.remote.RewardSmsGatewayClient
import com.example.data.remote.SupabaseClient
import com.example.sms.AndroidSmsDispatcher
import com.example.sms.OtpGatewayEngine
import com.example.sms.SimCardManager
import com.example.util.DeviceReadinessChecker

class OtpGatewayApp : Application() {

    lateinit var database: AppDatabase
        private set
    lateinit var preferences: GatewayPreferences
        private set
    lateinit var secretStorage: SecretStorage
        private set
    lateinit var supabaseClient: SupabaseClient
        private set
    lateinit var rewardGatewayClient: RewardSmsGatewayClient
        private set
    lateinit var messageTemplatesClient: MessageTemplatesClient
        private set
    lateinit var simCardManager: SimCardManager
        private set
    lateinit var smsDispatcher: AndroidSmsDispatcher
        private set
    lateinit var readinessChecker: DeviceReadinessChecker
        private set
    lateinit var engine: OtpGatewayEngine
        private set

    override fun onCreate() {
        super.onCreate()
        database = AppDatabase.getInstance(this)
        preferences = GatewayPreferences(this)
        secretStorage = AndroidKeystoreSecretStorage(this)
        supabaseClient = SupabaseClient()
        rewardGatewayClient = RewardSmsGatewayClient()
        messageTemplatesClient = MessageTemplatesClient()
        simCardManager = SimCardManager(this)
        smsDispatcher = AndroidSmsDispatcher(this)
        readinessChecker = DeviceReadinessChecker(this)
        engine = OtpGatewayEngine(
            dao = database.otpMessageDao(),
            preferences = preferences,
            secretStorage = secretStorage,
            supabaseClient = supabaseClient,
            smsDispatcher = smsDispatcher,
            simCardManager = simCardManager,
            campaignDao = database.campaignDao(),
            optOutDao = database.optOutDao(),
            readinessProvider = readinessChecker,
            rewardGatewayClient = rewardGatewayClient,
            messageTemplatesClient = messageTemplatesClient
        )
        createNotificationChannel()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channelId = getString(R.string.notification_channel_id)
            val channelName = getString(R.string.notification_channel_name)
            val channelDesc = getString(R.string.notification_channel_desc)
            val channel = NotificationChannel(
                channelId,
                channelName,
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = channelDesc
                setShowBadge(false)
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(channel)
        }
    }
}
