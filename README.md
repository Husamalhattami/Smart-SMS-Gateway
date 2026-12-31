# مرسل رموز التحقق SMS (Smart SMS Gateway)

تطبيق Android مستقل لإرسال رموز التحقق OTP ورسائل المكافآت والإشعارات المعتمدة من قاعدة بيانات Supabase عبر شريحة الهاتف (SIM) باستخدام `SubscriptionManager` و`SmsManager` دون تضمين مفتاح `service_role` أو أي قوالب رسائل محلية داخل التطبيق.

## متطلبات النشر (مهم جداً قبل `deploy`)

يجب ضبط سر **`SMS_GATEWAY_TOKEN`** (بطول 16 حرفاً على الأقل) **قبل** نشر الدوال السحابية؛ وإلا ستعيد الدالة خطأ `GATEWAY_TOKEN_NOT_CONFIGURED` في جميع الطلبات:

```bash
# 1) اضبط رمز البوابة أولاً (16 حرفاً عشوائياً قوياً على الأقل)
supabase secrets set SMS_GATEWAY_TOKEN="<STRONG_RANDOM_TOKEN_MIN_16_CHARS>"

# إذا كنت تستخدم بوابة المكافآت أيضاً، اضبط رمزها الخاص:
supabase secrets set REWARD_SMS_GATEWAY_TOKEN="<STRONG_RANDOM_REWARD_TOKEN_MIN_16_CHARS>"

# 2) بعد ضبط الأسرار، انشر الدوال السحابية
supabase functions deploy otp-sms-gateway --no-verify-jwt
supabase functions deploy reward-sms-gateway --no-verify-jwt
```

> **ملاحظة:** يجب إدخال نفس قيمة `SMS_GATEWAY_TOKEN` في إعدادات التطبيق داخل الهاتف (تُحفظ مشفّرة محلياً عبر `AndroidKeyStore + AES/GCM`). الدالة `get-subscribers` تستخدم أيضاً نفس السر `SMS_GATEWAY_TOKEN`.

## مخطط قاعدة البيانات المرجعي

- يوجد المخطط المرجعي (بما في ذلك RLS ودالة `public.otp_gateway_health()`) في `docs/schema.sql`.
- تفاصيل نشر كل دالة موجودة داخل:
  - `supabase/functions/otp-sms-gateway/README.md`
  - `supabase/functions/reward-sms-gateway/README.md`
  - `supabase/functions/get-subscribers/README.md`

## التحقق والاختبارات

لتشغيل جميع اختبارات الوحدة وRobolectric:

```bash
./gradlew :app:testDebugUnitTest
```
