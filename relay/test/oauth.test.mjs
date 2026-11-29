/**
 * OAuth bridge tests (7.9, FR-781/782) — Miniflare, real Worker + DO.
 *
 * The "phone" is a fake WebSocket client: it answers `pair` with
 * `pair_result` (phone token `tok-oauth-test`) and `tool_call` with a
 * `tool_result` echoing the tool + the token it received — so the
 * tests can prove the relay forwards the PHONE token, never the OAuth
 * token — and refuses calls whose token is not the phone token.
 * Tool calls are counted, so the tier-gating test can prove a refused
 * write never reaches the phone.
 */
import test from "node:test";
import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import { Miniflare } from "miniflare";

const BASE = "http://localhost";
const DEVICE = "dev_oauth";
const PHONE_TOKEN = "tok-oauth-test";
const REDIRECT = "https://chatgpt.com/connector_platform_oauth_redirect";

let mf;
let phoneCalls = 0;

async function start() {
  mf = new Miniflare({
    modules: true,
    scriptPath: "./dist/worker.mjs",
    durableObjects: { DEVICE_DO: { className: "DeviceDO", useSQLite: true } },
    compatibilityDate: "2026-08-06", // ceiling of the bundled workerd
  });
  await mf.ready;
}

async function stop() {
  if (mf) await mf.dispose();
  mf = undefined;
}

function pkce(verifier) {
  return createHash("sha256").update(verifier).digest("base64url");
}

async function connectPhone() {
  const res = await mf.dispatchFetch(`${BASE}/device/${DEVICE}`, {
    headers: { Upgrade: "websocket" },
  });
  assert.equal(res.status, 101);
  const ws = res.webSocket;
  ws.accept();
  ws.addEventListener("message", (event) => {
    const frame = JSON.parse(event.data);
    if (frame.type === "pair") {
      // Mirrors PairingManager: only the right key yields a token.
      if (frame.key === "wrong-key") {
        ws.send(JSON.stringify({ type: "pair_error", id: frame.id, error: "pairing key not accepted" }));
      } else {
        ws.send(JSON.stringify({ type: "pair_result", id: frame.id, token: PHONE_TOKEN }));
      }
    } else if (frame.type === "tool_call") {
      phoneCalls += 1;
      if (frame.token !== PHONE_TOKEN) {
        ws.send(JSON.stringify({ type: "tool_error", id: frame.id, error: "unauthorized" }));
      } else {
        ws.send(JSON.stringify({
          type: "tool_result", id: frame.id,
          result: { tool: frame.tool, tokenSeen: frame.token },
        }));
      }
    } else if (frame.type === "ping") {
      ws.send(JSON.stringify({ type: "pong", id: frame.id }));
    }
  });
  return ws;
}

async function post(path, body, headers = {}) {
  const res = await mf.dispatchFetch(`${BASE}${path}`, {
    method: "POST",
    headers: { "Content-Type": "application/json", ...headers },
    body: JSON.stringify(body),
  });
  return { status: res.status, json: await res.json() };
}

async function postForm(path, fields, { manualRedirect = false } = {}) {
  const res = await mf.dispatchFetch(`${BASE}${path}`, {
    method: "POST",
    headers: { "Content-Type": "application/x-www-form-urlencoded" },
    body: new URLSearchParams(fields),
    redirect: manualRedirect ? "manual" : "follow",
  });
  return res;
}

async function registerClient() {
  const { status, json } = await post(`/oauth/register?device=${DEVICE}`, {
    redirect_uris: [REDIRECT],
    client_name: "ChatGPT",
  });
  assert.equal(status, 201);
  return json.client_id;
}

