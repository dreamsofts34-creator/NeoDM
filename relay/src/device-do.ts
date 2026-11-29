/**
 * NeoDM relay — Durable Object: one per device (DO id = device id).
 *
 * Holds the phone's live WebSocket and forwards frames both ways:
 * - Worker -> phone: `tool_call` / `pair` frames (JSON).
 * - Phone -> Worker: `tool_result` / `tool_error` / `pair_result` /
 *   `pair_error` frames, matched to the pending request by `id`.
 *
 * No download content is ever stored or forwarded as bytes — only
 * command JSON and result JSON (FR-737). No token is ever logged.
 * Rate limits (per device, sliding window): 60 tool calls/min,
 * 5 pairing attempts/min. A timed-out call rejects — the caller
 * (Muse, via the Worker) sees a relay error, never a silent hang.
 */

import { DurableObject } from "cloudflare:workers";

export interface Env {
  DEVICE_DO: DurableObjectNamespace<DeviceDO>;
}

interface Pending {
  resolve: (value: unknown) => void;
  reject: (reason: Error) => void;
  timer: ReturnType<typeof setTimeout>;
}

const TOOL_CALL_TIMEOUT_MS = 30_000;
const PAIR_TIMEOUT_MS = 30_000;
const TOOL_CALLS_PER_MINUTE = 60;
const PAIR_ATTEMPTS_PER_MINUTE = 5;

export class DeviceDO extends DurableObject<Env> {
  private phoneSocket: WebSocket | null = null;
  private pending = new Map<string, Pending>();
  private callTimes: number[] = [];
  private pairTimes: number[] = [];

  constructor(ctx: DurableObjectState, env: Env) {
    super(ctx, env);
    // OAuth grant store (7.9): SQLite, one row per client / auth code /
    // token. Tables are created idempotently; the DO is single-threaded,
    // so no migration lock is needed. Tokens are stored by SHA-256 hash
    // (a DB read never yields a usable token); the phone token bound to
    // a grant IS stored reversibly — the relay must present it to the
    // phone on every forwarded call. Revoking a grant deletes its rows.
    this.ctx.blockConcurrencyWhile(async () => {
      const sql = this.ctx.storage.sql;
      sql.exec(
        `CREATE TABLE IF NOT EXISTS oauth_clients(
          client_id TEXT PRIMARY KEY,
          redirect_uris TEXT NOT NULL,
          created_at INTEGER NOT NULL)`,
      );
      sql.exec(
        `CREATE TABLE IF NOT EXISTS oauth_codes(
          code_hash TEXT PRIMARY KEY,
          client_id TEXT NOT NULL,
          device_id TEXT NOT NULL,
          phone_token TEXT NOT NULL,
          tier TEXT NOT NULL,
          redirect_uri TEXT NOT NULL,
          code_challenge TEXT NOT NULL,
          scope TEXT NOT NULL,
          expires_at INTEGER NOT NULL)`,
      );
      sql.exec(
        `CREATE TABLE IF NOT EXISTS oauth_tokens(
          token_hash TEXT PRIMARY KEY,
          kind TEXT NOT NULL,
          client_id TEXT NOT NULL,
          device_id TEXT NOT NULL,
          phone_token TEXT NOT NULL,
          tier TEXT NOT NULL,
          scope TEXT NOT NULL,
          expires_at INTEGER NOT NULL)`,
      );
    });
  }

  async fetch(request: Request): Promise<Response> {
    const upgrade = request.headers.get("Upgrade");
    if (upgrade === "websocket") {
      // A new phone socket replaces the old one (one live socket per
      // device — the old phone is gone or reconnecting).
      for (const ws of this.ctx.getWebSockets()) {
        try {
          ws.close(1000, "replaced by a new connection");
        } catch {
          // Already dead — ignore.
        }
      }
      const pair = new WebSocketPair();
      this.ctx.acceptWebSocket(pair[1]);
      this.phoneSocket = pair[1];
      return new Response(null, { status: 101, webSocket: pair[0] });
    }

    let body: unknown;
    try {
      body = await request.json();
    } catch {
      return json({ error: "bad_request", message: "body must be JSON" }, 400);
    }
    const action = (body as { action?: unknown }).action;
    if (action === "tool_call") return this.forwardToolCall(body as Record<string, unknown>);
    if (action === "pair") return this.forwardPair(body as Record<string, unknown>);
    if (action === "oauth") return this.oauthOp(body as Record<string, unknown>);
    return json({ error: "bad_request", message: "unknown action" }, 400);
  }

