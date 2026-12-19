# دالة `reward-sms-gateway` (مستقلة لجدول `public.reward_sms_requests`)

هذه الدالة مخصصة حصرياً لاستقبال طلبات رسائل المكافآت وتحديث حالتها فقط، ولا تصل إطلاقاً إلى:
- `public.otp_requests` (يبقى نظام OTP منفصلاً ودون أي تأثير).
- `public.profiles` أو `public.subscriptions` أو `public.subscription_plans` أو أي جدول مكافآت.

> **مهم**: لم يتم تنفيذ SQL أو نشر الدالة تلقائياً. راجع الملفات التالية ثم نفّذها يدوياً بعد التأكد من توافقها مع مشروع «حساب العامل الذكي».

## الملفات المرجعية
- مخطط الجدول المقترح: `supabase/sql/reward_sms_requests.sql`
- كود الدالة: `supabase/functions/reward-sms-gateway/index.ts`
- إعداد `verify_jwt`: `supabase/config.toml`

## آلية الأمان
1. **إغلاق `anon` بالكامل** عبر تفعيل RLS وإلغاء صلاحيات `anon` و`public` على `public.reward_sms_requests`.
2. **لا يوجد `service_role` داخل APK**: الدالة وحدها تقرأ `SUPABASE_SERVICE_ROLE_KEY` من بيئة خادم Supabase.
3. **التحقق بالزمن الثابت قبل أي عملية**: حتى مع `verify_jwt = false`، تتحقق الدالة من الهيدر `x-gateway-token` مقابل السر `REWARD_SMS_GATEWAY_TOKEN` (16+ حرفاً) باستخدام `SHA-256`، وترفض أي طلب غير مصرح به بخطأ `401 INVALID_GATEWAY_TOKEN`.
4. **حصر الجدول والأعمدة**: الدالة مثبّتة برمجياً على `public.reward_sms_requests` ولا تقبل اسم جدول من العميل، كما تسمح في `report_reward_status` بتحديث حقول التتبع فقط (`status`, `retry_count`, `error_message`, `sent_at`, `external_message_id`, `gateway_id`, `sim_info`, `next_retry_at`, `updated_at`).
5. **منع التكرار**:
   - الاستحواذ الذري `PATCH ...?id=eq.<id>&status=in.(PENDING,RETRY)` → `PROCESSING` مع `Prefer: return=representation`.
   - فحص محلي فريد في Room باستخدام `remoteId = "reward:<id>"` وعدم إعادة إرسال أي رسالة حالتها `SENT` أو `SENDING`.
6. **توضيح `external_message_id`**: القيمة التي تُكتب في هذا العمود هي **معرّف تتبع داخلي تولّده البوابة محلياً** (مثل `gw-rwd-<id>`)، **وليست معرّف شركة الاتصالات** لأن واجهة Android `SmsManager` لا تُرجع معرّف شبكة.

## خطوات النشر اليدوية (بعد المراجعة)
1. نفّذ `supabase/sql/reward_sms_requests.sql` في **Supabase SQL Editor**.
2. ولّد سراً قوياً مستقلاً:
   ```bash
   openssl rand -hex 32
   ```
3. أضفه في **Edge Functions → Secrets** باسم **`REWARD_SMS_GATEWAY_TOKEN`**.
4. انشر الدالة باسم **`reward-sms-gateway`** مع تعطيل **Verify JWT** (من لوحة التحكم أو عبر CLI):
   ```bash
   supabase functions deploy reward-sms-gateway --no-verify-jwt
   ```
5. اختبر رفض الطلبات غير المصرح بها (متوقع `HTTP 401`):
   ```bash
   curl -i -X POST "https://<PROJECT_REF>.supabase.co/functions/v1/reward-sms-gateway" \
     -H "Content-Type: application/json" \
     -d '{"action":"fetch_pending_rewards","limit":1}'
   ```
6. داخل تطبيق **Smart SMS Gateway → الإعدادات**:
   - فعّل **بوابة رسائل المكافآت المستقلة (`reward_sms_requests`)**.
   - أدخل اسم الدالة `reward-sms-gateway` ورمز `REWARD_SMS_GATEWAY_TOKEN` (يُحفظ مشفراً عبر Android Keystore AES/GCM).
   - اضغط **اختبار اتصال بوابة المكافآت** ثم **حفظ إعدادات المكافآت**.
