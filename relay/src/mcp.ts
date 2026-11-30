/**
 * NeoDM relay — the MCP endpoint (Streamable HTTP, JSON-RPC 2.0).
 *
 * Why hand-rolled, not the TS MCP SDK: the SDK's Streamable HTTP
 * transport is built on Node's `http` server objects, which do not
 * exist in a Worker's fetch handler. The surface a client needs here
 * is small — `initialize`, `tools/list`, `tools/call`, `ping`, plus
 * notifications — so the Worker implements exactly that subset and
 * answers plain JSON (no SSE stream). The combined gate's MCP
 * Inspector run is the interop proof; if a client needs more of the
 * protocol (sampling, elicitation, paginated lists), this file grows
 * then — it is not a second MCP implementation, it is the relay's
 * only one.
 *
 * Auth: every call carries `X-NeoDM-Device` (the device id) and
 * `Authorization: Bearer <token>`. The relay NEVER validates the
 * token itself — it forwards it opaquely and the phone checks it per
 * call (`PairingManager.authenticate`). A missing device/token is a
 * 401 before any DO round-trip.
 *
 * OAuth tokens (ChatGPT bridge, `oauth.ts`) are the one exception to
 * "never validates": an `ndm_at_` token is looked up in the device's
 * DO first. If it resolves to a grant, the grant's stored phone token
 * is forwarded instead (the presented token is a relay-side
 * credential, not a phone token) and the grant's plan tier is
 * enforced — a read-only grant refuses every write tool before any
 * phone round-trip. If it does not resolve, the token is treated as
 * a Muse phone token and forwarded opaquely, exactly as before.
 */

import { TOOLS } from "./tools.js";
import type { Env } from "./device-do.js";
import { lookupOAuthGrant, tierAllows, type OAuthGrant } from "./oauth.js";

interface JsonRpcRequest {
  jsonrpc?: unknown;
  id?: unknown;
  method?: unknown;
  params?: Record<string, unknown>;
}

const SERVER_INFO = { name: "NeoDM", version: "0.1.0-alpha" };

export async function handleMcp(
  request: Request,
  env: Env,
): Promise<Response> {
  const deviceId = request.headers.get("X-NeoDM-Device");
  const auth = request.headers.get("Authorization");
  const token = auth?.startsWith("Bearer ") ? auth.slice("Bearer ".length) : null;
  if (!deviceId || !token) {
    return jsonRpcError(null, -32001, "missing device id or token", 401);
  }

  let body: unknown;
  try {
    body = await request.json();
  } catch {
    return jsonRpcError(null, -32700, "body must be JSON", 400);
  }
  const rpc = body as JsonRpcRequest;
  if (rpc.jsonrpc !== "2.0" || typeof rpc.method !== "string") {
    return jsonRpcError(rpc.id ?? null, -32600, "not a JSON-RPC 2.0 request", 400);
  }

  // OAuth (ChatGPT) tokens resolve to a grant; Muse phone tokens do
  // not resolve and keep the opaque-forward path. The resolution is
  // one DO lookup, only for ndm_at_ tokens.
  const grant: OAuthGrant | null = await lookupOAuthGrant(env, deviceId, token);
  const phoneToken = grant ? grant.phoneToken : token;

  // A notification has no id — Streamable HTTP answers 202, no body.
  const isNotification = rpc.id === undefined || rpc.id === null;
  if (isNotification) {
    if (rpc.method.startsWith("notifications/")) {
      return new Response(null, { status: 202 });
    }
    return jsonRpcError(null, -32600, "notification without a known method", 400);
  }

  switch (rpc.method) {
    case "initialize":
      return jsonRpcResult(rpc.id, {
        protocolVersion:
          typeof (rpc.params as Record<string, unknown> | undefined)?.protocolVersion ===
          "string"
            ? (rpc.params as Record<string, unknown>).protocolVersion
            : "2025-06-18",
        capabilities: { tools: {} },
        serverInfo: SERVER_INFO,
      });
    case "ping":
      return jsonRpcResult(rpc.id, {});
    case "tools/list":
      return jsonRpcResult(rpc.id, {
        tools: TOOLS.map((t) => ({
          name: t.name,
          description: t.description,
          inputSchema: t.inputSchema,
        })),
      });
    case "tools/call":
      return handleToolCall(rpc, deviceId, phoneToken, env, grant);
    default:
      return jsonRpcError(rpc.id, -32601, `unknown method: ${rpc.method}`);
  }
}

async function handleToolCall(
  rpc: JsonRpcRequest,
  deviceId: string,
  token: string,
  env: Env,
  grant: OAuthGrant | null,
): Promise<Response> {
  const params = rpc.params as Record<string, unknown> | undefined;
  const name = params?.name;
  const args = (params?.arguments ?? {}) as Record<string, unknown>;
  if (typeof name !== "string") {
    return jsonRpcError(rpc.id ?? null, -32602, "tools/call needs a tool name");
  }
  const known = TOOLS.some((t) => t.name === name);
  if (!known) {
    return jsonRpcError(rpc.id ?? null, -32602, `unknown tool: ${name}`);
  }
  // Plan-tier enforcement (FR-782): a read-only OAuth grant refuses
  // write tools here, before any phone round-trip. Muse phone tokens
  // (grant === null) are never tier-limited — the phone's own
  // permission toggles are the only gate for them.
  if (grant && !tierAllows(name, grant.tier)) {
    return jsonRpcError(
      rpc.id ?? null,
      -32003,
      "this grant is read-only (Plus/Pro) — write tools need a Business, Enterprise or Edu grant",
    );
  }
  const stub = env.DEVICE_DO.get(env.DEVICE_DO.idFromName(deviceId));
  let res: Response;
  try {
    res = await stub.fetch(
      new Request("http://do/tool_call", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          action: "tool_call",
          id: typeof rpc.id === "string" ? rpc.id : crypto.randomUUID(),
          deviceId,
          token,
          tool: name,
          args,
        }),
      }),
    );
  } catch (err) {
    return jsonRpcError(
      rpc.id ?? null,
      -32000,
      `relay error: ${err instanceof Error ? err.message : "unreachable"}`,
    );
  }
  const frame = (await res.json()) as Record<string, unknown>;
  if (frame.type === "tool_error") {
    return jsonRpcResult(rpc.id ?? null, {
      content: [
        { type: "text", text: `Error: ${String(frame.error ?? "tool call failed")}` },
      ],
      isError: true,
    });
  }
  if (frame.type !== "tool_result") {
    // device_offline / rate_limited / timeout come back as DO errors.
    const message = String(
      frame.message ?? frame.error ?? "relay error",
    );
    return jsonRpcError(rpc.id ?? null, -32000, `relay error: ${message}`);
  }
  return jsonRpcResult(rpc.id ?? null, {
    content: [{ type: "text", text: JSON.stringify(frame.result ?? {}) }],
  });
}

function jsonRpcResult(id: unknown, result: unknown): Response {
  return new Response(
    JSON.stringify({ jsonrpc: "2.0", id, result }),
    { status: 200, headers: { "Content-Type": "application/json" } },
  );
}

function jsonRpcError(
  id: unknown,
  code: number,
  message: string,
  httpStatus = 200,
): Response {
  return new Response(
    JSON.stringify({ jsonrpc: "2.0", id, error: { code, message } }),
    { status: httpStatus, headers: { "Content-Type": "application/json" } },
  );
}
