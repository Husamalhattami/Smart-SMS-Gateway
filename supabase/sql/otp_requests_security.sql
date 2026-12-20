-- ============================================================================
-- ملف SQL مقترح للمراجعة والتنفيذ اليدوي في Supabase SQL Editor
-- لم يُنفَّذ هذا الملف على قاعدة البيانات تلقائياً.
--
-- الهدف: حماية جدول public.otp_requests وعدم فتحه للقراءة العامة (anon)،
-- مع ضمان توافق أعمدة التتبع مع دالة Edge Function المستقلة: otp-sms-gateway.
-- لا يمس هذا الملف جدول public.reward_sms_requests ولا جداول الاشتراكات/المكافآت.
-- ============================================================================

-- 1) التأكد من وجود أعمدة التفويض والتتبع دون حذف أو تعديل أي بيانات حالية
ALTER TABLE public.otp_requests
  ADD COLUMN IF NOT EXISTS source_app text,
  ADD COLUMN IF NOT EXISTS is_authorized boolean NOT NULL DEFAULT false,
  ADD COLUMN IF NOT EXISTS retry_count integer NOT NULL DEFAULT 0,
  ADD COLUMN IF NOT EXISTS error_message text,
  ADD COLUMN IF NOT EXISTS gateway_id text,
  ADD COLUMN IF NOT EXISTS sim_info text,
  ADD COLUMN IF NOT EXISTS sent_at timestamptz;

-- 2) التأكد من أن القيمة الافتراضية للتفويض آمنة (fail-closed: false)
ALTER TABLE public.otp_requests
  ALTER COLUMN is_authorized SET DEFAULT false;

-- 3) فهرس سريع للطلبات المعلقة والمصرح بها فقط
CREATE INDEX IF NOT EXISTS idx_otp_requests_pending_authorized
  ON public.otp_requests (status, created_at ASC)
  WHERE status IN ('pending', 'PENDING') AND is_authorized = true;

-- 4) تفعيل RLS ومنع anon و authenticated من قراءة أو تعديل رموز التحقق مباشرة
-- ملاحظة: دالة otp-sms-gateway تعمل على الخادم بمفتاح SUPABASE_SERVICE_ROLE_KEY
-- وتتجاوز RLS بأمان بعد التحقق الصارم من رمز SMS_GATEWAY_TOKEN.
ALTER TABLE public.otp_requests ENABLE ROW LEVEL SECURITY;

REVOKE SELECT, UPDATE, DELETE ON TABLE public.otp_requests FROM anon, authenticated;

-- 5) استعلامات فحص آمنة (قراءة فقط — لا تكشف قيم otp_code أو أرقام الهواتف)
-- أ) عدد الطلبات حسب الحالة والتفويض والمصدر:
SELECT
  status,
  is_authorized,
  COALESCE(source_app, '<NULL>') AS source_app,
  COUNT(*) AS total
FROM public.otp_requests
GROUP BY status, is_authorized, COALESCE(source_app, '<NULL>')
ORDER BY total DESC;

-- ب) فحص سياسات RLS الحالية على جدول public.otp_requests:
SELECT
  policyname,
  cmd,
  roles,
  qual,
  with_check
FROM pg_policies
WHERE schemaname = 'public' AND tablename = 'otp_requests';

-- ج) فحص صلاحيات الأدوار على الجدول:
SELECT
  grantee,
  privilege_type
FROM information_schema.role_table_grants
WHERE table_schema = 'public'
  AND table_name = 'otp_requests'
  AND grantee IN ('anon', 'authenticated', 'service_role')
ORDER BY grantee, privilege_type;
