// Supabase Edge Function: get-subscribers (zero external imports — uses built-in Deno.serve)

const CORS_HEADERS: Record<string, string> = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, x-client-info, apikey, content-type, x-gateway-token",
  "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
};

const IDENTIFIER_REGEX = /^[a-zA-Z_][a-zA-Z0-9_]*$/;
const FORBIDDEN_PHONE_COLUMNS = new Set([
  "email",
  "user_email",
  "mail",
  "contact_email",
  "e_mail",
]);
const ALLOWED_DISPATCH_STATUSES = new Set(["claimed", "sent", "failed", "retrying"]);
const ALLOWED_QUEUE_STATUSES = new Set(["processing", "sent", "failed", "retrying"]);
const PROTECTED_CORE_TABLES = new Set([
  "profiles",
  "subscriptions",
  "subscription_plans",
  "rewards",
  "user_rewards",
  "wallets",
]);
const OPT_OUTS_TABLE = "sms_opt_outs";
const DISPATCHES_TABLE = "sms_campaign_dispatches";

function safeQueueTable(value: unknown): string | null {
  const table = safeIdentifier(value, "otp_requests");
  if (PROTECTED_CORE_TABLES.has(table.toLowerCase())) return null;
  return table;
}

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

function sanitizePhoneValue(val: unknown): string | null {
  if (val === null || val === undefined) return null;
  const str = String(val).trim();
  if (!str || str.includes("@") || /[a-zA-Z]/.test(str)) return null;
  return str;
}

function sanitizeProfileRow(
  row: Record<string, unknown>,
  nameCol: string,
  phoneCol: string,
  optOutCol: string,
): Record<string, unknown> {
  const out: Record<string, unknown> = {};

  if (row["id"] !== undefined) out["id"] = row["id"];

  // Display name only (never copy email into display name or return email column)
  for (const key of [nameCol, "display_name", "full_name", "name", "username"]) {
    const v = row[key];
    if (typeof v === "string" && v.trim() && !v.includes("@")) {
      out[key] = v.trim();
    }
  }

  // Phone candidate columns only (strictly exclude emails)
  const phoneKeys = new Set([
    phoneCol,
    "phone",
    "phone_number",
    "mobile",
    "mobile_number",
    "whatsapp",
    "contact_phone",
    "tel",
  ]);
  for (const key of phoneKeys) {
    if (FORBIDDEN_PHONE_COLUMNS.has(key.toLowerCase())) continue;
    const cleanPhone = sanitizePhoneValue(row[key]);
    if (cleanPhone !== null) {
      out[key] = cleanPhone;
    }
  }

  // Phone verification flags
  for (const key of [
    "phone_verified",
    "is_phone_verified",
    "phone_confirmed",
    "phone_confirmed_at",
    "verified_phone",
    "is_verified",
  ]) {
    if (row[key] !== undefined) out[key] = row[key];
  }

  // Marketing opt-out flags
  for (const key of [
    optOutCol,
    "marketing_opt_out",
    "sms_opt_out",
    "opt_out",
    "unsubscribed",
    "allow_marketing",
    "marketing_enabled",
    "sms_enabled",
  ]) {
    if (row[key] !== undefined) out[key] = row[key];
  }

  return out;
}

async function fetchAllRows(
  supabaseUrl: string,
  serviceRoleKey: string,
  tableName: string,
  pageSize = 1000,
  maxPages = 10,
): Promise<{ ok: true; rows: Record<string, unknown>[] } | { ok: false; status: number; body: string }> {
  const safePageSize = Math.min(Math.max(pageSize, 1), 1000);
  const collected: Record<string, unknown>[] = [];

  for (let page = 0; page < maxPages; page++) {
    const offset = page * safePageSize;
    const url = `${supabaseUrl}/rest/v1/${encodeURIComponent(tableName)}?select=*&limit=${safePageSize}&offset=${offset}`;
    const res = await fetch(url, {
      method: "GET",
      headers: {
        apikey: serviceRoleKey,
        Authorization: `Bearer ${serviceRoleKey}`,
        Accept: "application/json",
      },
    });
    const text = await res.text();
    if (!res.ok) {
      return { ok: false, status: res.status, body: text };
    }
    try {
      const parsed = text.trim() ? JSON.parse(text) : [];
      const pageRows = Array.isArray(parsed) ? (parsed as Record<string, unknown>[]) : [];
      collected.push(...pageRows);
      if (pageRows.length < safePageSize) break;
    } catch {
      return { ok: false, status: 502, body: `Invalid JSON from table ${tableName}` };
    }
  }

  return { ok: true, rows: collected };
}

