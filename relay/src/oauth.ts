/**
 * NeoDM relay — ChatGPT OAuth bridge (7.9, separable).
 *
 * The relay is the authorization server; the phone runs NO OAuth code
 * (FR-786). ChatGPT (web only) adds NeoDM as a custom MCP server:
 * DCR (or CIMD) → authorize → PKCE S256 code exchange → access +
 * refresh tokens (`offline_access`). The issued access token is a
 * relay-side credential: it unwraps (in the device's DO) to the
 * phone's pairing token + the declared plan tier, and `handleMcp`
 * enforces the tier before forwarding.
 *
 * Plan tiers (FR-782) — HONEST LIMIT: the relay cannot verify a
 * ChatGPT plan against OpenAI (no such API), so the tier is what the
 * user declares on the authorize page. Default is read-only
 * (fail-closed); full write needs the user to pick the
 * Business/Enterprise/Edu tier. A read-only grant refuses every write
 * tool (`WRITE_TOOLS`) at the relay, before any phone round-trip.
 *
 * Binding the grant to the device: the authorize page asks for the
 * pairing key (the same key the phone issued for Muse). The relay
 * forwards it to the phone; only a valid key yields a phone token,
 * and the grant stores that token. Revoking the grant deletes the
 * stored phone token — the phone itself needs no revocation call.
 *
 * Tokens are opaque random strings with a `ndm_` prefix so the MCP
 * path can tell them apart from Muse phone tokens without a store
 * lookup. Only SHA-256 hashes are stored; a DB read never yields a
 * usable token.
 */

import type { Env } from "./device-do.js";
import { WRITE_TOOLS } from "./tools.js";

export const CHATGPT_REDIRECT = "https://chatgpt.com/connector_platform_oauth_redirect";

const ACCESS_TOKEN_TTL_MS = 3_600_000; // 1 h
const REFRESH_TOKEN_TTL_MS = 30 * 24 * 3_600_000; // 30 d
const CODE_TTL_MS = 10 * 60_000; // 10 min

export interface OAuthGrant {
  deviceId: string;
  phoneToken: string;
  tier: "read" | "write";
  clientId: string;
  scope: string;
}

export async function handleOAuth(request: Request, env: Env): Promise<Response> {
  const url = new URL(request.url);
  if (url.pathname === "/.well-known/oauth-authorization-server" && request.method === "GET") {
    return json({
      issuer: url.origin,
      authorization_endpoint: `${url.origin}/oauth/authorize`,
      token_endpoint: `${url.origin}/oauth/token`,
      registration_endpoint: `${url.origin}/oauth/register`,
      revocation_endpoint: `${url.origin}/oauth/revoke`,
      response_types_supported: ["code"],
      grant_types_supported: ["authorization_code", "refresh_token"],
      code_challenge_methods_supported: ["S256"],
      scopes_supported: ["read", "write", "offline_access"],
      token_endpoint_auth_method: ["none"],
    });
  }
  if (url.pathname === "/oauth/register" && request.method === "POST") {
    return handleRegister(request, env, url);
  }
  if (url.pathname === "/oauth/authorize" && request.method === "GET") {
    return handleAuthorizeGet(request, env, url);
  }
  if (url.pathname === "/oauth/authorize" && request.method === "POST") {
    return handleAuthorizePost(request, env, url);
  }
  if (url.pathname === "/oauth/token" && request.method === "POST") {
    return handleToken(request, env);
  }
  if (url.pathname === "/oauth/revoke" && request.method === "POST") {
    return handleRevoke(request, env);
  }
  return json({ error: "not_found", message: "unknown oauth path" }, 404);
}

/* ------------------------------------------------------------------ */
/* DO store helpers                                                    */
/* ------------------------------------------------------------------ */

function doStub(env: Env, deviceId: string): DurableObjectStub {
  return env.DEVICE_DO.get(env.DEVICE_DO.idFromName(deviceId));
}

async function doOAuth(env: Env, deviceId: string, body: Record<string, unknown>): Promise<Record<string, unknown>> {
  const res = await doStub(env, deviceId).fetch(
    new Request("http://do/oauth", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ action: "oauth", ...body }),
    }),
  );
  return (await res.json()) as Record<string, unknown>;
}

