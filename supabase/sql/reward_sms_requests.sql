-- ============================================================================
-- ملف SQL مقترح لجدول طلبات رسائل المكافآت المستقل: public.reward_sms_requests
-- تنبيه: هذا الملف للمراجعة فقط — لم يتم تنفيذه تلقائياً على قاعدة البيانات.
--
-- المبادئ الأمنية والتصميمية:
-- 1. منفصل تماماً عن جدول طلبات OTP (public.otp_requests).
-- 2. لا يمنح مكافآت ولا يعدّل جداول profiles أو subscriptions أو subscription_plans.
-- 3. RLS مفعّل ومغلق أمام دور anon؛ الوصول يتم فقط عبر Edge Function
--    (reward-sms-gateway) باستخدام SUPABASE_SERVICE_ROLE_KEY على الخادم فقط.
-- 4. العمود external_message_id يمثل معرّف تتبع داخلي تولّده البوابة محلياً
--    (مثال: gw-rwd-<id>)، وليس معرّف شبكة/شركة الاتصالات لأن Android SmsManager
--    لا يُرجع معرّف رسالة من مزود الخدمة.
-- ============================================================================

CREATE TABLE IF NOT EXISTS public.reward_sms_requests (
  -- المعرّف الفريد للصف (UUID أو يمكن تغييره إلى bigint حسب بنية مشروعكم)
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),

  -- معرّف طلب فريد اختياري من تطبيق «حساب العامل الذكي» لمنع التكرار عند إعادة الإرسال
  request_id text UNIQUE,

  -- بيانات المستفيد (لا يُسمح بوضع بريد إلكتروني كرقم هاتف)
  phone text NOT NULL,
  recipient_name text,

  -- بيانات المكافأة المنظمة لتنسيق نص SMS واضح وآمن داخل البوابة
  reward_type text,
  reward_value text,
  reward_reason text,
  reward_details text,

  -- نص اختياري جاهز (يُستخدم كبديل إذا لم تُرسل حقول المكافأة المنظمة)
  message text,

  -- التحقق من مصدر الطلب وتفويضه قبل الإرسال (مرفوض افتراضياً: fail-closed)
  source_app text NOT NULL DEFAULT 'smart_worker',
  is_authorized boolean NOT NULL DEFAULT false,

  -- دورة حياة الطلب (أحرف كبيرة)
  status text NOT NULL DEFAULT 'PENDING'
    CHECK (status IN ('PENDING', 'PROCESSING', 'RETRY', 'SENT', 'FAILED')),
  retry_count integer NOT NULL DEFAULT 0 CHECK (retry_count >= 0),
  max_retries integer NOT NULL DEFAULT 3 CHECK (max_retries >= 0 AND max_retries <= 10),
  next_retry_at timestamptz,
  error_message text,

  -- بيانات التتبع بعد المعالجة عبر شريحة الهاتف
  external_message_id text UNIQUE, -- معرّف تتبع داخلي من البوابة (ليس معرّف شركة الاتصالات)
  gateway_id text,
  sim_info text,
  sent_at timestamptz,

  -- التوقيتات
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now()
);

-- فهرس لتسريع جلب الطلبات المصرح بها المعلقة/المؤجلة بالترتيب الزمني
CREATE INDEX IF NOT EXISTS idx_reward_sms_requests_status_created
  ON public.reward_sms_requests (status, created_at ASC)
  WHERE status IN ('PENDING', 'RETRY') AND is_authorized = true;

-- تحديث updated_at تلقائياً عند كل تعديل
CREATE OR REPLACE FUNCTION public.set_reward_sms_requests_updated_at()
RETURNS trigger
LANGUAGE plpgsql
AS $$
BEGIN
  NEW.updated_at = now();
  RETURN NEW;
END;
$$;

DROP TRIGGER IF EXISTS trg_reward_sms_requests_updated_at ON public.reward_sms_requests;
CREATE TRIGGER trg_reward_sms_requests_updated_at
  BEFORE UPDATE ON public.reward_sms_requests
  FOR EACH ROW
  EXECUTE FUNCTION public.set_reward_sms_requests_updated_at();

-- تفعيل Row Level Security وإلغاء أي وصول لدور anon/public
ALTER TABLE public.reward_sms_requests ENABLE ROW LEVEL SECURITY;

REVOKE ALL ON TABLE public.reward_sms_requests FROM anon;
REVOKE ALL ON TABLE public.reward_sms_requests FROM public;

-- ============================================================================
-- نموذج اختبار آمن (مُعلّق — شغّله يدوياً بعد المراجعة والنشر برقمك الشخصي فقط)
-- لن يمنح أي مكافأة فعلية ولن يمس أي حساب مستخدم.
-- ============================================================================
/*
INSERT INTO public.reward_sms_requests (
  request_id,
  phone,
  recipient_name,
  reward_type,
  reward_value,
  reward_reason,
  reward_details,
  source_app,
  is_authorized,
  status
) VALUES (
  'test-reward-001',
  '77XXXXXXX', -- استبدله برقم هاتفك الشخصي للاختبار فقط
  'مستخدم تجريبي',
  'مكافأة اختبار',
  '0 ريال - اختبار فقط',
  'التحقق من ربط reward_sms_requests',
  'رسالة اختبار تقنية لا يترتب عليها أي رصيد فعلي',
  'smart_worker',
  true,
  'PENDING'
)
RETURNING id, request_id, phone, status, created_at;
*/