  async webSocketMessage(_ws: WebSocket, message: string | ArrayBuffer): Promise<void> {
    if (typeof message !== "string") return;
    let frame: Record<string, unknown>;
    try {
      frame = JSON.parse(message) as Record<string, unknown>;
    } catch {
      return;
    }
    const type = frame.type;
    if (type === "pong") return;
    if (
      type === "tool_result" ||
      type === "tool_error" ||
      type === "pair_result" ||
      type === "pair_error"
    ) {
      const id = frame.id;
      if (typeof id !== "string") return;
      const pending = this.pending.get(id);
      if (!pending) return; // Stale or already timed out — ignore.
      this.pending.delete(id);
      clearTimeout(pending.timer);
      pending.resolve(frame);
    }
    // Unknown frames are ignored (never logged — they may carry content).
  }

  async webSocketClose(_ws: WebSocket): Promise<void> {
    this.dropPhone("phone socket closed");
  }

  async webSocketError(_ws: WebSocket): Promise<void> {
    this.dropPhone("phone socket error");
  }

  private dropPhone(reason: string): void {
    this.phoneSocket = null;
    for (const [id, pending] of this.pending) {
      this.pending.delete(id);
      clearTimeout(pending.timer);
      pending.reject(new Error(reason));
    }
  }

  private livePhoneSocket(): WebSocket | null {
    if (this.phoneSocket && this.phoneSocket.readyState === WebSocket.OPEN) {
      return this.phoneSocket;
    }
    // After hibernation the field is lost; re-acquire from the runtime.
    const open = this.ctx
      .getWebSockets()
      .filter((ws) => ws.readyState === WebSocket.OPEN);
    this.phoneSocket = open[0] ?? null;
    return this.phoneSocket;
  }

  private rateLimited(times: number[], limit: number, now: number): boolean {
    while (times.length > 0 && times[0]! <= now - 60_000) times.shift();
    if (times.length >= limit) return true;
    times.push(now);
    return false;
  }

  private async forwardToolCall(body: Record<string, unknown>): Promise<Response> {
    const now = Date.now();
    if (this.rateLimited(this.callTimes, TOOL_CALLS_PER_MINUTE, now)) {
      return json(
        { error: "rate_limited", message: "too many tool calls — slow down" },
        429,
      );
    }
    const socket = this.livePhoneSocket();
    if (!socket) {
      return json(
        { error: "device_offline", message: "phone is not connected to the relay" },
        503,
      );
    }
    const id = typeof body.id === "string" ? body.id : crypto.randomUUID();
    const frame = JSON.stringify({
      type: "tool_call",
      id,
      deviceId: body.deviceId ?? null,
      token: body.token ?? null,
      tool: body.tool ?? null,
      args: body.args ?? {},
    });
    try {
      socket.send(frame);
    } catch {
      return json(
        { error: "device_offline", message: "phone socket is not writable" },
        503,
      );
    }
    return this.awaitFrame(id, TOOL_CALL_TIMEOUT_MS);
  }

  private async forwardPair(body: Record<string, unknown>): Promise<Response> {
    const now = Date.now();
    if (this.rateLimited(this.pairTimes, PAIR_ATTEMPTS_PER_MINUTE, now)) {
      return json(
        { error: "rate_limited", message: "too many pairing attempts — wait a minute" },
        429,
      );
    }
    const socket = this.livePhoneSocket();
    if (!socket) {
      return json(
        { error: "device_offline", message: "phone is not connected to the relay" },
        503,
      );
    }
    const id = typeof body.id === "string" ? body.id : crypto.randomUUID();
    try {
      socket.send(
        JSON.stringify({
          type: "pair",
          id,
          key: body.key ?? null,
          displayName: body.displayName ?? "Muse",
        }),
      );
    } catch {
      return json(
        { error: "device_offline", message: "phone socket is not writable" },
        503,
      );
    }
    return this.awaitFrame(id, PAIR_TIMEOUT_MS);
  }

