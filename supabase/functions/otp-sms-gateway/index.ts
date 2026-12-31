// Supabase Edge Function: otp-sms-gateway (zero external imports — uses built-in Deno.serve)
// Dedicated, fail-closed Edge Function for public.otp_requests ONLY.
// - Independent from reward-sms-gateway (public.reward_sms_requests) and get-subscribers (profiles/subscriptions).
// - Verifies SMS_GATEWAY_TOKEN in constant time on EVERY request (even when verify_jwt = false).
// - Keeps SUPABASE_SERVICE_ROLE_KEY strictly server-side; NEVER embed it in the Android APK.
// - Never opens public.otp_requests to anon/public SELECT or UPDATE.

const CORS_HEADERS: Record<string, string> = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, x-client-info, apikey, content-type, x-gateway-token",
  "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
};

const IDENTIFIER_REGEX = /^[a-zA-Z_][a-zA-Z0-9_]*$/;
const OTP_TABLE = "otp_requests";
const ALLOWED_OTP_STATUSES = new Set(["pending", "processing", "sent", "failed", "retrying"]);
const ALLOWED_SOURCE_APPS = new Set([
  "smart_worker",
  "smart_worker_account",
  "smart_worker_app",
  "smart-worker",
  "smartworker",
  "worker_account",
  "حساب العامل الذكي",
]);
const INVISIBLE_CHARS_REGEX = /[\u200B-\u200F\u202A-\u202E\u2060\uFEFF]/g;

function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: {
      ...CORS_HEADERS,
      "Content-Type": "application/json; charset=utf-8",
      "Cache-Control": "no-store",
    },
  });
}

function safeIdentifier(value: unknown, fallback: string): string {
  if (typeof value !== "string") return fallback;
  const trimmed = value.trim();
  return IDENTIFIER_REGEX.test(trimmed) ? trimmed : fallback;
}

function normalizeSourceApp(raw: unknown): string | null {
  if (typeof raw !== "string") return null;
  let cleaned = raw
    .replace(/\u00A0/g, " ")
    .replace(INVISIBLE_CHARS_REGEX, "")
    .trim()
    .replace(/\s+/g, " ");
  if (
    cleaned.length >= 2 &&
    ((cleaned.startsWith("\"") && cleaned.endsWith("\"")) ||
      (cleaned.startsWith("'") && cleaned.endsWith("'")))
  ) {
    cleaned = cleaned.slice(1, -1).trim();
  }
  return cleaned.length > 0 ? cleaned : null;
}

function isAllowedSourceApp(row: Record<string, unknown>): boolean {
  const raw = row["source_app"] ?? row["origin"] ?? row["app_source"];
  const normalized = normalizeSourceApp(raw);
  // Reject unknown/untrusted source names explicitly. If column is absent/null, only rows with is_authorized=true pass PostgREST filter.
  if (normalized === null) return true;
  return ALLOWED_SOURCE_APPS.has(normalized.toLowerCase());
}

function isAuthorizedFlagTrue(row: Record<string, unknown>): boolean {
  const val = row["is_authorized"];
  return val === true || val === "true" || val === "t" || val === 1;
}

function isMissingColumnError(text: string, colName: string): boolean {
  return (
    text.includes(colName) ||
    text.includes("PGRST204") ||
    text.includes("42703")
  );
}

async function constantTimeTokenEquals(provided: string, expected: string): Promise<boolean> {
  const enc = new TextEncoder();
  const [hashA, hashB] = await Promise.all([
    crypto.subtle.digest("SHA-256", enc.encode(provided)),
    crypto.subtle.digest("SHA-256", enc.encode(expected)),
  ]);
  const bytesA = new Uint8Array(hashA);
  const bytesB = new Uint8Array(hashB);
  if (bytesA.length !== bytesB.length) return false;
  let diff = 0;
  for (let i = 0; i < bytesA.length; i++) {
    diff |= bytesA[i] ^ bytesB[i];
  }
  return diff === 0;
}

function safeJsonParse(text: string): unknown {
  if (!text.trim()) return [];
  try {
    return JSON.parse(text);
  } catch {
    return [];
  }
}

