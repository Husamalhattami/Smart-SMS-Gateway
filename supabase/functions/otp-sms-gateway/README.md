# دالة `otp-sms-gateway` (مستقلة لطلبات OTP فقط)

دالة Supabase Edge Function مستقلة لاستقبال طلبات `public.otp_requests` المصرح بها فقط، مع إبقاء الجدول مغلقاً أمام القراءة العامة (`anon`) دون تضمين `service_role` داخل APK.

- مستقلة تماماً عن `reward-sms-gateway` (`public.reward_sms_requests`).
- مستقلة تماماً عن `get-subscribers` (المشتركين والحملات).
- تتحقق من رمز `SMS_GATEWAY_TOKEN` عبر ترويسة `x-gateway-token` بمقارنة ثابتة الزمن (SHA-256) في **جميع** العمليات حتى مع `verify_jwt = false`.
- تفرض `is_authorized = true` وتصفية `source_app` المعتمدة على الخادم.

## خطوات النشر اليدوية (لم تُنفَّذ تلقائياً)

1. راجع ملف `supabase/sql/otp_requests_security.sql` وشغّله يدوياً في **Supabase SQL Editor** (يتحقق من الأعمدة، يُبقي `is_authorized DEFAULT false`، يفعّل RLS، ويزيل صلاحيات القراءة والتعديل عن `anon`/`authenticated`).
2. عيّن سر البوابة (يجب أن يطابق `SMS_GATEWAY_TOKEN` المحفوظ داخل إعدادات التطبيق):
   ```bash
   supabase secrets set SMS_GATEWAY_TOKEN="<STRONG_RANDOM_TOKEN_MIN_16_CHARS>"
   ```
3. انشر الدالة:
   ```bash
   supabase functions deploy otp-sms-gateway --no-verify-jwt
   ```
4. اختبر الاتصال من إعدادات تطبيق Smart SMS Gateway (تأكد من ظهور اسم الدالة `otp-sms-gateway` في نتيجة الاختبار).