async function sha256Hex(value: string): Promise<string> {
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(value));
  return [...new Uint8Array(digest)].map((b) => b.toString(16).padStart(2, "0")).join("");
}

function randomToken(prefix: string, deviceId?: string): string {
  const bytes = new Uint8Array(24);
  crypto.getRandomValues(bytes);
  const hex = [...bytes].map((b) => b.toString(16).padStart(2, "0")).join("");
  // Device ids never contain "." — the token carries its device so the
  // token endpoint (which ChatGPT calls with no device field) can find
  // the right DO. The device id is routing info, not a secret.
  return deviceId ? `${prefix}${deviceId}.${hex}` : `${prefix}${hex}`;
}

/** The device id embedded in an ndm_ token, or null if unparseable. */
function tokenDevice(token: string): string | null {
  const rest = token.split("_").slice(2).join("_");
  const dot = rest.indexOf(".");
  if (dot <= 0) return null;
  const device = rest.slice(0, dot);
  return validDeviceId(device) ? device : null;
}

function base64url(bytes: Uint8Array): string {
  let binary = "";
  for (const b of bytes) binary += String.fromCharCode(b);
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

async function pkceChallenge(verifier: string): Promise<string> {
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(verifier));
  return base64url(new Uint8Array(digest));
}

function validDeviceId(device: unknown): device is string {
  return typeof device === "string" && /^[A-Za-z0-9_-]{1,64}$/.test(device);
}

function validRedirectUri(uri: unknown): uri is string {
  if (typeof uri !== "string" || uri === "") return false;
  try {
    const u = new URL(uri);
    // ChatGPT's redirect is https; localhost is allowed for dev only.
    return u.protocol === "https:" || u.hostname === "localhost" || u.hostname === "127.0.0.1";
  } catch {
    return false;
  }
}

/* ------------------------------------------------------------------ */
/* Client registration (DCR + CIMD)                                    */
/* ------------------------------------------------------------------ */

interface ClientRecord {
  client_id: string;
  redirect_uris: string[];
}

async function getClient(env: Env, deviceId: string, clientId: string): Promise<ClientRecord | null> {
  const res = await doOAuth(env, deviceId, { op: "client_get", client_id: clientId });
  if (typeof res.client_id === "string" && typeof res.redirect_uris === "string") {
    try {
      const uris = JSON.parse(res.redirect_uris) as unknown;
      if (Array.isArray(uris) && uris.every((u) => typeof u === "string")) {
        return { client_id: res.client_id, redirect_uris: uris as string[] };
      }
    } catch {
      return null;
    }
  }
  // CIMD: a client_id that is an https URL is its own metadata document.
  if (clientId.startsWith("https://")) {
    try {
      const metaRes = await fetch(clientId, { signal: AbortSignal.timeout(5_000) });
      if (!metaRes.ok) return null;
      const meta = (await metaRes.json()) as Record<string, unknown>;
      const uris = meta.redirect_uris;
      if (!Array.isArray(uris) || !uris.every((u) => typeof u === "string")) return null;
      const record: ClientRecord = { client_id: clientId, redirect_uris: uris as string[] };
      await doOAuth(env, deviceId, {
        op: "client_put",
        client_id: clientId,
        redirect_uris: JSON.stringify(uris),
      });
      return record;
    } catch {
      return null;
    }
  }
  return null;
}

async function handleRegister(request: Request, env: Env, url: URL): Promise<Response> {
  let body: unknown;
  try {
    body = await request.json();
  } catch {
    return json({ error: "invalid_request", error_description: "body must be JSON" }, 400);
  }
  const { redirect_uris, client_name } = body as Record<string, unknown>;
  const device = url.searchParams.get("device") ?? (body as Record<string, unknown>).device;
  if (!validDeviceId(device)) {
    return json({ error: "invalid_request", error_description: "device is required (?device=)" }, 400);
  }
  if (!Array.isArray(redirect_uris) || redirect_uris.length === 0 || !redirect_uris.every(validRedirectUri)) {
    return json({ error: "invalid_redirect_uri", error_description: "redirect_uris must be non-empty https (or localhost) URLs" }, 400);
  }
  const clientId = randomToken("ndm_cli_");
  await doOAuth(env, device, {
    op: "client_put",
    client_id: clientId,
    redirect_uris: JSON.stringify(redirect_uris),
  });
  return json({
    client_id: clientId,
    client_id_issued_at: Math.floor(Date.now() / 1_000),
    redirect_uris,
    ...(typeof client_name === "string" ? { client_name } : {}),
    grant_types: ["authorization_code", "refresh_token"],
    response_types: ["code"],
    token_endpoint_auth_method: "none",
  }, 201);
}

