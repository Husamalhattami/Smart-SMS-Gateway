package com.example.service

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.OtpGatewayApp
import com.example.R
import com.example.data.local.MessageCounts
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class OtpGatewayService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pollingJob: Job? = null
    private var countsObserverJob: Job? = null
    private var wakeSignal = CompletableDeferred<Unit>()
    private var networkCallbackRegistered = false

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            wakeSignal.complete(Unit)
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            if (networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                wakeSignal.complete(Unit)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                serviceScope.launch {
                    val app = applicationContext as OtpGatewayApp
                    app.preferences.setGatewayEnabled(false)
                    GatewayWatchdogJobService.cancel(applicationContext)
                }
                stopPollingAndService()
                return START_NOT_STICKY
            }
            ACTION_SYNC_NOW -> {
                ensureForeground()
                registerNetworkCallbackIfNeeded()
                startCountsObserverIfNeeded()
                serviceScope.launch {
                    val app = applicationContext as OtpGatewayApp
                    app.engine.recoverAndSyncOnStartup()
                }
                startPollingLoopIfNeeded()
                wakeSignal.complete(Unit)
                return START_STICKY
            }
            else -> {
                ensureForeground()
                registerNetworkCallbackIfNeeded()
                startCountsObserverIfNeeded()
                serviceScope.launch {
                    val app = applicationContext as OtpGatewayApp
                    app.engine.recoverAndSyncOnStartup()
                }
                startPollingLoopIfNeeded()
                GatewayWatchdogJobService.schedule(applicationContext)
                return START_STICKY
            }
        }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Reschedule watchdog before yielding on Android 15+ dataSync FGS time limit
        // so stale SENDING/processing requests are still recovered automatically.
        runCatching { GatewayWatchdogJobService.schedule(applicationContext) }
        stopPollingAndService()
    }

    override fun onDestroy() {
        _isRunning.value = false
        unregisterNetworkCallbackIfNeeded()
        pollingJob?.cancel()
        countsObserverJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun ensureForeground() {
        val notification = buildNotification(MessageCounts(), isRunning = true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        _isRunning.value = true
    }

    private fun registerNetworkCallbackIfNeeded() {
        if (networkCallbackRegistered) return
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        runCatching {
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            cm.registerNetworkCallback(request, networkCallback)
            networkCallbackRegistered = true
        }
    }

    private fun unregisterNetworkCallbackIfNeeded() {
        if (!networkCallbackRegistered) return
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        runCatching {
            cm.unregisterNetworkCallback(networkCallback)
        }
        networkCallbackRegistered = false
    }

    private fun startCountsObserverIfNeeded() {
        if (countsObserverJob?.isActive == true) return
        val app = applicationContext as OtpGatewayApp
        countsObserverJob = serviceScope.launch {
            app.database.otpMessageDao().observeCounts().collect { counts ->
                if (_isRunning.value) {
                    updateNotification(counts)
                }
            }
        }
    }

    private fun startPollingLoopIfNeeded() {
        if (pollingJob?.isActive == true) return
        val app = applicationContext as OtpGatewayApp

        pollingJob = serviceScope.launch {
            while (isActive) {
                val config = app.preferences.configFlow.first()
                if (!config.gatewayEnabled) {
                    stopPollingAndService()
                    break
                }

                runCycleWithWakeLock(app)
                val dao = app.database.otpMessageDao()
                val counts = dao.getCountsSnapshot()
                val nextRetryAt = dao.getNextRetryAt()
                updateNotification(counts)

                val delayMs = computeNextPollDelayMs(
                    pendingCount = counts.pendingCount,
                    nextRetryAt = nextRetryAt,
                    now = System.currentTimeMillis(),
                    configuredIntervalSeconds = config.pollIntervalSeconds
                )
                val currentSignal = CompletableDeferred<Unit>()
                wakeSignal = currentSignal
                withTimeoutOrNull(delayMs) {
                    currentSignal.await()
                }
            }
        }
    }

    private suspend fun runCycleWithWakeLock(app: OtpGatewayApp) {
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        val wakeLock = runCatching {
            pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SmartSmsGateway::CycleLock")?.apply {
                setReferenceCounted(false)
                acquire(CYCLE_WAKELOCK_TIMEOUT_MS)
            }
        }.getOrNull()
        try {
            app.engine.runCycle()
        } finally {
            runCatching {
                if (wakeLock?.isHeld == true) {
                    wakeLock.release()
                }
            }
        }
    }

    private fun updateNotification(counts: MessageCounts) {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        nm.notify(NOTIFICATION_ID, buildNotification(counts, isRunning = true))
    }

    private fun buildNotification(counts: MessageCounts, isRunning: Boolean): Notification {
        val channelId = getString(R.string.notification_channel_id)
        val openAppIntent = PendingIntent.getActivity(
            this,
            100,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val syncIntent = PendingIntent.getService(
            this,
            101,
            Intent(this, OtpGatewayService::class.java).apply { action = ACTION_SYNC_NOW },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = PendingIntent.getService(
            this,
            102,
            Intent(this, OtpGatewayService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val title = if (isRunning) {
            getString(R.string.notification_title_running)
        } else {
            getString(R.string.notification_title_paused)
        }
        val body = getString(
            R.string.notification_content_stats,
            counts.sentCount,
            counts.pendingCount,
            counts.failedCount
        )

        return NotificationCompat.Builder(this, channelId)
            .setSmallIcon(R.drawable.ic_stat_sms_gateway)
            .setContentTitle(title)
            .setContentText(body)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(openAppIntent)
            .addAction(0, getString(R.string.notification_action_sync), syncIntent)
            .addAction(0, getString(R.string.notification_action_stop), stopIntent)
            .build()
    }

    private fun stopPollingAndService() {
        _isRunning.value = false
        pollingJob?.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    companion object {
        const val NOTIFICATION_ID = 4102
        const val ACTION_START = "com.example.action.START_GATEWAY"
        const val ACTION_STOP = "com.example.action.STOP_GATEWAY"
        const val ACTION_SYNC_NOW = "com.example.action.SYNC_NOW"
        private const val CYCLE_WAKELOCK_TIMEOUT_MS = 25_000L

        internal fun computeNextPollDelayMs(
            pendingCount: Int,
            nextRetryAt: Long?,
            now: Long,
            configuredIntervalSeconds: Int
        ): Long {
            val baseIntervalMs = configuredIntervalSeconds.coerceIn(2, 300) * 1000L
            return when {
                nextRetryAt != null -> {
                    val waitForRetry = (nextRetryAt - now).coerceAtLeast(400L)
                    minOf(waitForRetry, 1_000L)
                }
                pendingCount > 0 -> 1_000L
                else -> baseIntervalMs
            }
        }

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        fun start(context: Context) {
            val intent = Intent(context, OtpGatewayService::class.java).apply {
                action = ACTION_START
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun syncNow(context: Context) {
            val intent = Intent(context, OtpGatewayService::class.java).apply {
                action = ACTION_SYNC_NOW
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, OtpGatewayService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }
}