  /**
   * OAuth grant store (7.9). One `oauth` action with an `op` field —
   * the Worker is the authorization server, the DO is only its store.
   * All rows are looked up by SHA-256 hash of the presented value.
   * Expired rows are deleted lazily on read (no background sweeper —
   * DOs hibernate; stale rows are tiny and never usable past expiry).
   */
  private oauthOp(body: Record<string, unknown>): Response {
    const sql = this.ctx.storage.sql;
    const op = body.op;
    const now = Date.now();
    if (op === "client_put") {
      const clientId = body.client_id;
      const redirectUris = body.redirect_uris;
      if (typeof clientId !== "string" || typeof redirectUris !== "string") {
        return json({ error: "bad_request", message: "client_id and redirect_uris required" }, 400);
      }
      sql.exec(
        `INSERT OR REPLACE INTO oauth_clients(client_id, redirect_uris, created_at)
         VALUES(?, ?, ?)`,
        clientId,
        redirectUris,
        now,
      );
      return json({ ok: true });
    }
    if (op === "client_get") {
      const row = (sql
        .exec(`SELECT client_id, redirect_uris FROM oauth_clients WHERE client_id = ?`, body.client_id)
        .toArray() as Record<string, unknown>[])[0] ?? null;
      return json(row ? { client_id: row.client_id, redirect_uris: row.redirect_uris } : { client_id: null });
    }
    if (op === "code_put") {
      sql.exec(
        `INSERT INTO oauth_codes(code_hash, client_id, device_id, phone_token, tier, redirect_uri, code_challenge, scope, expires_at)
         VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?)`,
        body.code_hash, body.client_id, body.device_id, body.phone_token,
        body.tier, body.redirect_uri, body.code_challenge, body.scope, body.expires_at,
      );
      return json({ ok: true });
    }
    if (op === "code_consume") {
      const row = (sql
        .exec(`SELECT * FROM oauth_codes WHERE code_hash = ?`, body.code_hash)
        .toArray() as Record<string, unknown>[])[0] ?? null;
      if (row) {
        sql.exec(`DELETE FROM oauth_codes WHERE code_hash = ?`, body.code_hash);
      }
      if (!row || (row.expires_at as number) <= now) return json({ code: null });
      return json({ code: row });
    }
    if (op === "token_put") {
      sql.exec(
        `INSERT INTO oauth_tokens(token_hash, kind, client_id, device_id, phone_token, tier, scope, expires_at)
         VALUES(?, ?, ?, ?, ?, ?, ?, ?)`,
        body.token_hash, body.kind, body.client_id, body.device_id,
        body.phone_token, body.tier, body.scope, body.expires_at,
      );
      return json({ ok: true });
    }
    if (op === "token_get") {
      const row = (sql
        .exec(`SELECT * FROM oauth_tokens WHERE token_hash = ?`, body.token_hash)
        .toArray() as Record<string, unknown>[])[0] ?? null;
      if (row && (row.expires_at as number) <= now) {
        sql.exec(`DELETE FROM oauth_tokens WHERE token_hash = ?`, body.token_hash);
        return json({ token: null });
      }
      return json({ token: row ?? null });
    }
    if (op === "token_delete") {
      sql.exec(`DELETE FROM oauth_tokens WHERE token_hash = ?`, body.token_hash);
      return json({ ok: true });
    }
    return json({ error: "bad_request", message: "unknown oauth op" }, 400);
  }

  private awaitFrame(id: string, timeoutMs: number): Promise<Response> {
    return new Promise<Response>((resolve) => {
      const timer = setTimeout(() => {
        this.pending.delete(id);
        resolve(
          json(
            { error: "timeout", message: "phone did not answer in time" },
            504,
          ),
        );
      }, timeoutMs);
      this.pending.set(id, {
        resolve: (frame) => resolve(json(frame as Record<string, unknown>)),
        reject: (err) =>
          resolve(json({ error: "relay_error", message: err.message }, 502)),
        timer,
      });
    });
  }
}

function json(value: Record<string, unknown>, status = 200): Response {
  return new Response(JSON.stringify(value), {
    status,
    headers: { "Content-Type": "application/json" },
  });
}
