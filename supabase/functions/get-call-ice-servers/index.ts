import "jsr:@supabase/functions-js/edge-runtime.d.ts";
import { createClient } from "npm:@supabase/supabase-js@2";

const corsHeaders = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, apikey, content-type, x-client-info",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
  "Content-Type": "application/json",
  "Cache-Control": "no-store",
};

function json(status: number, body: Record<string, unknown>) {
  return new Response(JSON.stringify(body), { status, headers: corsHeaders });
}

Deno.serve(async (req: Request) => {
  if (req.method === "OPTIONS") return new Response("ok", { headers: corsHeaders });
  if (req.method !== "POST") return json(405, { error: "method_not_allowed" });

  const authorization = req.headers.get("Authorization");
  if (!authorization?.startsWith("Bearer ")) return json(401, { error: "unauthorized" });

  const supabaseUrl = Deno.env.get("SUPABASE_URL");
  const anonKey = Deno.env.get("SUPABASE_ANON_KEY");
  const appDomain = Deno.env.get("METERED_APP_DOMAIN");
  const meteredApiKey = Deno.env.get("METERED_TURN_API_KEY");
  if (!supabaseUrl || !anonKey || !appDomain || !meteredApiKey) {
    return json(503, { error: "turn_service_not_configured" });
  }

  let callId: string;
  try {
    const body = await req.json();
    callId = typeof body?.call_id === "string" ? body.call_id : "";
  } catch {
    return json(400, { error: "invalid_json" });
  }
  if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(callId)) {
    return json(400, { error: "invalid_call_id" });
  }

  // Forward the caller JWT so Postgres RLS evaluates the actual signed-in user.
  const supabase = createClient(supabaseUrl, anonKey, {
    global: { headers: { Authorization: authorization } },
    auth: { persistSession: false, autoRefreshToken: false },
  });
  const { data: { user }, error: authError } = await supabase.auth.getUser();
  if (authError || !user) return json(401, { error: "unauthorized" });

  const { data: session, error: sessionError } = await supabase
    .from("call_sessions")
    .select("id, caller_id, recipient_id, status, expires_at")
    .eq("id", callId)
    .maybeSingle();

  if (sessionError) return json(500, { error: "call_authorization_check_failed" });
  if (!session || (session.caller_id !== user.id && session.recipient_id !== user.id)) {
    return json(404, { error: "call_not_found" });
  }
  if (!["ringing", "accepted"].includes(session.status) ||
      (session.status === "ringing" && session.expires_at && Date.parse(session.expires_at) <= Date.now())) {
    return json(409, { error: "call_not_active" });
  }

  const domain = appDomain.replace(/^https?:\/\//, "").replace(/\/$/, "");
  if (!/^[a-z0-9.-]+$/i.test(domain)) return json(503, { error: "turn_service_not_configured" });

  const endpoint = new URL(`https://${domain}/api/v1/turn/credentials`);
  endpoint.searchParams.set("apiKey", meteredApiKey);

  let meteredResponse: Response;
  try {
    meteredResponse = await fetch(endpoint, { method: "GET", signal: AbortSignal.timeout(10000) });
  } catch {
    return json(502, { error: "turn_provider_unavailable" });
  }
  if (!meteredResponse.ok) return json(502, { error: "turn_credentials_unavailable" });

  let payload: unknown;
  try {
    payload = await meteredResponse.json();
  } catch {
    return json(502, { error: "invalid_turn_provider_response" });
  }
  const iceServers = Array.isArray(payload)
    ? payload
    : (payload && typeof payload === "object" && Array.isArray((payload as Record<string, unknown>).iceServers)
      ? (payload as Record<string, unknown>).iceServers
      : null);
  if (!iceServers || iceServers.length === 0 || iceServers.length > 20) {
    return json(502, { error: "invalid_turn_provider_response" });
  }
  const valid = iceServers.every((server) => {
    if (!server || typeof server !== "object") return false;
    const item = server as Record<string, unknown>;
    const urls = typeof item.urls === "string"
      ? [item.urls]
      : Array.isArray(item.urls) && item.urls.every((url) => typeof url === "string")
        ? item.urls as string[]
        : [];
    if (urls.length === 0 || urls.some((url) => url.length > 512 || !/^(stun|stuns|turn|turns):/i.test(url))) {
      return false;
    }
    const includesTurn = urls.some((url) => /^(turn|turns):/i.test(url));
    if (includesTurn && (
      typeof item.username !== "string" || item.username.length === 0 ||
      typeof item.credential !== "string" || item.credential.length === 0
    )) return false;
    return true;
  });
  const includesTurn = iceServers.some((server) => {
    const item = server as Record<string, unknown>;
    const urls = typeof item.urls === "string" ? [item.urls] : item.urls as string[];
    return urls.some((url) => /^(turn|turns):/i.test(url));
  });
  if (!valid || !includesTurn) return json(502, { error: "invalid_turn_provider_response" });

  return json(200, { iceServers });
});
