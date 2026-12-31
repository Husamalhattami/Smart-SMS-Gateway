package com.example.sms

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.telephony.SubscriptionInfo
import android.telephony.SubscriptionManager
import androidx.core.content.ContextCompat

data class SimSlotInfo(
    val subscriptionId: Int,
    val slotIndex: Int,
    val displayName: String,
    val carrierName: String,
    val number: String
) {
    val formattedTitle: String
        get() {
            val slotHuman = if (slotIndex >= 0) "شريحة ${slotIndex + 1}" else "شريحة"
            val carrier = carrierName.ifBlank { displayName }.ifBlank { "شبكة غير معروفة" }
            return "$slotHuman — $carrier"
        }
}

data class SimDetectionResult(
    val hasPermission: Boolean,
    val sims: List<SimSlotInfo>
)

class SimCardManager(private val context: Context) {

    fun hasPhoneStatePermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED
    }

    @SuppressLint("MissingPermission")
    fun getActiveSims(): SimDetectionResult {
        if (!hasPhoneStatePermission()) {
            return SimDetectionResult(hasPermission = false, sims = emptyList())
        }

        val subManager = context.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE)
                as? SubscriptionManager ?: return SimDetectionResult(true, emptyList())

        val activeList: List<SubscriptionInfo> = try {
            subManager.activeSubscriptionInfoList.orEmpty()
        } catch (_: SecurityException) {
            return SimDetectionResult(hasPermission = false, sims = emptyList())
        }

        val mapped = activeList.map { info ->
            SimSlotInfo(
                subscriptionId = info.subscriptionId,
                slotIndex = info.simSlotIndex,
                displayName = info.displayName?.toString().orEmpty(),
                carrierName = info.carrierName?.toString().orEmpty(),
                number = runCatching {
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                        subManager.getPhoneNumber(info.subscriptionId)
                    } else {
                        @Suppress("DEPRECATION")
                        info.number.orEmpty()
                    }
                }.getOrDefault("")
            )
        }.sortedBy { it.slotIndex }

        return SimDetectionResult(hasPermission = true, sims = mapped)
    }

    fun resolveSimLabel(subscriptionId: Int): String {
        val detection = getActiveSims()
        if (subscriptionId == -1) {
            return detection.sims.firstOrNull()?.formattedTitle
                ?: if (detection.hasPermission) "لا توجد شريحة نشطة" else "بانتظار صلاحية قراءة الشريحة"
        }
        return detection.sims.firstOrNull { it.subscriptionId == subscriptionId }?.formattedTitle
            ?: "شريحة #$subscriptionId"
    }
}
