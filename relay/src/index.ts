/**
 * NeoDM relay — Worker entry (FR-731–FR-739, contracts §9).
 *
 * Routes (all HTTPS/WSS only — plain HTTP is rejected by the
 * platform's `workers_dev` TLS; the relay never serves cleartext):
 * - `GET /` — health (`{"status":"ok"}`).
 * - `GET /echo` (WS upgrade) — echo socket (build order step 1).
 * - `POST /pair` — pairing (step 2): `{device, key, displayName}` →
 *   the device DO forwards the key to the phone; the phone validates
 *   it and the token comes back. 401 is one generic message — never
 *   whether the key existed, was used, or expired.
 * - `POST /mcp` — MCP Streamable HTTP (step 3, see `mcp.ts`).
 * - `GET /device/<id>` (WS upgrade) — the phone's outbound WSS to
 *   its own DO (one DO per device).
 *
 * Origin/Host validation (FR-734): a present `Origin` whose host is
 * neither the request `Host` nor localhost is rejected (DNS-rebinding
 * defence). A missing Origin is allowed — native/bridge clients send
 * none. Host pinning to the real relay hostname lands with FR-738
 * (the hostname is the pin value, and it is still OPEN).
 *
 * Rate limits live in the DO (per device): 60 tool calls/min, 5
 * pairing attempts/min. The Worker enforces nothing per IP beyond
 * that — the DO is the enforcement point.
 *
 * The relay never stores download content or file bytes (FR-737) and
 * never logs a token or key.
 */

import { DeviceDO, type Env } from "./device-do.js";
import { handleMcp } from "./mcp.js";
import { handleOAuth } from "./oauth.js";

export { DeviceDO };

export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    const url = new URL(request.url);
    const origin = request.headers.get("Origin");
    if (origin && !isAllowedOrigin(origin, url)) {
      return json({ error: "forbidden", message: "origin not allowed" }, 403);
    }

    if (url.pathname === "/" && request.method === "GET") {
      return json({ status: "ok", service: "neodm-relay" });
    }

    if (url.pathname === "/echo") {
      return handleEcho(request);
    }

    if (url.pathname === "/pair" && request.method === "POST") {
      return handlePair(request, env);
    }

    if (url.pathname === "/mcp" && request.method === "POST") {
      return handleMcp(request, env);
    }

    if (
      url.pathname === "/.well-known/oauth-authorization-server" ||
      url.pathname.startsWith("/oauth/")
    ) {
      return handleOAuth(request, env);
    }

    const deviceMatch = /^\/device\/([A-Za-z0-9_-]+)$/.exec(url.pathname);
    if (deviceMatch) {
      if (request.headers.get("Upgrade") !== "websocket") {
        return json(
          { error: "bad_request", message: "device path needs a WebSocket upgrade" },
          400,
        );
      }
      const stub = env.DEVICE_DO.get(env.DEVICE_DO.idFromName(deviceMatch[1]!));
      return stub.fetch(request);
    }

    return json({ error: "not_found", message: "unknown path" }, 404);
  },
};

function isAllowedOrigin(origin: string, url: URL): boolean {
  let host: string;
  try {
    host = new URL(origin).host;
  } catch {
    return false;
  }
  if (host === url.host) return true;
  // Local development: the phone/Inspector runs on localhost.
  return host.startsWith("localhost:") || host === "localhost" ||
    host.startsWith("127.0.0.1:");
}

function handleEcho(request: Request): Response {
  if (request.headers.get("Upgrade") !== "websocket") {
    return json({ error: "bad_request", message: "echo needs a WebSocket upgrade" }, 400);
  }
  const pair = new WebSocketPair();
  const server = pair[1];
  server.accept();
  server.addEventListener("message", (event) => {
    server.send(event.data);
  });
  return new Response(null, { status: 101, webSocket: pair[0] });
}

async function handlePair(request: Request, env: Env): Promise<Response> {
  let body: unknown;
  try {
    body = await request.json();
  } catch {
    return json({ error: "bad_request", message: "body must be JSON" }, 400);
  }
  const { device, key, displayName } = body as Record<string, unknown>;
  if (typeof device !== "string" || typeof key !== "string" || device === "" || key === "") {
    return json({ error: "bad_request", message: "device and key are required" }, 400);
  }
  const stub = env.DEVICE_DO.get(env.DEVICE_DO.idFromName(device));
  let res: Response;
  try {
    res = await stub.fetch(
      new Request("http://do/pair", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          action: "pair",
          id: crypto.randomUUID(),
          key,
          displayName: typeof displayName === "string" ? displayName : "Muse",
        }),
      }),
    );
  } catch (err) {
    return json(
      { error: "relay_error", message: err instanceof Error ? err.message : "unreachable" },
      502,
    );
  }
  const frame = (await res.json()) as Record<string, unknown>;
  if (frame.type === "pair_result") {
    return json({ deviceId: frame.deviceId, token: frame.token });
  }
  if (frame.type === "pair_error") {
    return json(
      { error: "invalid_key", message: "invalid or expired pairing key" },
      401,
    );
  }
  // device_offline / rate_limited / timeout — pass the DO's status through.
  return json(
    {
      error: String(frame.error ?? "relay_error"),
      message: String(frame.message ?? "pairing failed"),
    },
    res.status,
  );
}

function json(value: Record<string, unknown>, status = 200): Response {
  return new Response(JSON.stringify(value), {
    status,
    headers: { "Content-Type": "application/json" },
  });
}