/* ------------------------------------------------------------------ */
/* Authorize                                                           */
/* ------------------------------------------------------------------ */

function authorizeForm(params: Record<string, string>, error = ""): Response {
  const hidden = Object.entries(params)
    .map(([k, v]) => `<input type="hidden" name="${esc(k)}" value="${esc(v)}">`)
    .join("\n");
  const html = `<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<title>Connect ChatGPT to NeoDM</title>
<style>body{font-family:system-ui,sans-serif;max-width:480px;margin:48px auto;padding:0 16px;color:#15110f}h1{font-size:20px}label{display:block;margin:16px 0 4px;font-weight:600}input,select{width:100%;padding:10px;font-size:16px;box-sizing:border-box}button{margin-top:24px;padding:12px 24px;font-size:16px;background:#F2501B;color:#fff;border:0;border-radius:8px;cursor:pointer}.err{color:#b3261e;background:#fdecea;padding:12px;border-radius:8px}.note{color:#555;font-size:14px}</style>
</head><body>
<h1>Connect ChatGPT to NeoDM</h1>
<p>ChatGPT wants to control downloads on your device <b>${esc(params.device ?? "")}</b> through the NeoDM relay.</p>
${error ? `<p class="err">${esc(error)}</p>` : ""}
<form method="post" action="/oauth/authorize">
${hidden}
<label for="key">Pairing key</label>
<input id="key" name="key" type="password" autocomplete="off" required placeholder="The key from NeoDM → Muse se Connect">
<p class="note">Only someone holding your pairing key can authorize ChatGPT. The key is checked against your phone and never stored.</p>
<label for="tier">ChatGPT plan (declares what ChatGPT may do)</label>
<select id="tier" name="tier">
<option value="read" selected>Read-only — Plus / Pro (list and fetch only)</option>
<option value="write">Full write — Business / Enterprise / Edu</option>
</select>
<p class="note">The relay cannot verify your ChatGPT plan — it enforces the tier you pick here. Read-only is the safe default.</p>
<button type="submit">Allow ChatGPT to connect</button>
</form></body></html>`;
  return new Response(html, { headers: { "Content-Type": "text/html; charset=utf-8" } });
}

function esc(value: string): string {
  return value.replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;").replace(/"/g, "&quot;");
}

async function handleAuthorizeGet(request: Request, env: Env, url: URL): Promise<Response> {
  const q = url.searchParams;
  const device = q.get("device") ?? "";
  const clientId = q.get("client_id") ?? "";
  const redirectUri = q.get("redirect_uri") ?? "";
  const challenge = q.get("code_challenge") ?? "";
  const method = q.get("code_challenge_method") ?? "";
  const responseType = q.get("response_type") ?? "";
  if (!validDeviceId(device)) return json({ error: "invalid_request", error_description: "device is required" }, 400);
  if (responseType !== "code") return json({ error: "unsupported_response_type", error_description: "only code is supported" }, 400);
  if (method !== "S256" || challenge === "") {
    return json({ error: "invalid_request", error_description: "PKCE S256 code_challenge is required" }, 400);
  }
  const client = await getClient(env, device, clientId);
  if (!client || !client.redirect_uris.includes(redirectUri)) {
    return json({ error: "invalid_client", error_description: "unknown client or redirect_uri" }, 400);
  }
  return authorizeForm({
    device,
    client_id: clientId,
    redirect_uri: redirectUri,
    code_challenge: challenge,
    scope: q.get("scope") ?? "",
    state: q.get("state") ?? "",
  });
}

