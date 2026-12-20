# نشر دالة `get-subscribers` على Supabase

تقوم هذه الدالة بجلب بيانات المشتركين بأمان من الجداول:
- `profiles` (دون إرجاع البريد الإلكتروني `email` ودون منح `anon` صلاحية قراءة الجدول)
- `subscriptions`
- `subscription_plans`

تُستخدم `SUPABASE_SERVICE_ROLE_KEY` **على الخادم فقط** داخل Supabase Edge Function، بينما يرسل تطبيق Android رمزاً مخصصاً `x-gateway-token` محفوظاً ومشفّراً داخل الجهاز.

## الطريقة 1: النشر مباشرة من لوحة تحكم Supabase (الأسهل — دون تثبيت CLI)

1. افتح مشروعك في **Supabase Dashboard** ← **Edge Functions**.
2. اضغط **Deploy a new function** ← **Via Editor**.
3. اجعل اسم الدالة: `get-subscribers`.
4. الصق محتوى الملف `supabase/functions/get-subscribers/index.ts` بالكامل ثم اضغط **Deploy function**.
5. من إعدادات الدالة (**Details / Settings**): عطّل خيار **Verify JWT** (لأن الدالة تتحقق بنفسها من `x-gateway-token` بالزمن الثابت). يمكنك إبقاؤه مفعلاً إن أردت فحص مفتاح `anon` أيضاً.
6. افتح **Edge Functions** ← **Secrets** ← **Add new secret**:
   - **Name**: `SMS_GATEWAY_TOKEN`
   - **Value**: رمز عشوائي قوي (32+ حرفاً) تُولّده على جهازك (مثال: `openssl rand -hex 32`).

> ملاحظة: متغيرا `SUPABASE_URL` و `SUPABASE_SERVICE_ROLE_KEY` متاحان تلقائياً داخل Edge Functions في Supabase ولا تحتاج إضافتهما يدوياً.

## الطريقة 2: النشر عبر Supabase CLI

```bash
# 1. تسجيل الدخول وربط المشروع (استبدل <PROJECT_REF> بمعرّف مشروعك)
supabase login
supabase link --project-ref <PROJECT_REF>

# 2. توليد وتعيين رمز سري قوي خاص ببوابة المشتركين
TOKEN=$(openssl rand -hex 32)
supabase secrets set SMS_GATEWAY_TOKEN="$TOKEN"
echo "$TOKEN"   # انسخ هذه القيمة إلى إعدادات تطبيق Android ثم امسح الشاشة

# 3. نشر الدالة
supabase functions deploy get-subscribers --no-verify-jwt
```

## اختبار الدالة بعد النشر

```bash
# استبدل <PROJECT_REF> و <ANON_KEY> و <SMS_GATEWAY_TOKEN>
curl -i -X POST "https://<PROJECT_REF>.supabase.co/functions/v1/get-subscribers" \
  -H "apikey: <ANON_KEY>" \
  -H "Authorization: Bearer <ANON_KEY>" \
  -H "x-gateway-token: <SMS_GATEWAY_TOKEN>" \
  -H "Content-Type: application/json" \
  -d '{"action":"list"}'
```

- النتيجة المتوقعة عند النجاح: `HTTP 200` وكائن JSON يحتوي على `profiles`, `subscriptions`, `plans`.
- عند إرسال رمز خاطئ أو بدونه: `HTTP 401` مع `INVALID_GATEWAY_TOKEN`.

## إعداد تطبيق Android

1. افتح تبويب **الإعدادات** في التطبيق.
2. تأكد أن **Supabase anon Key** هو مفتاح **`anon` (public)** فقط (وليس `service_role`).
3. في قسم **ربط مشتركي «حساب العامل الذكي»**:
   - اسم الدالة: `get-subscribers`
   - `SMS_GATEWAY_TOKEN`: الصق نفس الرمز الذي عيّنته في **Edge Functions → Secrets**.
4. اضغط **حفظ وتحديث المشتركين** ثم افتح تبويب **المشتركون**.

## استقبال طلبات رسائل المكافآت عبر نفس الدالة (`otp_requests`)

تدعم النسخة المحدّثة من `get-subscribers` أيضاً الإجراءات التالية المحمية بنفس رمز `x-gateway-token` (وترفض أي وصول إلى `profiles` أو `subscriptions` أو `subscription_plans` أو `rewards` برمز `403 FORBIDDEN_TABLE`):
- `fetch_pending_requests`
- `claim_request`
- `report_status`

لإضافة أعمدة المكافآت والتحقق من المصدر إلى جدول `public.otp_requests` دون التأثير على طلبات OTP الحالية:

```sql
ALTER TABLE public.otp_requests
  ADD COLUMN IF NOT EXISTS request_type text DEFAULT 'OTP',
  ADD COLUMN IF NOT EXISTS recipient_name text,
  ADD COLUMN IF NOT EXISTS reward_type text,
  ADD COLUMN IF NOT EXISTS reward_value text,
  ADD COLUMN IF NOT EXISTS reward_reason text,
  ADD COLUMN IF NOT EXISTS reward_details text,
  ADD COLUMN IF NOT EXISTS source_app text,
  ADD COLUMN IF NOT EXISTS is_authorized boolean NOT NULL DEFAULT false; -- fail-closed: يجب أن يضبط الخادم/SMS Hook القيمة true صراحةً
```

> **ملاحظة أمنية:** لا تجعل القيمة الافتراضية `DEFAULT true` حتى لا يُفوَّض أي صف يُدرَج دون تفويض صريح. يجب أن يضبط **SMS Hook** (باستخدام صلاحية الخادم `service_role` أو `SECURITY DEFINER`) القيم `source_app = 'smart_worker'` و`request_type = 'otp'` و`is_authorized = true` عند إنشاء طلب OTP مشروع.
