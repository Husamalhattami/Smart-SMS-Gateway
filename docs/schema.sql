-- Reference Supabase Schema for Smart SMS Gateway (DO NOT execute from Android app)
-- Apply manually in Supabase SQL Editor after reviewing with your project owner.
-- All tables enforce Row Level Security (RLS) and revoke direct access from anon/authenticated.
-- The Android app communicates strictly via authenticated Edge Functions (otp-sms-gateway / reward-sms-gateway)
-- using x-gateway-token and server-side SUPABASE_SERVICE_ROLE_KEY.

-- 1) Unified OTP dispatch queue
CREATE TABLE IF NOT EXISTS public.otp_requests (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  phone text NOT NULL,
  otp_code text,
  message text,
  request_type text NOT NULL DEFAULT 'otp',
  template_key text,
  template_version integer,
  purpose text,
  expiry_minutes integer,
  recipient_name text,
  reward_type text,
  reward_value text,
  reward_reason text,
  reward_details text,
  source_app text NOT NULL DEFAULT 'smart_worker_account',
  is_authorized boolean NOT NULL DEFAULT false,
  status text NOT NULL DEFAULT 'pending',
  retry_count integer NOT NULL DEFAULT 0,
  error_message text,
  gateway_id text,
  sim_info text,
  attempt_id text,
  provider_message_id text,
  is_uncertain boolean NOT NULL DEFAULT false,
  idempotency_key text,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  sent_at timestamptz
);

CREATE INDEX IF NOT EXISTS idx_otp_requests_status_created
  ON public.otp_requests (status, created_at ASC);

CREATE UNIQUE INDEX IF NOT EXISTS idx_otp_requests_idempotency_key
  ON public.otp_requests (idempotency_key)
  WHERE idempotency_key IS NOT NULL;

ALTER TABLE public.otp_requests ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON TABLE public.otp_requests FROM anon, authenticated;

-- 2) Optional cross-device marketing opt-out registry
CREATE TABLE IF NOT EXISTS public.sms_opt_outs (
  phone_normalized text PRIMARY KEY,
  subscriber_name text,
  reason text,
  created_at timestamptz NOT NULL DEFAULT now()
);

ALTER TABLE public.sms_opt_outs ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON TABLE public.sms_opt_outs FROM anon, authenticated;

-- 3) Optional cross-device campaign deduplication lock
CREATE TABLE IF NOT EXISTS public.sms_campaign_dispatches (
  dispatch_key text PRIMARY KEY,
  campaign_id text NOT NULL,
  phone_normalized text NOT NULL,
  subscriber_id text,
  gateway_id text,
  status text NOT NULL DEFAULT 'claimed',
  error_message text,
  created_at timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_sms_dispatches_campaign_phone
  ON public.sms_campaign_dispatches (campaign_id, phone_normalized);

ALTER TABLE public.sms_campaign_dispatches ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON TABLE public.sms_campaign_dispatches FROM anon, authenticated;

-- 4) Safe read-only queue health RPC (returns aggregate counts ONLY — never leaks OTP codes or phones)
CREATE OR REPLACE FUNCTION public.otp_gateway_health()
RETURNS jsonb
LANGUAGE sql
SECURITY DEFINER
SET search_path = public
AS $$
  SELECT jsonb_build_object(
    'pending', COUNT(*) FILTER (WHERE status IN ('pending', 'PENDING') AND is_authorized = true),
    'processing', COUNT(*) FILTER (WHERE status = 'processing'),
    'stuck_processing', COUNT(*) FILTER (
      WHERE status = 'processing'
        AND COALESCE(updated_at, created_at) <= now() - interval '3 minutes'
    )
  )
  FROM public.otp_requests;
$$;

REVOKE ALL ON FUNCTION public.otp_gateway_health() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.otp_gateway_health() TO anon, authenticated, service_role;