async function handleAuthorizePost(request: Request, env: Env, _url: URL): Promise<Response> {
  const form = await request.formData();
  const str = (k: string): string => {
    const v = form.get(k);
    return typeof v === "string" ? v : "";
  };
  const params = {
    device: str("device"),
    client_id: str("client_id"),
    redirect_uri: str("redirect_uri"),
    code_challenge: str("code_challenge"),
    scope: str("scope"),
    state: str("state"),
  };
  const key = str("key");
  const tier = str("tier") === "write" ? "write" : "read";
  const fail = (message: string): Response => authorizeForm(params, message);
  if (!validDeviceId(params.device) || params.client_id === "" || params.redirect_uri === "" || params.code_challenge === "") {
    return fail("The authorization request is incomplete — start again from ChatGPT.");
  }
  const client = await getClient(env, params.device, params.client_id);
  if (!client || !client.redirect_uris.includes(params.redirect_uri)) {
    return fail("Unknown client or redirect address — start again from ChatGPT.");
  }
  if (key === "") return fail("Enter the pairing key from NeoDM → Muse se Connect.");
  // The pairing key is the ownership proof: the phone checks it and
  // returns the phone token the grant will store.
  const pairRes = await doStub(env, params.device).fetch(
    new Request("http://do/pair", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ action: "pair", id: crypto.randomUUID(), key, displayName: "ChatGPT" }),
    }),
  );
  const pair = (await pairRes.json()) as Record<string, unknown>;
  if (pair.type !== "pair_result" || typeof pair.token !== "string") {
    const message = typeof pair.message === "string" ? pair.message : "Pairing key not accepted.";
    return fail(message === "phone is not connected to the relay" ? "Your phone is not connected to the relay — open NeoDM and try again." : message);
  }
  const code = randomToken("ndm_code_", params.device);
  await doOAuth(env, params.device, {
    op: "code_put",
    code_hash: await sha256Hex(code),
    client_id: params.client_id,
    device_id: params.device,
    phone_token: pair.token,
    tier,
    redirect_uri: params.redirect_uri,
    code_challenge: params.code_challenge,
    scope: params.scope,
    expires_at: Date.now() + CODE_TTL_MS,
  });
  const redirect = new URL(params.redirect_uri);
  redirect.searchParams.set("code", code);
  if (params.state !== "") redirect.searchParams.set("state", params.state);
  return new Response(null, { status: 302, headers: { Location: redirect.toString() } });
}

/* ------------------------------------------------------------------ */
/* Token + revoke                                                      */
/* ------------------------------------------------------------------ */

async function handleToken(request: Request, env: Env): Promise<Response> {
  const form = await request.formData();
  const str = (k: string): string => {
    const v = form.get(k);
    return typeof v === "string" ? v : "";
  };
  const grantType = str("grant_type");
  const clientId = str("client_id");
  const bad = (description: string): Response =>
    json({ error: "invalid_grant", error_description: description }, 400);

  if (grantType === "authorization_code") {
    const code = str("code");
    const verifier = str("code_verifier");
    const redirectUri = str("redirect_uri");
    if (!code.startsWith("ndm_code_") || verifier === "" || redirectUri === "") {
      return bad("code, code_verifier and redirect_uri are required");
    }
    const device = tokenDevice(code);
    if (!device) return bad("malformed code");
    const res = await doOAuth(env, device, { op: "code_consume", code_hash: await sha256Hex(code) });
    const stored = res.code as Record<string, unknown> | null;
    if (!stored) return bad("code expired, unknown, or already used");
    if (stored.client_id !== clientId || stored.redirect_uri !== redirectUri) {
      return bad("code does not match this client or redirect_uri");
    }
    if ((await pkceChallenge(verifier)) !== stored.code_challenge) {
      return bad("PKCE code_verifier does not match");
    }
    return issueTokens(env, {
      clientId,
      deviceId: stored.device_id as string,
      phoneToken: stored.phone_token as string,
      tier: stored.tier as "read" | "write",
      scope: stored.scope as string,
    });
  }

  if (grantType === "refresh_token") {
    const refreshToken = str("refresh_token");
    const device = tokenDevice(refreshToken);
    if (!refreshToken.startsWith("ndm_rt_") || !device) {
      return bad("refresh_token is required");
    }
    const res = await doOAuth(env, device, { op: "token_get", token_hash: await sha256Hex(refreshToken) });
    const stored = res.token as Record<string, unknown> | null;
    if (!stored || stored.kind !== "refresh" || stored.client_id !== clientId) {
      return bad("refresh token expired, unknown, or revoked");
    }
    // Rotate: the old refresh token dies with this exchange.
    await doOAuth(env, device, { op: "token_delete", token_hash: await sha256Hex(refreshToken) });
    return issueTokens(env, {
      clientId,
      deviceId: stored.device_id as string,
      phoneToken: stored.phone_token as string,
      tier: stored.tier as "read" | "write",
      scope: stored.scope as string,
    });
  }

  return json({ error: "unsupported_grant_type", error_description: "only authorization_code and refresh_token are supported" }, 400);
}

