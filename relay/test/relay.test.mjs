/**
 * NeoDM relay tests — echo → pairing → forwarding (T078) + tiers (T088).
 *
 * Runs against the real Worker + DO in Miniflare (no network, no
 * Cloudflare account). The "phone" is a test WebSocket client speaking
 * the same frames as `RelayTransport` (Kotlin): it answers `pair` with
 * `pair_result` and `tool_call` with `tool_result` (or `tool_error`
 * for a wrong token, mirroring `PairingManager.authenticate`).
 *
 * Miniflare quirk: its module locator parses the entry as plain JS,
 * so the tests run against the esbuild bundle (`./dist/worker.mjs`,
 * built by `npm run pretest`) — never the `.ts` sources, and never
 * the raw `tsc` output (its sibling `.js` files resolve as scripts).
 *
 * Run: `npm test` (from relay/). The combined gate's manual run
 * (MCP Inspector + a real phone) is the live proof on top of this.
 */

import assert from "node:assert/strict";
import test from "node:test";
import { Miniflare } from "miniflare";

const BASE = "http://localhost";

let mf;

async function start() {
  mf = new Miniflare({
    modules: true,
    scriptPath: "./dist/worker.mjs",
    durableObjects: { DEVICE_DO: { className: "DeviceDO", useSQLite: true } },
    compatibilityDate: "2026-08-06", // ceiling of the bundled workerd
    // (Miniflare 4.20260730.0 ships workerd 2026-07-30); wrangler.toml
    // keeps the real date — wrangler downloads a newer workerd.
  });
  await mf.ready;
}

async function stop() {
  await mf?.dispose();
}

/** Open a phone socket for `deviceId`; returns the client WebSocket. */
async function connectPhone(deviceId) {
  const res = await mf.dispatchFetch(`${BASE}/device/${deviceId}`, {
    headers: { Upgrade: "websocket" },
  });
  assert.equal(res.status, 101);
  const ws = res.webSocket;
  assert.ok(ws);
  ws.accept();
  return ws;
}

/** Wait for the next message on `ws` (5 s timeout). */
function nextMessage(ws) {
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => reject(new Error("no message in 5 s")), 5000);
    ws.addEventListener("message", (event) => {
      clearTimeout(timer);
      resolve(event.data);
    }, { once: true });
  });
}

async function post(path, body, headers = {}) {
  const res = await mf.dispatchFetch(`${BASE}${path}`, {
    method: "POST",
    headers: { "Content-Type": "application/json", ...headers },
    body: JSON.stringify(body),
  });
  return { status: res.status, json: await res.json() };
}

test("health + echo", async () => {
  try {
    await start();
    const health = await mf.dispatchFetch(`${BASE}/`);
    assert.equal(health.status, 200);
    assert.equal((await health.json()).status, "ok");

    const res = await mf.dispatchFetch(`${BASE}/echo`, {
      headers: { Upgrade: "websocket" },
    });
    assert.equal(res.status, 101);
    const ws = res.webSocket;
    ws.accept();
    const seen = nextMessage(ws);
    ws.send("hello relay");
    assert.equal(await seen, "hello relay");
    ws.close();
  } finally {
    await stop();
  }
});

test("pairing round-trips through Worker -> DO -> phone", async () => {
  try {
    await start();
    const deviceId = "dev_pairtest";
    const phone = await connectPhone(deviceId);
    // The phone answers pair frames the way RelayTransport does.
    phone.addEventListener("message", (event) => {
      const frame = JSON.parse(event.data);
      if (frame.type === "pair") {
        if (frame.key === "good-key") {
          phone.send(JSON.stringify({
            type: "pair_result",
            id: frame.id,
            deviceId,
            token: "tok_abc",
          }));
        } else {
          phone.send(JSON.stringify({ type: "pair_error", id: frame.id }));
        }
      }
    });

    const ok = await post("/pair", {
      device: deviceId,
      key: "good-key",
      displayName: "Muse",
    });
    assert.equal(ok.status, 200);
    assert.equal(ok.json.deviceId, deviceId);
    assert.equal(ok.json.token, "tok_abc");

    const bad = await post("/pair", {
      device: deviceId,
      key: "wrong-key",
      displayName: "Muse",
    });
    assert.equal(bad.status, 401);
    assert.equal(bad.json.error, "invalid_key");
    phone.close();
  } finally {
    await stop();
  }
});