async function fetchOptionalOptOuts(
  supabaseUrl: string,
  serviceRoleKey: string,
): Promise<{ exists: boolean; phones: string[] }> {
  try {
    const url = `${supabaseUrl}/rest/v1/${OPT_OUTS_TABLE}?select=phone_normalized&limit=1000`;
    const res = await fetch(url, {
      method: "GET",
      headers: {
        apikey: serviceRoleKey,
        Authorization: `Bearer ${serviceRoleKey}`,
        Accept: "application/json",
      },
    });
    if (!res.ok) return { exists: false, phones: [] };
    const parsed = JSON.parse(await res.text());
    const rows = Array.isArray(parsed) ? (parsed as Record<string, unknown>[]) : [];
    const phones = rows
      .map((r) => (typeof r["phone_normalized"] === "string" ? r["phone_normalized"].trim() : ""))
      .filter((p) => p.length > 0);
    return { exists: true, phones };
  } catch {
    return { exists: false, phones: [] };
  }
}

async function checkOptionalTableExists(
  supabaseUrl: string,
  serviceRoleKey: string,
  tableName: string,
): Promise<boolean> {
  try {
    const url = `${supabaseUrl}/rest/v1/${tableName}?select=dispatch_key&limit=1`;
    const res = await fetch(url, {
      method: "GET",
      headers: {
        apikey: serviceRoleKey,
        Authorization: `Bearer ${serviceRoleKey}`,
        Accept: "application/json",
      },
    });
    return res.ok;
  } catch {
    return false;
  }
}

