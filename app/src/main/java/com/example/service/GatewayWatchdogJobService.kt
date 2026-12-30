package com.example.service

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import com.example.OtpGatewayApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class GatewayWatchdogJobService : JobService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onStartJob(params: JobParameters?): Boolean {
        scope.launch {
            try {
                val app = applicationContext as? OtpGatewayApp
                if (app != null) {
                    val config = app.preferences.configFlow.first()
                    if (config.gatewayEnabled) {
                        app.engine.runCycle()
                        if (!OtpGatewayService.isRunning.value) {
                            runCatching { OtpGatewayService.start(applicationContext) }
                                .onFailure {
                                    OtpGatewayService.postAlertNotification(
                                        context = applicationContext,
                                        title = "بوابة رموز التحقق متوقفة في الخلفية",
                                        body = "قيّد النظام إعادة تشغيل الخدمة تلقائياً (${it.javaClass.simpleName}). افتح التطبيق وأعد تشغيل البوابة."
                                    )
                                }
                        }
                    }
                }
            } finally {
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean = true

    companion object {
        private const val JOB_ID = 9401

        fun schedule(context: Context) {
            val scheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler
                ?: return
            val component = ComponentName(context, GatewayWatchdogJobService::class.java)
            val info = JobInfo.Builder(JOB_ID, component)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(15 * 60 * 1000L)
                .setPersisted(true)
                .build()
            scheduler.schedule(info)
        }

        fun cancel(context: Context) {
            val scheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler
            scheduler?.cancel(JOB_ID)
        }
    }
}
