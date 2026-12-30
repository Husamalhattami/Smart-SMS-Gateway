package com.example.data.remote

import com.example.data.templates.ReadyMessageCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageTemplateRenderRulesTest {

    @Test
    fun `parses and applies database render rules before substitution`() {
        val template = MessageTemplatesClient().parseRow(
            mapOf(
                "template_key" to "SUBSCRIPTION_EXPIRING_3_DAYS",
                "title_ar" to "تنبيه انتهاء الاشتراك",
                "category" to "subscriptions",
                "body_template" to "يتبقى {DAYS_LEFT} على انتهاء اشتراكك{{?PLAN_NAME}} في باقة ({PLAN_NAME}){{/PLAN_NAME}}.",
                "required_vars" to listOf("DAYS_LEFT"),
                "optional_vars" to listOf("PLAN_NAME"),
                "channel" to "IN_APP_AND_SMS",
                "is_active" to true,
                "render_rules" to mapOf(
                    "DAYS_LEFT" to mapOf(
                        "1" to "يوم واحد",
                        "2" to "يومان",
                        "3" to "3 أيام",
                        "default" to "{DAYS_LEFT} أيام"
                    )
                )
            )
        )!!.toReadyMessageTemplate()

        val oneDay = ReadyMessageCatalog.renderAndValidate(
            template,
            mapOf("DAYS_LEFT" to "1")
        )
        assertTrue(oneDay.isValidForSend)
        assertEquals("يتبقى يوم واحد على انتهاء اشتراكك.", oneDay.renderedText)

        val twoDays = ReadyMessageCatalog.renderAndValidate(
            template,
            mapOf("DAYS_LEFT" to "2", "PLAN_NAME" to "الباقة الذهبية")
        )
        assertTrue(twoDays.isValidForSend)
        assertEquals(
            "يتبقى يومان على انتهاء اشتراكك في باقة (الباقة الذهبية).",
            twoDays.renderedText
        )

        val fourDays = ReadyMessageCatalog.renderAndValidate(
            template,
            mapOf("DAYS_LEFT" to "4")
        )
        assertTrue(fourDays.isValidForSend)
        assertEquals("يتبقى 4 أيام على انتهاء اشتراكك.", fourDays.renderedText)
    }
}