async function issueTokens(
  env: Env,
  grant: { clientId: string; deviceId: string; phoneToken: string; tier: "read" | "write"; scope: string },
): Promise<Response> {
  const now = Date.now();
  const accessToken = randomToken("ndm_at_", grant.deviceId);
  await doOAuth(env, grant.deviceId, {
    op: "token_put",
    token_hash: await sha256Hex(accessToken),
    kind: "access",
    client_id: grant.clientId,
    device_id: grant.deviceId,
    phone_token: grant.phoneToken,
    tier: grant.tier,
    scope: grant.scope,
    expires_at: now + ACCESS_TOKEN_TTL_MS,
  });
  const wantsRefresh = grant.scope.split(/\s+/).includes("offline_access");
  let refreshToken: string | null = null;
  if (wantsRefresh) {
    refreshToken = randomToken("ndm_rt_", grant.deviceId);
    await doOAuth(env, grant.deviceId, {
      op: "token_put",
      token_hash: await sha256Hex(refreshToken),
      kind: "refresh",
      client_id: grant.clientId,
      device_id: grant.deviceId,
      phone_token: grant.phoneToken,
      tier: grant.tier,
      scope: grant.scope,
      expires_at: now + REFRESH_TOKEN_TTL_MS,
    });
  }
  return json({
    access_token: accessToken,
    token_type: "Bearer",
    expires_in: ACCESS_TOKEN_TTL_MS / 1_000,
    ...(refreshToken ? { refresh_token: refreshToken } : {}),
    scope: grant.scope,
  });
}

async function handleRevoke(request: Request, env: Env): Promise<Response> {
  const form = await request.formData();
  const str = (k: string): string => {
    const v = form.get(k);
    return typeof v === "string" ? v : "";
  };
  const token = str("token");
  const device = tokenDevice(token);
  // Always 200 — never leak whether the token existed (RFC 7009).
  if (device && (token.startsWith("ndm_at_") || token.startsWith("ndm_rt_"))) {
    await doOAuth(env, device, { op: "token_delete", token_hash: await sha256Hex(token) });
  }
  return json({ ok: true });
}

/* ------------------------------------------------------------------ */
/* MCP-side: grant lookup + tier enforcement                           */
/* ------------------------------------------------------------------ */

/**
 * Look an OAuth access token up in the device's DO. Null = not an OAuth
 * token (Muse path) or the token's embedded device does not match the
 * X-NeoDM-Device header — the grant pins the device, fail-closed.
 */
export async function lookupOAuthGrant(
  env: Env,
  deviceId: string,
  token: string,
): Promise<OAuthGrant | null> {
  if (!token.startsWith("ndm_at_")) return null;
  if (tokenDevice(token) !== deviceId) return null;
  const res = await doOAuth(env, deviceId, { op: "token_get", token_hash: await sha256Hex(token) });
  const stored = res.token as Record<string, unknown> | null;
  if (!stored || stored.kind !== "access") return null;
  return {
    deviceId: stored.device_id as string,
    phoneToken: stored.phone_token as string,
    tier: (stored.tier as string) === "write" ? "write" : "read",
    clientId: stored.client_id as string,
    scope: stored.scope as string,
  };
}

/** True when the tool may run under this grant's tier. */
export function tierAllows(tool: string, tier: "read" | "write"): boolean {
  if (tier === "write") return true;
  return !WRITE_TOOLS.has(tool);
}

function json(value: Record<string, unknown>, status = 200): Response {
  return new Response(JSON.stringify(value), {
    status,
    headers: { "Content-Type": "application/json" },
  });
}