/** Full authorize → token flow. Returns {access, refresh}. */
async function authorizeAndExchange(tier, scope = "offline_access") {
  const clientId = await registerClient();
  const verifier = `verifier-${tier}-${Math.random().toString(36).slice(2)}`;
  const challenge = pkce(verifier);
  const state = "state-123";
  const authUrl = `/oauth/authorize?response_type=code&client_id=${clientId}` +
    `&redirect_uri=${encodeURIComponent(REDIRECT)}&code_challenge=${challenge}` +
    `&code_challenge_method=S256&scope=${encodeURIComponent(scope)}&state=${state}&device=${DEVICE}`;
  const form = await mf.dispatchFetch(`${BASE}${authUrl}`);
  assert.equal(form.status, 200, "authorize GET renders the approval form");

  const approval = await postForm("/oauth/authorize", {
    device: DEVICE,
    client_id: clientId,
    redirect_uri: REDIRECT,
    code_challenge: challenge,
    scope,
    state,
    key: "k-oauth",
    tier,
  }, { manualRedirect: true });
  assert.equal(approval.status, 302, "approval redirects to the client");
  const location = approval.headers.get("location");
  assert.ok(location.startsWith(REDIRECT), `redirects to ChatGPT, got ${location}`);
  const code = new URL(location).searchParams.get("code");
  assert.ok(code?.startsWith("ndm_code_"), "code issued");
  assert.equal(new URL(location).searchParams.get("state"), state);

  const tokenRes = await postForm("/oauth/token", {
    grant_type: "authorization_code",
    code,
    code_verifier: verifier,
    redirect_uri: REDIRECT,
    client_id: clientId,
  });
  assert.equal(tokenRes.status, 200, "token exchange succeeds");
  const tokens = await tokenRes.json();
  assert.ok(tokens.access_token?.startsWith("ndm_at_"), "access token issued");
  return { access: tokens.access_token, refresh: tokens.refresh_token, clientId };
}

async function mcpCall(token, method, params) {
  const res = await mf.dispatchFetch(`${BASE}/mcp`, {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      "X-NeoDM-Device": DEVICE,
      Authorization: `Bearer ${token}`,
    },
    body: JSON.stringify({ jsonrpc: "2.0", id: 1, method, params }),
  });
  return { status: res.status, json: await res.json() };
}

test("discovery document", async () => {
  try {
    await start();
    const res = await mf.dispatchFetch(`${BASE}/.well-known/oauth-authorization-server`);
    assert.equal(res.status, 200);
    const doc = await res.json();
    assert.equal(doc.code_challenge_methods_supported[0], "S256");
    assert.ok(doc.authorization_endpoint.endsWith("/oauth/authorize"));
    assert.ok(doc.token_endpoint.endsWith("/oauth/token"));
    assert.ok(doc.registration_endpoint.endsWith("/oauth/register"));
  } finally {
    await stop();
  }
});

test("DCR register rejects a non-https redirect_uri", async () => {
  try {
    await start();
    const { status } = await post(`/oauth/register?device=${DEVICE}`, {
      redirect_uris: ["http://evil.example/cb"],
    });
    assert.equal(status, 400);
  } finally {
    await stop();
  }
});

test("full flow: read grant lists, phone sees the phone token", async () => {
  try {
    await start();
    const phone = await connectPhone();
    const { access, refresh } = await authorizeAndExchange("read");
    assert.ok(refresh?.startsWith("ndm_rt_"), "refresh token issued with offline_access");

    const list = await mcpCall(access, "tools/call", { name: "list_downloads", arguments: {} });
    assert.equal(list.status, 200);
    const text = list.json.result.content[0].text;
    assert.ok(text.includes("list_downloads"), "read tool allowed");
    assert.ok(text.includes(PHONE_TOKEN), "relay forwarded the phone token, not the OAuth token");
    phone.close();
  } finally {
    await stop();
  }
});

test("read grant refuses a write tool before any phone round-trip", async () => {
  try {
    await start();
    const phone = await connectPhone();
    const { access } = await authorizeAndExchange("read");
    const before = phoneCalls;
    const call = await mcpCall(access, "tools/call", { name: "add_download", arguments: { url: "https://example.com/f.bin" } });
    assert.equal(call.status, 200);
    assert.ok(call.json.error, "write refused as a JSON-RPC error");
    assert.match(call.json.error.message, /read-only|Business/, "error names the tier");
    assert.equal(phoneCalls, before, "the phone never saw the refused call");
    phone.close();
  } finally {
    await stop();
  }
});

test("write grant allows a write tool", async () => {
  try {
    await start();
    const phone = await connectPhone();
    const { access } = await authorizeAndExchange("write");
    const call = await mcpCall(access, "tools/call", { name: "add_download", arguments: { url: "https://example.com/f.bin" } });
    assert.equal(call.status, 200);
    assert.ok(!call.json.error, "write allowed");
    assert.ok(call.json.result.content[0].text.includes("add_download"));
    phone.close();
  } finally {
    await stop();
  }
});