Deno.serve(async (req: Request) => {
  if (req.method === "OPTIONS") {
    return new Response("ok", { headers: CORS_HEADERS });
  }

  if (req.method !== "POST") {
    return jsonResponse(
      { code: "METHOD_NOT_ALLOWED", message: "Only POST requests are allowed." },
      405,
    );
  }

  const supabaseUrl = (Deno.env.get("SUPABASE_URL") ?? "").trim().replace(/\/+$/, "");
  const serviceRoleKey = (Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") ?? "").trim();
  const gatewayTokenSecret = (Deno.env.get("SMS_GATEWAY_TOKEN") ?? "").trim();

  if (!supabaseUrl || !serviceRoleKey) {
    return jsonResponse(
      {
        code: "SERVER_MISCONFIGURED",
        message: "SUPABASE_URL or SUPABASE_SERVICE_ROLE_KEY is missing on server.",
      },
      500,
    );
  }

  if (!gatewayTokenSecret || gatewayTokenSecret.length < 16) {
    return jsonResponse(
      {
        code: "GATEWAY_TOKEN_NOT_CONFIGURED",
        message: "SMS_GATEWAY_TOKEN secret is missing or too short (min 16 chars) on Edge Function.",
      },
      500,
    );
  }

  // Always verify SMS_GATEWAY_TOKEN in constant time even with verify_jwt = false
  const providedToken = (req.headers.get("x-gateway-token") ?? "").trim();
  if (!providedToken) {
    return jsonResponse(
      { code: "INVALID_GATEWAY_TOKEN", message: "Missing x-gateway-token header." },
      401,
    );
  }
  const tokenOk = await constantTimeTokenEquals(providedToken, gatewayTokenSecret);
  if (!tokenOk) {
    return jsonResponse(
      { code: "INVALID_GATEWAY_TOKEN", message: "Invalid x-gateway-token header." },
      401,
    );
  }

  let body: Record<string, unknown> = {};
  try {
    const rawText = await req.text();
    if (rawText.trim()) {
      const parsed = JSON.parse(rawText);
      if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) {
        body = parsed as Record<string, unknown>;
      }
    }
  } catch {
    return jsonResponse({ code: "BAD_JSON", message: "Invalid JSON body." }, 400);
  }

  // Enforce strict target table isolation: ONLY public.otp_requests is allowed
  const requestedTable = typeof body["tableName"] === "string" ? body["tableName"].trim() : OTP_TABLE;
  if (requestedTable !== OTP_TABLE) {
    return jsonResponse(
      {
        code: "FORBIDDEN_TABLE",
        message: "otp-sms-gateway only allows access to public.otp_requests.",
      },
      403,
    );
  }

  const statusCol = safeIdentifier(body["statusCol"], "status");
  const action = typeof body["action"] === "string" ? body["action"].trim() : "fetch_pending_otp";
  const basePath = `${supabaseUrl}/rest/v1/${OTP_TABLE}`;
  const serviceHeaders = {
    apikey: serviceRoleKey,
    Authorization: `Bearer ${serviceRoleKey}`,
    Accept: "application/json",
  };

  try {
    // 1. Health check (returns counts only — never leaks OTP codes or phone numbers)
    if (action === "ping" || action === "health") {
      const [pendingRes, processingRes] = await Promise.all([
        fetch(`${basePath}?${encodeURIComponent(statusCol)}=in.(pending,PENDING)&is_authorized=eq.true&select=id,source_app&limit=100`, {
          method: "GET",
          headers: serviceHeaders,
        }),
        fetch(`${basePath}?${encodeURIComponent(statusCol)}=eq.processing&select=id,updated_at,created_at&limit=100`, {
          method: "GET",
          headers: serviceHeaders,
        }),
      ]);
      const pendingText = await pendingRes.text();
      if (!pendingRes.ok) {
        return jsonResponse(
          { code: "OTP_HEALTH_ERROR", details: pendingText.slice(0, 200) },
          pendingRes.status,
        );
      }
      const pendingParsed = safeJsonParse(pendingText);
      const pendingRows = Array.isArray(pendingParsed) ? (pendingParsed as Record<string, unknown>[]) : [];
      const allowedCount = pendingRows.filter(isAllowedSourceApp).length;
      const untrustedCount = pendingRows.length - allowedCount;

      let processingCount = 0;
      let stuckProcessingCount = 0;
      if (processingRes.ok) {
        const procParsed = safeJsonParse(await processingRes.text());
        const procRows = Array.isArray(procParsed) ? (procParsed as Record<string, unknown>[]) : [];
        processingCount = procRows.length;
        const staleCutoffMs = Date.now() - 3 * 60 * 1000;
        stuckProcessingCount = procRows.filter((row) => {
          const ts = typeof row["updated_at"] === "string"
            ? row["updated_at"]
            : (typeof row["created_at"] === "string" ? row["created_at"] : "");
          const parsedTs = ts ? Date.parse(ts) : NaN;
          return !Number.isNaN(parsedTs) && parsedTs <= staleCutoffMs;
        }).length;
      }

      return jsonResponse({
        ok: true,
        service: "otp-sms-gateway",
        table: OTP_TABLE,
        pending: allowedCount,
        processing: processingCount,
        stuck_processing: stuckProcessingCount,
        pendingAuthorizedCount: allowedCount,
        untrustedSourceCount: untrustedCount,
      });
    }

    // 2. Fetch authorized pending OTP requests ONLY (fail-closed: is_authorized=eq.true)
    if (action === "fetch_pending_otp" || action === "fetch_pending_requests") {
      const rawLimit = typeof body["limit"] === "number" ? body["limit"] : 20;
      const limit = Math.min(Math.max(Math.trunc(rawLimit), 1), 50);

      const queryPending = async (statusVal: string, orderByCreated: boolean) => {
        const orderPart = orderByCreated ? "&order=created_at.asc" : "";
        const qUrl =
          `${basePath}?${encodeURIComponent(statusCol)}=eq.${encodeURIComponent(statusVal)}` +
          `&is_authorized=eq.true${orderPart}&limit=${limit}`;
        const r = await fetch(qUrl, { method: "GET", headers: serviceHeaders });
        return { ok: r.ok, status: r.status, text: await r.text() };
      };

      let fetchRes = await queryPending("pending", true);
      if (!fetchRes.ok && isMissingColumnError(fetchRes.text, "created_at")) {
        fetchRes = await queryPending("pending", false);
      }
      if (!fetchRes.ok) {
        return jsonResponse(
          { code: "OTP_FETCH_ERROR", details: fetchRes.text.slice(0, 240) },
          fetchRes.status,
        );
      }

      let parsedRows = safeJsonParse(fetchRes.text);
      let rows = Array.isArray(parsedRows) ? (parsedRows as Record<string, unknown>[]) : [];

      if (rows.length === 0) {
        const upperRes = await queryPending("PENDING", false);
        if (upperRes.ok) {
          const upperParsed = safeJsonParse(upperRes.text);
          if (Array.isArray(upperParsed) && upperParsed.length > 0) {
            rows = upperParsed as Record<string, unknown>[];
          }
        }
      }

      // Secondary defense-in-depth: filter out any row where is_authorized is not strictly true or source_app is untrusted
      const authorizedRows: Record<string, unknown>[] = [];
      let unauthorizedPendingCount = 0;
      let untrustedSourceCount = 0;

      for (const row of rows) {
        if (!isAuthorizedFlagTrue(row)) {
          unauthorizedPendingCount++;
          continue;
        }
        if (!isAllowedSourceApp(row)) {
          untrustedSourceCount++;
          continue;
        }
        authorizedRows.push(row);
      }

      // Count-only diagnostic when authorized queue looks empty (never returns unauthorized OTP codes or phones)
      if (authorizedRows.length === 0 && unauthorizedPendingCount === 0 && untrustedSourceCount === 0) {
        try {
          const diagUrl =
            `${basePath}?${encodeURIComponent(statusCol)}=in.(pending,PENDING)` +
            `&or=(is_authorized.eq.false,is_authorized.is.null)&select=id&limit=25`;
          const diagRes = await fetch(diagUrl, { method: "GET", headers: serviceHeaders });
          if (diagRes.ok) {
            const diagParsed = safeJsonParse(await diagRes.text());
            if (Array.isArray(diagParsed)) {
              unauthorizedPendingCount = diagParsed.length;
            }
          }
        } catch {
          // Diagnostic count is best-effort only
        }
      }

      return jsonResponse({
        service: "otp-sms-gateway",
        requests: authorizedRows,
        unauthorizedPendingCount,
        untrustedSourceCount,
      });
    }

    // 3. Atomically claim a single authorized pending OTP request (prevents duplicate dispatch)
    if (action === "claim_otp" || action === "claim_request") {
      const remoteId = typeof body["remoteId"] === "string" ? body["remoteId"].trim().slice(0, 120) : "";
      const deviceId = typeof body["gatewayId"] === "string" ? body["gatewayId"].trim().slice(0, 64) : "";
      const expectedRaw = typeof body["expectedStatus"] === "string" ? body["expectedStatus"].trim() : "pending";
      const expectedStatus = expectedRaw === "PENDING" ? "PENDING" : "pending";

      if (!remoteId) {
        return jsonResponse({ code: "INVALID_REMOTE_ID", message: "Missing remoteId." }, 400);
      }

      // Fail-closed: ONLY claim rows that are still pending AND explicitly is_authorized=true
      const claimUrl =
        `${basePath}?id=eq.${encodeURIComponent(remoteId)}` +
        `&${encodeURIComponent(statusCol)}=eq.${encodeURIComponent(expectedStatus)}` +
        `&is_authorized=eq.true`;

      const patchHeaders = {
        ...serviceHeaders,
        "Content-Type": "application/json",
        Prefer: "return=representation",
      };

      let res = await fetch(claimUrl, {
        method: "PATCH",
        headers: patchHeaders,
        body: JSON.stringify({
          [statusCol]: "processing",
          ...(deviceId ? { gateway_id: deviceId } : {}),
        }),
      });
      let text = await res.text();

      if (!res.ok && isMissingColumnError(text, "gateway_id")) {
        res = await fetch(claimUrl, {
          method: "PATCH",
          headers: patchHeaders,
          body: JSON.stringify({ [statusCol]: "processing" }),
        });
        text = await res.text();
      }

      if (!res.ok) {
        return jsonResponse({ code: "OTP_CLAIM_ERROR", details: text.slice(0, 200) }, res.status);
      }

      const claimedRows = safeJsonParse(text);
      const claimedRow = Array.isArray(claimedRows) && claimedRows.length > 0
        ? (claimedRows[0] as Record<string, unknown>)
        : null;

      return jsonResponse({
        service: "otp-sms-gateway",
        claimed: claimedRow !== null,
        id: remoteId,
        status: claimedRow ? String(claimedRow[statusCol] ?? "processing") : null,
      });
    }

    // 4. Report final or intermediate SMS delivery status back to public.otp_requests
    if (action === "report_otp_status" || action === "report_status") {
      const remoteId = typeof body["remoteId"] === "string" ? body["remoteId"].trim().slice(0, 120) : "";
      const status = typeof body["remoteStatus"] === "string" ? body["remoteStatus"].trim() : "";
      const attemptId = typeof body["attemptId"] === "string" ? body["attemptId"].trim().slice(0, 80) : "";
      const isUncertain = body["isUncertain"] === true;

      if (!remoteId || !ALLOWED_OTP_STATUSES.has(status)) {
        return jsonResponse(
          { code: "INVALID_STATUS_PAYLOAD", message: "Invalid OTP status update payload." },
          400,
        );
      }

      const payload: Record<string, unknown> = { [statusCol]: status };
      if (typeof body["retryCount"] === "number" && Number.isFinite(body["retryCount"])) {
        payload["retry_count"] = Math.max(0, Math.trunc(body["retryCount"]));
      }
      if (typeof body["errorMessage"] === "string") {
        payload["error_message"] = body["errorMessage"].slice(0, 240);
      } else if (body["errorMessage"] === null) {
        payload["error_message"] = null;
      }
      if (typeof body["sentAtIso"] === "string" && body["sentAtIso"].trim()) {
        payload["sent_at"] = body["sentAtIso"].trim();
      }
      if (typeof body["simLabel"] === "string" && body["simLabel"].trim()) {
        payload["sim_info"] = body["simLabel"].trim().slice(0, 80);
      }
      if (typeof body["gatewayId"] === "string" && body["gatewayId"].trim()) {
        payload["gateway_id"] = body["gatewayId"].trim().slice(0, 64);
      }
      if (typeof body["templateKey"] === "string" && body["templateKey"].trim()) {
        payload["template_key"] = body["templateKey"].trim().slice(0, 80);
      }
      if (typeof body["templateVersion"] === "number" && Number.isFinite(body["templateVersion"])) {
        payload["template_version"] = Math.max(0, Math.trunc(body["templateVersion"]));
      }
      if (typeof body["providerMessageId"] === "string" && body["providerMessageId"].trim()) {
        payload["provider_message_id"] = body["providerMessageId"].trim().slice(0, 120);
      }
      if (attemptId) {
        payload["attempt_id"] = attemptId;
      }
      if (status === "sent") {
        payload["is_uncertain"] = false;
      } else if (status === "pending") {
        payload["is_uncertain"] = false;
      } else if (isUncertain) {
        payload["is_uncertain"] = true;
      }

      // Never downgrade an already 'sent' OTP row back to processing/retrying/failed.
      // Only allow reverting back to 'pending' if the row is still 'processing' with sent_at IS NULL
      // (used strictly when no active/ready SIM existed before calling SmsManager).
      const guardSent = status === "pending"
        ? `&${encodeURIComponent(statusCol)}=eq.processing&sent_at=is.null`
        : (status === "sent" ? "" : `&${encodeURIComponent(statusCol)}=neq.sent`);
      // Reject late callbacks from an older attempt_id when the row already tracks a newer attempt_id
      const guardAttempt = attemptId
        ? `&or=(attempt_id.is.null,attempt_id.eq.${encodeURIComponent(attemptId)})`
        : "";
      const baseUpdateUrl = `${basePath}?id=eq.${encodeURIComponent(remoteId)}${guardSent}`;
      const patchHeaders = {
        ...serviceHeaders,
        "Content-Type": "application/json",
        Prefer: "return=representation",
      };

      const optionalCols = [
        "provider_message_id",
        "template_version",
        "template_key",
        "attempt_id",
        "is_uncertain",
        "gateway_id",
        "sim_info",
        "retry_count",
        "error_message",
        "sent_at",
      ];
      let currentPayload: Record<string, unknown> = { ...payload };
      let includeAttemptGuard = Boolean(attemptId) && status !== "pending";
      let res = await fetch(`${baseUpdateUrl}${includeAttemptGuard ? guardAttempt : ""}`, {
        method: "PATCH",
        headers: patchHeaders,
        body: JSON.stringify(currentPayload),
      });
      let text = await res.text();

      // Iteratively strip ONLY the specific missing optional column(s) so sent_at, sim_info,
      // error_message, retry_count, and gateway_id are preserved whenever present in the schema.
      for (let retry = 0; retry < optionalCols.length && !res.ok; retry++) {
        const isMissingCol = text.includes("PGRST204") || text.includes("42703") || text.includes("does not exist");
        const offending = optionalCols.filter((col) => text.includes(col));
        if (!isMissingCol && offending.length === 0) {
          return jsonResponse({ code: "OTP_STATUS_ERROR", details: text.slice(0, 200) }, res.status);
        }
        let changed = false;
        if (offending.length > 0) {
          for (const col of offending) {
            if (col in currentPayload) {
              delete currentPayload[col];
              changed = true;
            }
            if (col === "attempt_id" && includeAttemptGuard) {
              includeAttemptGuard = false;
              changed = true;
            }
          }
        }
        if (!changed) {
          // Unknown missing optional column: preserve core tracking fields first before minimal fallback
          if (includeAttemptGuard) {
            includeAttemptGuard = false;
            changed = true;
          } else if ("attempt_id" in currentPayload || "is_uncertain" in currentPayload || "sim_info" in currentPayload || "gateway_id" in currentPayload) {
            delete currentPayload["attempt_id"];
            delete currentPayload["is_uncertain"];
            delete currentPayload["sim_info"];
            delete currentPayload["gateway_id"];
            changed = true;
          } else {
            currentPayload = { [statusCol]: status };
            changed = true;
          }
        }
        if (!changed) break;
        res = await fetch(`${baseUpdateUrl}${includeAttemptGuard ? guardAttempt : ""}`, {
          method: "PATCH",
          headers: patchHeaders,
          body: JSON.stringify(currentPayload),
        });
        text = await res.text();
        if (!res.ok && Object.keys(currentPayload).length === 1) {
          return jsonResponse({ code: "OTP_STATUS_ERROR", details: text.slice(0, 200) }, res.status);
        }
      }

      if (!res.ok) {
        return jsonResponse({ code: "OTP_STATUS_ERROR", details: text.slice(0, 200) }, res.status);
      }

      const updatedRows = safeJsonParse(text);
      const updated = Array.isArray(updatedRows) && updatedRows.length > 0;
      return jsonResponse({
        service: "otp-sms-gateway",
        updated,
        id: remoteId,
        status,
        ...(attemptId ? { attemptId } : {}),
        ...(!updated && (attemptId || status !== "sent") ? { staleAttemptOrSent: true } : {}),
      });
    }

    return jsonResponse({ code: "UNKNOWN_ACTION", message: "Unsupported action." }, 400);
  } catch (err) {
    const message = err instanceof Error ? err.message : "Unexpected server error";
    return jsonResponse({ code: "INTERNAL_ERROR", message: message.slice(0, 200) }, 500);
  }
});
