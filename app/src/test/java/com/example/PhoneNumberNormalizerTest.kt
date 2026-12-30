package com.example

import com.example.util.PhoneNormalizationResult
import com.example.util.PhoneNumberNormalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneNumberNormalizerTest {

    @Test
    fun `normalizes local yemeni mobile numbers to +967`() {
        val inputs = listOf(
            "771234567",
            "0771234567",
            "+967 771 234 567",
            "00967771234567",
            "9670771234567",
            "٧٧١٢٣٤٥٦٧"
        )
        for (input in inputs) {
            val res = PhoneNumberNormalizer.normalize(input)
            assertTrue("Expected valid for $input", res is PhoneNormalizationResult.Valid)
            val valid = res as PhoneNormalizationResult.Valid
            assertEquals("+967771234567", valid.e164)
            assertTrue(valid.isYemeni)
        }
    }

    @Test
    fun `normalizes all yemeni mobile carrier prefixes`() {
        val prefixes = listOf("70", "71", "73", "77", "78")
        for (p in prefixes) {
            val res = PhoneNumberNormalizer.normalize("${p}1234567") as PhoneNormalizationResult.Valid
            assertEquals("+967${p}1234567", res.e164)
            assertTrue(res.isYemeni)
        }
    }

    @Test
    fun `normalizes international numbers with + and 00 prefixes`() {
        val ksa = PhoneNumberNormalizer.normalize("+966 50 123 4567") as PhoneNormalizationResult.Valid
        assertEquals("+966501234567", ksa.e164)
        assertFalse(ksa.isYemeni)

        val egypt = PhoneNumberNormalizer.normalize("00201012345678") as PhoneNormalizationResult.Valid
        assertEquals("+201012345678", egypt.e164)
        assertFalse(egypt.isYemeni)

        val us = PhoneNumberNormalizer.normalize("+1-415-555-2671") as PhoneNormalizationResult.Valid
        assertEquals("+14155552671", us.e164)
        assertFalse(us.isYemeni)
    }

    @Test
    fun `rejects invalid phone numbers`() {
        val badInputs = listOf("", "   ", "123", "abc", "+01234567", "77123")
        for (input in badInputs) {
            val res = PhoneNumberNormalizer.normalize(input)
            assertTrue("Expected invalid for '$input'", res is PhoneNormalizationResult.Invalid)
        }
    }

    @Test
    fun `builds otp message from template`() {
        val msg = PhoneNumberNormalizer.buildMessageBody(
            template = "رمزك في حساب العامل الذكي هو: {code}",
            otpCode = "918273"
        )
        assertEquals("رمزك في حساب العامل الذكي هو: 918273", msg)
    }

    @Test
    fun `converts literal escaped newlines tabs and strips invisible chars`() {
        val raw = "مرحباً بك\u200B\\nرمز التحقق هو: 482910\\r\\nصالح لمدة 5 دقائق\\tالآن\uFEFF\n\n\nشكراً"
        val formatted = PhoneNumberNormalizer.normalizeMessageFormatting(raw)
        assertFalse("Must not contain literal \\n", formatted.contains("\\n"))
        assertFalse("Must not contain literal \\r", formatted.contains("\\r"))
        assertFalse("Must not contain literal \\t", formatted.contains("\\t"))
        assertFalse("Must not contain zero-width chars", formatted.contains('\u200B') || formatted.contains('\uFEFF'))
        assertEquals("مرحباً بك\nرمز التحقق هو: 482910\nصالح لمدة 5 دقائق الآن\n\nشكراً", formatted)
    }

    @Test
    fun `normalizes literal newlines in custom otp and reward messages`() {
        val otp = PhoneNumberNormalizer.buildMessageBody(
            template = "رمزك: {code}",
            otpCode = "123456",
            customMessage = "حساب العامل الذكي\\nرمز الدخول: 123456\\nلا تشاركه مع أحد"
        )
        assertEquals("حساب العامل الذكي\nرمز الدخول: 123456\nلا تشاركه مع أحد", otp)

        val reward = PhoneNumberNormalizer.buildRewardMessageBody(
            recipientName = "أحمد",
            rewardType = "رصيد",
            rewardValue = "1000",
            rewardReason = "تميّز",
            rewardDetails = null,
            customMessage = "مبروك أحمد\\nتم منحك مكافأة\\r\\nشكراً لجهودك"
        )
        assertEquals(
            "مبروك أحمد\nتم منحك مكافأة\nشكراً لجهودك",
            reward
        )

        // Blank template/customMessage must return empty string (zero local hardcoded fallback).
        assertEquals(
            "",
            PhoneNumberNormalizer.buildMessageBody(template = "", otpCode = "123456", customMessage = null)
        )
        assertEquals(
            "",
            PhoneNumberNormalizer.buildRewardMessageBody(
                recipientName = "أحمد",
                rewardType = "رصيد",
                rewardValue = "1000",
                rewardReason = "تميّز",
                rewardDetails = null,
                customMessage = null
            )
        )
    }
}