test("MCP initialize + tools/list + tools/call round-trip", async () => {
  try {
    await start();
    const deviceId = "dev_mcptest";
    const phone = await connectPhone(deviceId);
    phone.addEventListener("message", (event) => {
      const frame = JSON.parse(event.data);
      if (frame.type === "tool_call") {
        if (frame.token !== "good-token") {
          phone.send(JSON.stringify({
            type: "tool_error",
            id: frame.id,
            error: "not authorized",
          }));
          return;
        }
        phone.send(JSON.stringify({
          type: "tool_result",
          id: frame.id,
          result: { paused: [1] },
        }));
      }
    });
    const headers = {
      "X-NeoDM-Device": deviceId,
      Authorization: "Bearer good-token",
    };

    const init = await post("/mcp", {
      jsonrpc: "2.0",
      id: 1,
      method: "initialize",
      params: { protocolVersion: "2025-06-18", capabilities: {}, clientInfo: { name: "test", version: "0" } },
    }, headers);
    assert.equal(init.status, 200);
    assert.equal(init.json.result.serverInfo.name, "NeoDM");
    assert.equal(init.json.result.protocolVersion, "2025-06-18");

    const list = await post("/mcp", {
      jsonrpc: "2.0",
      id: 2,
      method: "tools/list",
      params: {},
    }, headers);
    assert.equal(list.status, 200);
    assert.equal(list.json.result.tools.length, 11);
    assert.deepEqual(
      list.json.result.tools.map((t) => t.name),
      [
        "list_downloads", "add_download", "pause_downloads",
        "resume_downloads", "remove_downloads", "start_queue",
        "stop_queue", "browser_open", "browser_navigate",
        "browser_extract_links", "browser_extract_media",
      ],
    );

    const call = await post("/mcp", {
      jsonrpc: "2.0",
      id: 3,
      method: "tools/call",
      params: { name: "pause_downloads", arguments: { ids: [1] } },
    }, headers);
    assert.equal(call.status, 200);
    assert.equal(call.json.result.content[0].text, JSON.stringify({ paused: [1] }));

    // Wrong token: the phone refuses, the relay maps it to isError.
    const denied = await post("/mcp", {
      jsonrpc: "2.0",
      id: 4,
      method: "tools/call",
      params: { name: "pause_downloads", arguments: { ids: [1] } },
    }, {
      "X-NeoDM-Device": deviceId,
      Authorization: "Bearer wrong-token",
    });
    assert.equal(denied.status, 200);
    assert.equal(denied.json.result.isError, true);

    // No phone connected: relay error, not a hang.
    const offline = await post("/mcp", {
      jsonrpc: "2.0",
      id: 5,
      method: "tools/call",
      params: { name: "pause_downloads", arguments: { ids: [1] } },
    }, {
      "X-NeoDM-Device": "dev_nobody",
      Authorization: "Bearer good-token",
    });
    assert.equal(offline.status, 200);
    assert.match(offline.json.error.message, /phone is not connected/);
    phone.close();
  } finally {
    await stop();
  }
});

test("origin validation + missing auth fail closed", async () => {
  try {
    await start();
    const evil = await post("/mcp", {
      jsonrpc: "2.0",
      id: 1,
      method: "tools/list",
      params: {},
    }, {
      Origin: "https://evil.example",
      "X-NeoDM-Device": "dev_x",
      Authorization: "Bearer tok",
    });
    assert.equal(evil.status, 403);

    const noAuth = await post("/mcp", {
      jsonrpc: "2.0",
      id: 1,
      method: "tools/list",
      params: {},
    });
    assert.equal(noAuth.status, 401);
  } finally {
    await stop();
  }
});

test("tool-call rate limit (60/min per device)", async () => {
  try {
    await start();
    const deviceId = "dev_ratelimit";
    const phone = await connectPhone(deviceId);
    phone.addEventListener("message", (event) => {
      const frame = JSON.parse(event.data);
      if (frame.type === "tool_call") {
        phone.send(JSON.stringify({
          type: "tool_result",
          id: frame.id,
          result: {},
        }));
      }
    });
    const headers = {
      "X-NeoDM-Device": deviceId,
      Authorization: "Bearer good-token",
    };
    let limited = 0;
    for (let i = 0; i < 65; i++) {
      const res = await post("/mcp", {
        jsonrpc: "2.0",
        id: 100 + i,
        method: "tools/call",
        params: { name: "list_downloads", arguments: {} },
      }, headers);
      if (res.json.error) limited++;
    }
    assert.ok(limited >= 5, `expected >=5 rate-limited calls, got ${limited}`);
    phone.close();
  } finally {
    await stop();
  }
});