test("wrong PKCE verifier fails the exchange", async () => {
  try {
    await start();
    await connectPhone();
    const clientId = await registerClient();
    const verifier = "correct-verifier";
    const challenge = pkce(verifier);
    const approval = await postForm("/oauth/authorize", {
      device: DEVICE,
      client_id: clientId,
      redirect_uri: REDIRECT,
      code_challenge: challenge,
      scope: "offline_access",
      state: "",
      key: "k-oauth",
      tier: "read",
    }, { manualRedirect: true });
    const code = new URL(approval.headers.get("location")).searchParams.get("code");
    const tokenRes = await postForm("/oauth/token", {
      grant_type: "authorization_code",
      code,
      code_verifier: "wrong-verifier",
      redirect_uri: REDIRECT,
      client_id: clientId,
    });
    assert.equal(tokenRes.status, 400);
    assert.equal((await tokenRes.json()).error, "invalid_grant");
  } finally {
    await stop();
  }
});

test("an auth code is single-use", async () => {
  try {
    await start();
    await connectPhone();
    const clientId = await registerClient();
    const verifier = "once-verifier";
    const challenge = pkce(verifier);
    const approval = await postForm("/oauth/authorize", {
      device: DEVICE,
      client_id: clientId,
      redirect_uri: REDIRECT,
      code_challenge: challenge,
      scope: "",
      state: "",
      key: "k-oauth",
      tier: "read",
    }, { manualRedirect: true });
    const code = new URL(approval.headers.get("location")).searchParams.get("code");
    const first = await postForm("/oauth/token", {
      grant_type: "authorization_code", code, code_verifier: verifier,
      redirect_uri: REDIRECT, client_id: clientId,
    });
    assert.equal(first.status, 200);
    const second = await postForm("/oauth/token", {
      grant_type: "authorization_code", code, code_verifier: verifier,
      redirect_uri: REDIRECT, client_id: clientId,
    });
    assert.equal(second.status, 400, "reused code refused");
  } finally {
    await stop();
  }
});

test("refresh rotates the token; the old refresh dies", async () => {
  try {
    await start();
    await connectPhone();
    const { access, refresh, clientId } = await authorizeAndExchange("read");
    const rotated = await postForm("/oauth/token", {
      grant_type: "refresh_token",
      refresh_token: refresh,
      client_id: clientId,
    });
    assert.equal(rotated.status, 200);
    const next = await rotated.json();
    assert.ok(next.access_token?.startsWith("ndm_at_"));
    assert.notEqual(next.access_token, access, "new access token issued");
    assert.ok(next.refresh_token?.startsWith("ndm_rt_"), "refresh rotated");

    const reuse = await postForm("/oauth/token", {
      grant_type: "refresh_token",
      refresh_token: refresh,
      client_id: clientId,
    });
    assert.equal(reuse.status, 400, "old refresh token dead");

    const list = await mcpCall(next.access_token, "tools/call", { name: "list_downloads", arguments: {} });
    assert.equal(list.status, 200);
    assert.ok(!list.json.error, "rotated access token works");
  } finally {
    await stop();
  }
});

test("no offline_access scope means no refresh token", async () => {
  try {
    await start();
    await connectPhone();
    const { access, refresh } = await authorizeAndExchange("read", "");
    assert.ok(access?.startsWith("ndm_at_"));
    assert.equal(refresh, undefined);
  } finally {
    await stop();
  }
});

test("revoked access token no longer works", async () => {
  try {
    await start();
    const phone = await connectPhone();
    const { access } = await authorizeAndExchange("read");
    const revoke = await postForm("/oauth/revoke", { token: access });
    assert.equal(revoke.status, 200);
    const list = await mcpCall(access, "tools/call", { name: "list_downloads", arguments: {} });
    assert.equal(list.status, 200);
    // The revoked token falls through to the Muse path; the phone
    // refuses it (it is not the phone token) — isError, never a result.
    assert.equal(list.json.result?.isError, true, "revoked token refused by the phone");
    phone.close();
  } finally {
    await stop();
  }
});

test("wrong pairing key cannot authorize", async () => {
  try {
    await start();
    const phone = await connectPhone();
    const clientId = await registerClient();
    const approval = await postForm("/oauth/authorize", {
      device: DEVICE,
      client_id: clientId,
      redirect_uri: REDIRECT,
      code_challenge: pkce("v"),
      scope: "",
      state: "",
      key: "wrong-key",
      tier: "read",
    }, { manualRedirect: true });
    assert.equal(approval.status, 200, "no redirect — the form re-renders with an error");
    assert.match(await approval.text(), /not accepted/i);
    phone.close();
  } finally {
    await stop();
  }
});
