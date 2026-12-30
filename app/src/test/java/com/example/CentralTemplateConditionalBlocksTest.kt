package com.example

import com.example.data.templates.ReadyMessageCatalog
import com.example.data.templates.ReadyMessageTemplate
import com.example.data.templates.ReadyTemplateCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CentralTemplateConditionalBlocksTest {

    @Test
    fun `renders optional database block when value exists`() {
        val body = "رمز التحقق: {OTP_CODE}\n{{?EXPIRY_MINUTES}}صالح لمدة {EXPIRY_MINUTES} دقائق.\n{{/EXPIRY_MINUTES}}لا تشارك الرمز."

        val rendered = ReadyMessageCatalog.renderTemplate(
            body,
            mapOf("OTP_CODE" to "482910", "EXPIRY_MINUTES" to "5")
        )

        assertEquals(
            "رمز التحقق: 482910\nصالح لمدة 5 دقائق.\nلا تشارك الرمز.",
            rendered
        )
        assertFalse(rendered.contains("{{?"))
        assertFalse(rendered.contains("{{/"))
    }

    @Test
    fun `removes optional database block when value is missing`() {
        val body = "رمز التحقق: {OTP_CODE}\n{{?EXPIRY_MINUTES}}صالح لمدة {EXPIRY_MINUTES} دقائق.\n{{/EXPIRY_MINUTES}}لا تشارك الرمز."

        val rendered = ReadyMessageCatalog.renderTemplate(
            body,
            mapOf("OTP_CODE" to "482910")
        )

        assertEquals("رمز التحقق: 482910\nلا تشارك الرمز.", rendered)
        assertFalse(rendered.contains("EXPIRY_MINUTES"))
        assertFalse(rendered.contains("{{"))
    }

    @Test
    fun `renderAndValidate accepts absent optional block without leaking markers`() {
        val template = ReadyMessageTemplate(
            id = "OTP_ACTIVATION",
            name = "رمز تفعيل الحساب",
            category = ReadyTemplateCategory.WELCOME,
            body = "رمز التفعيل: {OTP_CODE}\n{{?EXPIRY_MINUTES}}صالح لمدة {EXPIRY_MINUTES} دقائق.\n{{/EXPIRY_MINUTES}}",
            requiredVars = listOf("OTP_CODE"),
            optionalVars = listOf("EXPIRY_MINUTES"),
            channel = "SMS"
        )

        val result = ReadyMessageCatalog.renderAndValidate(
            template,
            mapOf("OTP_CODE" to "482910")
        )

        assertTrue(result.isValidForSend)
        assertEquals("رمز التفعيل: 482910", result.renderedText)
        assertTrue(result.remainingPlaceholders.isEmpty())
    }
}
