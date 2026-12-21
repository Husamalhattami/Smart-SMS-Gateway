-- ============================================================================
-- ملف SQL مقترح للمراجعة والتنفيذ اليدوي في Supabase SQL Editor
-- لم يُنفَّذ هذا الملف على قاعدة البيانات تلقائياً.
--
-- الهدف: حماية جدول public.otp_requests وعدم فتحه للقراءة العامة (anon)،
-- مع ضمان توافق أعمدة التتبع مع دالة Edge Function المستقلة: otp-sms-gateway.
-- لا يمس هذا الملف جدول public.reward_sms_requests ولا جداول الاشتراكات/المكافآت.
-- ============================================================================

-- 1) التأكد من وجود أعمدة التفويض والتتبع ومنع التكرار دون حذف أو تعديل أي بيانات حالية
ALTER TABLE public.otp_requests
  ADD COLUMN IF NOT EXISTS source_app text,
  ADD COLUMN IF NOT EXISTS is_authorized boolean NOT NULL DEFAULT false,
  ADD COLUMN IF NOT EXISTS retry_count integer NOT NULL DEFAULT 0,
  ADD COLUMN IF NOT EXISTS error_message text,
  ADD COLUMN IF NOT EXISTS gateway_id text,
  ADD COLUMN IF NOT EXISTS sim_info text,
  ADD COLUMN IF NOT EXISTS sent_at timestamptz,
  ADD COLUMN IF NOT EXISTS attempt_id text,
  ADD COLUMN IF NOT EXISTS is_uncertain boolean NOT NULL DEFAULT false,
  ADD COLUMN IF NOT EXISTS idempotency_key text;

-- 2) التأكد من أن القيمة الافتراضية للتفويض آمنة (fail-closed: false)
ALTER TABLE public.otp_requests
  ALTER COLUMN is_authorized SET DEFAULT false;

-- 3) فهرس سريع للطلبات المعلقة والمصرح بها فقط
CREATE INDEX IF NOT EXISTS idx_otp_requests_pending_authorized
  ON public.otp_requests (status, created_at ASC)
  WHERE status IN ('pending', 'PENDING') AND is_authorized = true;

-- 3ب) فهرس فريد لمنع تكرار الطلب بنفس مفتاح منع التكرار (idempotency_key) من «حساب العامل الذكي»
CREATE UNIQUE INDEX IF NOT EXISTS idx_otp_requests_idempotency_key
  ON public.otp_requests (idempotency_key)
  WHERE idempotency_key IS NOT NULL;

-- 3ج) حماية اختيارية (للمراجعة اليدوية قبل التفعيل) لمنع إدراج نفس رمز التحقق لنفس الرقم خلال 120 ثانية
-- (معلّقة عمداً لتتأكد أولاً من تطابق أسماء أعمدة created_at و phone و otp_code في مشروعك):
/*
CREATE OR REPLACE FUNCTION public.prevent_duplicate_recent_otp()
RETURNS trigger
LANGUAGE plpgsql
AS $$
BEGIN
  IF EXISTS (
    SELECT 1
    FROM public.otp_requests r
    WHERE r.phone = NEW.phone
      AND r.otp_code = NEW.otp_code
      AND r.status IN ('pending', 'PENDING', 'processing', 'retrying', 'sent', 'SENT')
      AND r.created_at >= (now() - interval '120 seconds')
  ) THEN
    -- تجاهل الإدراج المكرر بصمت دون كسر استدعاء الـ Hook
    RETURN NULL;
  END IF;
  RETURN NEW;
END;
$$;

DROP TRIGGER IF EXISTS trg_prevent_duplicate_recent_otp ON public.otp_requests;
CREATE TRIGGER trg_prevent_duplicate_recent_otp
  BEFORE INSERT ON public.otp_requests
  FOR EACH ROW
  EXECUTE FUNCTION public.prevent_duplicate_recent_otp();
*/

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
