package com.example

import android.content.Context
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import org.robolectric.Shadows
import org.robolectric.shadows.ShadowSubscriptionManager.SubscriptionInfoBuilder

/**
 * Configures an active, network-registered SIM slot in Robolectric so tests exercise
 * the real G-0 SubscriptionManager + TelephonyManager readiness checks instead of
 * relying on the removed SmsManager.getDefault() fallback.
 */
fun configureReadyRobolectricSim(
    context: Context,
    subscriptionId: Int = 1,
    slotIndex: Int = 0,
    carrierName: String = "Yemen Mobile",
    networkOperator: String = "42101"
) {
    val subMgr = context.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as? SubscriptionManager
    val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager

    val subInfo = SubscriptionInfoBuilder.newBuilder()
        .setId(subscriptionId)
        .setSimSlotIndex(slotIndex)
        .setCarrierName(carrierName)
        .setDisplayName(carrierName)
        .buildSubscriptionInfo()

    subMgr?.let {
        Shadows.shadowOf(it).setActiveSubscriptionInfos(subInfo)
    }
    tm?.let {
        val shadowTm = Shadows.shadowOf(it)
        shadowTm.setSimState(slotIndex, TelephonyManager.SIM_STATE_READY)
        shadowTm.setSimState(TelephonyManager.SIM_STATE_READY)
        shadowTm.setNetworkOperator(networkOperator)
        shadowTm.setNetworkOperatorName(carrierName)
        shadowTm.setTelephonyManagerForSubscriptionId(subscriptionId, it)
    }
}

fun shadowSmsManagerForSub(
    context: Context,
    subscriptionId: Int = 1
): org.robolectric.shadows.ShadowSmsManager {
    val smsManager = context.getSystemService(android.telephony.SmsManager::class.java)
        ?.createForSubscriptionId(subscriptionId)
        ?: @Suppress("DEPRECATION") android.telephony.SmsManager.getSmsManagerForSubscriptionId(subscriptionId)
    return Shadows.shadowOf(smsManager)
}