Deno.serve(async (req: Request) => {
  if (req.method === "OPTIONS") {
    return new Response("ok", { headers: CORS_HEADERS });
  }

  if (req.method !== "GET" && req.method !== "POST") {
    return jsonResponse({ code: "METHOD_NOT_ALLOWED", message: "Only GET and POST are allowed." }, 405);
  }

  const supabaseUrl = (Deno.env.get("SUPABASE_URL") ?? "").trim().replace(/\/+$/, "");
  const serviceRoleKey = (Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") ?? "").trim();
  const gatewayTokenSecret = (Deno.env.get("SMS_GATEWAY_TOKEN") ?? "").trim();

  if (!supabaseUrl || !serviceRoleKey) {
    return jsonResponse(
      { code: "SERVER_MISCONFIGURED", message: "SUPABASE_URL or SUPABASE_SERVICE_ROLE_KEY is missing on server." },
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
  if (req.method === "POST") {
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
  }

  const action = typeof body["action"] === "string" ? body["action"].trim() : "list";

  try {
    if (action === "list") {
      const profilesTable = safeIdentifier(body["profilesTable"], "profiles");
      const subscriptionsTable = safeIdentifier(body["subscriptionsTable"], "subscriptions");
      const plansTable = safeIdentifier(body["plansTable"], "subscription_plans");
      const nameCol = safeIdentifier(body["nameCol"], "display_name");
      const rawPhoneCol = safeIdentifier(body["phoneCol"], "phone");
      if (FORBIDDEN_PHONE_COLUMNS.has(rawPhoneCol.toLowerCase())) {
        return jsonResponse(
          { code: "FORBIDDEN_PHONE_COLUMN", message: "Email columns cannot be used as phone numbers." },
          400,
        );
      }
      const optOutCol = safeIdentifier(body["optOutCol"], "marketing_opt_out");

      const [profilesRes, subsRes, plansRes, optOuts, dispatchExists] = await Promise.all([
        fetchAllRows(supabaseUrl, serviceRoleKey, profilesTable),
        fetchAllRows(supabaseUrl, serviceRoleKey, subscriptionsTable),
        fetchAllRows(supabaseUrl, serviceRoleKey, plansTable),
        fetchOptionalOptOuts(supabaseUrl, serviceRoleKey),
        checkOptionalTableExists(supabaseUrl, serviceRoleKey, DISPATCHES_TABLE),
      ]);

      if (!profilesRes.ok) {
        return jsonResponse(
          { code: "PROFILES_FETCH_ERROR", table: profilesTable, details: profilesRes.body.slice(0, 240) },
          profilesRes.status,
        );
      }
      if (!subsRes.ok) {
        return jsonResponse(
          { code: "SUBSCRIPTIONS_FETCH_ERROR", table: subscriptionsTable, details: subsRes.body.slice(0, 240) },
          subsRes.status,
        );
      }
      if (!plansRes.ok) {
        return jsonResponse(
          { code: "PLANS_FETCH_ERROR", table: plansTable, details: plansRes.body.slice(0, 240) },
          plansRes.status,
        );
      }

      const sanitizedProfiles = profilesRes.rows.map((row) =>
        sanitizeProfileRow(row, nameCol, rawPhoneCol, optOutCol),
      );

      return jsonResponse({
        profiles: sanitizedProfiles,
        subscriptions: subsRes.rows,
        plans: plansRes.rows,
        remoteOptOuts: optOuts.phones,
        crossDeviceCoordinatorReady: optOuts.exists && dispatchExists,
      });
    }

    if (action === "sync_opt_out") {
      const phone = typeof body["phoneNormalized"] === "string" ? body["phoneNormalized"].trim() : "";
      const optedOut = Boolean(body["optedOut"]);
      if (!/^\+[1-9][0-9]{6,14}$/.test(phone)) {
        return jsonResponse({ code: "INVALID_PHONE", message: "Invalid E.164 phone number." }, 400);
      }

      if (optedOut) {
        const subscriberName = typeof body["subscriberName"] === "string"
          ? body["subscriberName"].trim().slice(0, 120)
          : "";
        const reason = typeof body["reason"] === "string" && body["reason"].trim()
          ? body["reason"].trim().slice(0, 200)
          : "طلب المشترك عدم استقبال الرسائل التسويقية";

        const res = await fetch(`${supabaseUrl}/rest/v1/${OPT_OUTS_TABLE}?on_conflict=phone_normalized`, {
          method: "POST",
          headers: {
            apikey: serviceRoleKey,
            Authorization: `Bearer ${serviceRoleKey}`,
            "Content-Type": "application/json",
            Prefer: "resolution=merge-duplicates,return=minimal",
          },
          body: JSON.stringify({
            phone_normalized: phone,
            subscriber_name: subscriberName,
            reason,
          }),
        });
        if (res.status === 404) return jsonResponse({ tableReady: false, synced: false });
        if (!res.ok) {
          return jsonResponse({ code: "OPT_OUT_SYNC_ERROR", details: (await res.text()).slice(0, 200) }, res.status);
        }
        return jsonResponse({ tableReady: true, synced: true });
      } else {
        const res = await fetch(
          `${supabaseUrl}/rest/v1/${OPT_OUTS_TABLE}?phone_normalized=eq.${encodeURIComponent(phone)}`,
          {
            method: "DELETE",
            headers: {
              apikey: serviceRoleKey,
              Authorization: `Bearer ${serviceRoleKey}`,
            },
          },
        );
        if (res.status === 404) return jsonResponse({ tableReady: false, synced: false });
        if (!res.ok) {
          return jsonResponse({ code: "OPT_OUT_DELETE_ERROR", details: (await res.text()).slice(0, 200) }, res.status);
        }
        return jsonResponse({ tableReady: true, synced: true });
      }
    }

    if (action === "claim_dispatch") {
      const dispatchKey = typeof body["dispatchKey"] === "string" ? body["dispatchKey"].trim().slice(0, 180) : "";
      const campaignId = typeof body["campaignId"] === "string" ? body["campaignId"].trim().slice(0, 120) : "";
      const phone = typeof body["phoneNormalized"] === "string" ? body["phoneNormalized"].trim() : "";
      const subscriberId = typeof body["subscriberId"] === "string" ? body["subscriberId"].trim().slice(0, 120) : "";
      const gatewayId = typeof body["gatewayId"] === "string" ? body["gatewayId"].trim().slice(0, 64) : "";

      if (!dispatchKey || !campaignId || !/^\+[1-9][0-9]{6,14}$/.test(phone)) {
        return jsonResponse({ code: "INVALID_CLAIM_PAYLOAD", message: "Invalid dispatch claim fields." }, 400);
      }

      const res = await fetch(`${supabaseUrl}/rest/v1/${DISPATCHES_TABLE}?on_conflict=dispatch_key`, {
        method: "POST",
        headers: {
          apikey: serviceRoleKey,
          Authorization: `Bearer ${serviceRoleKey}`,
          "Content-Type": "application/json",
          Prefer: "resolution=ignore-duplicates,return=representation",
        },
        body: JSON.stringify({
          dispatch_key: dispatchKey,
          campaign_id: campaignId,
          phone_normalized: phone,
          subscriber_id: subscriberId,
          gateway_id: gatewayId,
          status: "claimed",
        }),
      });
      if (res.status === 404) {
        return jsonResponse({ result: "table_not_configured" });
      }
      const text = await res.text();
      if (!res.ok) {
        return jsonResponse({ code: "CLAIM_DISPATCH_ERROR", details: text.slice(0, 200) }, res.status);
      }
      let rows: unknown = [];
      try {
        rows = text.trim() ? JSON.parse(text) : [];
      } catch {
        rows = [];
      }
      return jsonResponse({ result: Array.isArray(rows) && rows.length > 0 ? "claimed" : "already_claimed" });
    }

    if (action === "fetch_pending_requests") {
      const queueTable = safeQueueTable(body["tableName"]);
      if (!queueTable) {
        return jsonResponse({ code: "FORBIDDEN_TABLE", message: "Access to protected core tables is denied." }, 403);
      }
      const statusCol = safeIdentifier(body["statusCol"], "status");
      const rawLimit = typeof body["limit"] === "number" ? body["limit"] : 20;
      const limit = Math.min(Math.max(Math.trunc(rawLimit), 1), 50);

      const basePath = `${supabaseUrl}/rest/v1/${encodeURIComponent(queueTable)}`;
      const fetchWith = async (statusVal: string, orderByCreated: boolean) => {
        const orderPart = orderByCreated ? "&order=created_at.asc" : "";
        const qUrl = `${basePath}?${encodeURIComponent(statusCol)}=eq.${encodeURIComponent(statusVal)}${orderPart}&limit=${limit}`;
        const r = await fetch(qUrl, {
          method: "GET",
          headers: {
            apikey: serviceRoleKey,
            Authorization: `Bearer ${serviceRoleKey}`,
            Accept: "application/json",
          },
        });
        return { ok: r.ok, status: r.status, text: await r.text() };
      };

      let fetchRes = await fetchWith("pending", true);
      if (!fetchRes.ok && (fetchRes.text.includes("created_at") || fetchRes.text.includes("42703") || fetchRes.text.includes("PGRST204"))) {
        fetchRes = await fetchWith("pending", false);
      }
      if (!fetchRes.ok) {
        return jsonResponse({ code: "QUEUE_FETCH_ERROR", details: fetchRes.text.slice(0, 200) }, fetchRes.status);
      }
      let rows = fetchRes.text.trim() ? JSON.parse(fetchRes.text) : [];
      if (!Array.isArray(rows) || rows.length === 0) {
        const upperRes = await fetchWith("PENDING", false);
        if (upperRes.ok) {
          const upperRows = upperRes.text.trim() ? JSON.parse(upperRes.text) : [];
          if (Array.isArray(upperRows) && upperRows.length > 0) {
            rows = upperRows;
          }
        }
      }
      return jsonResponse({ requests: Array.isArray(rows) ? rows : [] });
    }

    if (action === "claim_request") {
      const queueTable = safeQueueTable(body["tableName"]);
      if (!queueTable) {
        return jsonResponse({ code: "FORBIDDEN_TABLE", message: "Access to protected core tables is denied." }, 403);
      }
      const statusCol = safeIdentifier(body["statusCol"], "status");
      const remoteId = typeof body["remoteId"] === "string" ? body["remoteId"].trim().slice(0, 120) : "";
      const deviceId = typeof body["gatewayId"] === "string" ? body["gatewayId"].trim().slice(0, 64) : "";
      const expectedRaw = typeof body["expectedStatus"] === "string" ? body["expectedStatus"].trim() : "pending";
      const expectedStatus = expectedRaw === "PENDING" ? "PENDING" : "pending";
      if (!remoteId) {
        return jsonResponse({ code: "INVALID_REMOTE_ID", message: "Missing remoteId." }, 400);
      }

      const url = `${supabaseUrl}/rest/v1/${encodeURIComponent(queueTable)}?id=eq.${encodeURIComponent(remoteId)}&${encodeURIComponent(statusCol)}=eq.${encodeURIComponent(expectedStatus)}`;
      const res = await fetch(url, {
        method: "PATCH",
        headers: {
          apikey: serviceRoleKey,
          Authorization: `Bearer ${serviceRoleKey}`,
          "Content-Type": "application/json",
          Prefer: "return=representation",
        },
        body: JSON.stringify({
          [statusCol]: "processing",
          ...(deviceId ? { gateway_id: deviceId } : {}),
        }),
      });
      const text = await res.text();
      if (!res.ok && (text.includes("gateway_id") || text.includes("PGRST204") || text.includes("42703"))) {
        const retryRes = await fetch(url, {
          method: "PATCH",
          headers: {
            apikey: serviceRoleKey,
            Authorization: `Bearer ${serviceRoleKey}`,
            "Content-Type": "application/json",
            Prefer: "return=representation",
          },
          body: JSON.stringify({ [statusCol]: "processing" }),
        });
        const retryText = await retryRes.text();
        if (!retryRes.ok) {
          return jsonResponse({ code: "QUEUE_CLAIM_ERROR", details: retryText.slice(0, 200) }, retryRes.status);
        }
        const retryRows = retryText.trim() ? JSON.parse(retryText) : [];
        return jsonResponse({ claimed: Array.isArray(retryRows) && retryRows.length > 0 });
      }
      if (!res.ok) {
        return jsonResponse({ code: "QUEUE_CLAIM_ERROR", details: text.slice(0, 200) }, res.status);
      }
      const rows = text.trim() ? JSON.parse(text) : [];
      return jsonResponse({ claimed: Array.isArray(rows) && rows.length > 0 });
    }

    if (action === "report_status") {
      const queueTable = safeQueueTable(body["tableName"]);
      if (!queueTable) {
        return jsonResponse({ code: "FORBIDDEN_TABLE", message: "Access to protected core tables is denied." }, 403);
      }
      const statusCol = safeIdentifier(body["statusCol"], "status");
      const remoteId = typeof body["remoteId"] === "string" ? body["remoteId"].trim().slice(0, 120) : "";
      const status = typeof body["remoteStatus"] === "string" ? body["remoteStatus"].trim() : "";
      if (!remoteId || !ALLOWED_QUEUE_STATUSES.has(status)) {
        return jsonResponse({ code: "INVALID_STATUS_PAYLOAD", message: "Invalid queue status update." }, 400);
      }

      const payload: Record<string, unknown> = {
        [statusCol]: status,
      };
      if (typeof body["retryCount"] === "number") payload["retry_count"] = Math.max(0, Math.trunc(body["retryCount"]));
      if (typeof body["errorMessage"] === "string") payload["error_message"] = body["errorMessage"].slice(0, 240);
      else if (body["errorMessage"] === null) payload["error_message"] = null;
      if (typeof body["sentAtIso"] === "string" && body["sentAtIso"].trim()) payload["sent_at"] = body["sentAtIso"].trim();
      if (typeof body["simLabel"] === "string" && body["simLabel"].trim()) payload["sim_info"] = body["simLabel"].trim().slice(0, 80);

      // Never downgrade an already 'sent' row back to processing/retrying/failed
      const guardSent = status === "sent" ? "" : `&${encodeURIComponent(statusCol)}=neq.sent`;
      const url = `${supabaseUrl}/rest/v1/${encodeURIComponent(queueTable)}?id=eq.${encodeURIComponent(remoteId)}${guardSent}`;
      const res = await fetch(url, {
        method: "PATCH",
        headers: {
          apikey: serviceRoleKey,
          Authorization: `Bearer ${serviceRoleKey}`,
          "Content-Type": "application/json",
          Prefer: "return=representation",
        },
        body: JSON.stringify(payload),
      });
      const respText = await res.text();
      if (!res.ok) {
        const missingCol = respText.includes("PGRST204") ||
          respText.includes("42703") ||
          respText.includes("retry_count") ||
          respText.includes("error_message") ||
          respText.includes("sent_at") ||
          respText.includes("sim_info");
        if (!missingCol) {
          return jsonResponse({ code: "QUEUE_STATUS_ERROR", details: respText.slice(0, 200) }, res.status);
        }
        // Fallback minimal update if optional columns do not exist
        const fallbackRes = await fetch(url, {
          method: "PATCH",
          headers: {
            apikey: serviceRoleKey,
            Authorization: `Bearer ${serviceRoleKey}`,
            "Content-Type": "application/json",
            Prefer: "return=representation",
          },
          body: JSON.stringify({ [statusCol]: status }),
        });
        const fallbackText = await fallbackRes.text();
        if (!fallbackRes.ok) {
          return jsonResponse({ code: "QUEUE_STATUS_ERROR", details: fallbackText.slice(0, 200) }, fallbackRes.status);
        }
        const fallbackRows = fallbackText.trim() ? JSON.parse(fallbackText) : [];
        return jsonResponse({ updated: Array.isArray(fallbackRows) && fallbackRows.length > 0 });
      }
      const updatedRows = respText.trim() ? JSON.parse(respText) : [];
      return jsonResponse({ updated: Array.isArray(updatedRows) && updatedRows.length > 0 });
    }

    if (action === "update_dispatch_status") {
      const dispatchKey = typeof body["dispatchKey"] === "string" ? body["dispatchKey"].trim().slice(0, 180) : "";
      const status = typeof body["status"] === "string" ? body["status"].trim() : "";
      const errorMessage = typeof body["errorMessage"] === "string" ? body["errorMessage"].trim().slice(0, 200) : null;

      if (!dispatchKey || !ALLOWED_DISPATCH_STATUSES.has(status)) {
        return jsonResponse({ code: "INVALID_STATUS_PAYLOAD", message: "Invalid dispatch status update." }, 400);
      }

      const payload: Record<string, unknown> = { status };
      if (errorMessage !== null) payload["error_message"] = errorMessage;

      await fetch(`${supabaseUrl}/rest/v1/${DISPATCHES_TABLE}?dispatch_key=eq.${encodeURIComponent(dispatchKey)}`, {
        method: "PATCH",
        headers: {
          apikey: serviceRoleKey,
          Authorization: `Bearer ${serviceRoleKey}`,
          "Content-Type": "application/json",
        },
        body: JSON.stringify(payload),
      });
      return jsonResponse({ updated: true });
    }

    return jsonResponse({ code: "UNKNOWN_ACTION", message: "Unsupported action." }, 400);
  } catch (err) {
    const message = err instanceof Error ? err.message : "Unexpected server error";
    return jsonResponse({ code: "INTERNAL_ERROR", message: message.slice(0, 200) }, 500);
  }
});
