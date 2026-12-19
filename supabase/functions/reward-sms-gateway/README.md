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
2. **الرفض افتراضياً (`is_authorized NOT NULL DEFAULT false`)**: لا يتم جلب (`fetch_pending_rewards`) ولا حجز (`claim_reward_request`) ولا تحديث (`report_reward_status`) أي صف ما لم تكن قيمته `is_authorized = true` صراحةً.
3. **لا يوجد `service_role` أو سر ثابت داخل APK**: الدالة وحدها تقرأ `SUPABASE_SERVICE_ROLE_KEY` من بيئة خادم Supabase، وتتحقق من `x-gateway-token` مقابل `REWARD_SMS_GATEWAY_TOKEN` (16+ حرفاً) بالزمن الثابت (`SHA-256`) **قبل** أي عملية حتى مع `verify_jwt = false`.
4. **حصر الجدول والأعمدة وعدم المساس بـ `SENT`**: الدالة مثبّتة برمجياً على `public.reward_sms_requests` فقط، وترفض تحديث صفوف حالتها `SENT` (`status=neq.SENT`)، وتحدّث حقول التتبع فقط (`status`, `retry_count`, `error_message`, `sent_at`, `external_message_id`, `gateway_id`, `sim_info`, `next_retry_at`, `updated_at`).
5. **منع التكرار**:
   - الاستحواذ الذري `PATCH ...?id=eq.<id>&status=in.(PENDING,RETRY)&is_authorized=eq.true` → `PROCESSING` مع `Prefer: return=representation`.
   - فحص محلي فريد في Room باستخدام `remoteId = "reward:<id>"` ومنع إعادة إرسال أي رسالة حالتها `SENT` أو `SENDING` أو استنفدت `max_retries` أو رُفضت كغير مصرح بها.
6. **توضيح `external_message_id`**: معرّف تتبع داخلي تولّده البوابة محلياً (`gw-rwd-<requestId|id>`)، **وليس معرّف شركة الاتصالات** لأن `SmsManager` لا يُرجع معرّف شبكة.

## آلية توزيع `REWARD_SMS_GATEWAY_TOKEN` بأمان إلى الهاتف
- **لا تضع الرمز داخل GitHub أو `BuildConfig` أو ملفات الموارد أو APK أبداً.**
- ولّد الرمز خارجياً: `openssl rand -hex 32`.
- اضبطه في **Supabase → Edge Functions → Secrets** باسم `REWARD_SMS_GATEWAY_TOKEN`.
- سلّمه لهاتف البوابة المخصص **خارج الشيفرة** (عبر مدير كلمات مرور، أو مسح QR محلي مشفّر، أو إدخال يدوي مباشر في شاشة الإعدادات).
- داخل الجهاز، يُشفّر الرمز ويُحفظ محلياً في **Android Keystore (`AES/GCM/NoPadding`)**.
- عند فقدان الهاتف أو الشك في تسرب الرمز، **دوّر السر فوراً** في Supabase Secrets وأعد إدخاله على الهاتف المعتمد فقط.

## خطوات النشر اليدوية (بعد المراجعة)
1. نفّذ `supabase/sql/reward_sms_requests.sql` في **Supabase SQL Editor**.
2. ولّد سراً قوياً مستقلاً:
   ```bash
   openssl rand -hex 32
   ```
3. أضفه في **Edge Functions → Secrets** باسم **`REWARD_SMS_GATEWAY_TOKEN`**.
4. انشر الدالة باسم **`reward-sms-gateway`** مع تعطيل **Verify JWT**:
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
   - أدخل اسم الدالة `reward-sms-gateway` ورمز `REWARD_SMS_GATEWAY_TOKEN`.
   - اضغط **اختبار اتصال بوابة المكافآت** ثم **حفظ إعدادات المكافآت**.
