package com.example.util

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.provider.Settings
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat

data class DeviceReadinessState(
    val isOnline: Boolean = true,
    val isAirplaneModeOn: Boolean = false,
    val isSmsCapable: Boolean = true,
    val hasActiveSim: Boolean = true,
    val hasSendSmsPermission: Boolean = true
) {
    val canDispatchSms: Boolean
        get() = hasSendSmsPermission && isSmsCapable && !isAirplaneModeOn && hasActiveSim

    val smsUnavailableReasonArabic: String?
        get() = when {
            !hasSendSmsPermission -> "صلاحية إرسال الرسائل (SEND_SMS) غير ممنوحة"
            !isSmsCapable -> "هذا الجهاز لا يدعم إرسال رسائل SMS عبر الشريحة"
            isAirplaneModeOn -> "وضع الطيران مفعّل حالياً — تم تأجيل الإرسال لحين عودة الشبكة الخلوية"
            !hasActiveSim -> "لا توجد شريحة SIM جاهزة للإرسال في الهاتف حالياً"
            else -> null
        }

    val offlineReasonArabic: String?
        get() = if (!isOnline) {
            "لا يوجد اتصال بالإنترنت — ستُستأنف المزامنة مع Supabase تلقائياً عند عودة الشبكة"
        } else null
}

fun interface ReadinessProvider {
    fun check(): DeviceReadinessState
}

class DeviceReadinessChecker(private val context: Context) : ReadinessProvider {

    override fun check(): DeviceReadinessState {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val isOnline = if (cm != null) {
            val activeNetwork = cm.activeNetwork
            val caps = activeNetwork?.let { cm.getNetworkCapabilities(it) }
            // Do not block strictly on NET_CAPABILITY_VALIDATED because VPNs/carrier DNS on real phones
            // can report unvalidated even when HTTPS requests to Supabase succeed.
            caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } else {
            false
        }

        val airplaneModeOn = runCatching {
            Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) != 0
        }.getOrDefault(false)

        val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
        val isSmsCapable = runCatching {
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY) &&
                (tm?.isSmsCapable ?: false)
        }.getOrDefault(false)

        val hasPhoneState = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED

        // Check active subscriptions per-subId on dual-SIM phones so both SIM_STATE_READY and
        // a registered networkOperator are verified on the actual active SIM slot(s).
        val hasActiveSubReady = if (hasPhoneState && tm != null) {
            runCatching {
                val subMgr = context.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as? SubscriptionManager
                val activeList = subMgr?.activeSubscriptionInfoList.orEmpty()
                activeList.any { info ->
                    val subTm = tm.createForSubscriptionId(info.subscriptionId)
                    val subSimReady = subTm.simState == TelephonyManager.SIM_STATE_READY
                    val subOperatorReady = !subTm.networkOperator.isNullOrBlank()
                    subSimReady && subOperatorReady
                }
            }.getOrDefault(false)
        } else {
            false
        }

        val simState = runCatching { tm?.simState ?: TelephonyManager.SIM_STATE_UNKNOWN }
            .getOrDefault(TelephonyManager.SIM_STATE_UNKNOWN)
        val hasNetworkOperator = runCatching { !tm?.networkOperator.isNullOrBlank() }
            .getOrDefault(false)
        val hasActiveSim = if (hasPhoneState) {
            hasActiveSubReady
        } else {
            simState == TelephonyManager.SIM_STATE_READY && hasNetworkOperator
        }

        val hasSendSms = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.SEND_SMS
        ) == PackageManager.PERMISSION_GRANTED

        return DeviceReadinessState(
            isOnline = isOnline,
            isAirplaneModeOn = airplaneModeOn,
            isSmsCapable = isSmsCapable,
            hasActiveSim = hasActiveSim,
            hasSendSmsPermission = hasSendSms
        )
    }
}
