// Smoke check against a live `wrangler dev` (T082).
// Usage: npm run dev  (in another shell), then: node scripts/smoke.mjs
// The "phone" is a fake WebSocket client speaking the same frames as
// `RelayTransport` (Kotlin). Exits non-zero on the first failed check.

const BASE = "http://127.0.0.1:8787";
const DEVICE = "dev_smoke";
const TOKEN = "tok-smoke-7c";

function check(name, ok, extra = "") {
  console.log(`${ok ? "PASS" : "FAIL"} ${name}${extra ? ` — ${extra}` : ""}`);
  if (!ok) process.exitCode = 1;
}

const phone = new WebSocket(`ws://127.0.0.1:8787/device/${DEVICE}`);
const phoneReady = new Promise((resolve, reject) => {
  phone.onopen = () => resolve();
  phone.onerror = (e) => reject(new Error("phone ws failed: " + e.message));
});
phone.onmessage = (ev) => {
  const frame = JSON.parse(ev.data);
  if (frame.type === "pair") {
    phone.send(JSON.stringify({ type: "pair_result", id: frame.id, token: TOKEN }));
  } else if (frame.type === "tool_call") {
    if (frame.token !== TOKEN) {
      phone.send(JSON.stringify({ type: "tool_error", id: frame.id, error: "unauthorized" }));
    } else {
      phone.send(JSON.stringify({
        type: "tool_result", id: frame.id,
        result: { tool: frame.tool, ok: true, echoedArgs: frame.args },
      }));
    }
  } else if (frame.type === "ping") {
    phone.send(JSON.stringify({ type: "pong", id: frame.id }));
  }
};
await phoneReady;
check("phone ws connected", true);

// 1. health
const health = await (await fetch(`${BASE}/`)).json();
check("GET / health", health.status === "ok", JSON.stringify(health));

// 2. echo
const echo = new WebSocket(`ws://127.0.0.1:8787/echo`);
await new Promise((r) => (echo.onopen = r));
const echoSeen = new Promise((r) => (echo.onmessage = (ev) => r(ev.data)));
echo.send("hello relay");
check("echo round-trip", (await echoSeen) === "hello relay");
echo.close();

// 3. pairing
const pairRes = await fetch(`${BASE}/pair`, {
  method: "POST",
  headers: { "Content-Type": "application/json" },
  body: JSON.stringify({ device: DEVICE, key: "k-smoke", displayName: "smoke" }),
});
const pair = await pairRes.json();
check("POST /pair", pairRes.status === 200 && pair.token === TOKEN, `status=${pairRes.status}`);

// 4. MCP initialize + tools/list
async function mcp(body, token) {
  const res = await fetch(`${BASE}/mcp`, {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      "X-NeoDM-Device": DEVICE,
      ...(token ? { Authorization: `Bearer ${token}` } : {}),
    },
    body: JSON.stringify(body),
  });
  return { status: res.status, json: await res.json() };
}
const init = await mcp({ jsonrpc: "2.0", id: 1, method: "initialize", params: { protocolVersion: "2025-06-18", capabilities: {}, clientInfo: { name: "smoke", version: "0" } } }, TOKEN);
check("MCP initialize", init.status === 200 && init.json.result?.serverInfo?.name === "NeoDM", `status=${init.status}`);
const list = await mcp({ jsonrpc: "2.0", id: 2, method: "tools/list", params: {} }, TOKEN);
check("MCP tools/list = 11 tools", list.status === 200 && list.json.result?.tools?.length === 11, `got=${list.json.result?.tools?.length}`);
const noAuth = await mcp({ jsonrpc: "2.0", id: 20, method: "tools/list", params: {} });
check("tools/list without token refused", noAuth.status === 401, `status=${noAuth.status}`);

// 5. tools/call forwarded to the phone
const call = await mcp({ jsonrpc: "2.0", id: 3, method: "tools/call", params: { name: "list_downloads", arguments: {} } }, TOKEN);
check("MCP tools/call forwarded", call.status === 200 && call.json.result?.content?.[0]?.text?.includes("list_downloads"), `status=${call.status} ${JSON.stringify(call.json).slice(0, 160)}`);

// 6. wrong token refused by the phone — MCP semantics: the tool
// error comes back as a result with isError: true (status 200),
// never as a successful result.
const bad = await mcp({ jsonrpc: "2.0", id: 4, method: "tools/call", params: { name: "list_downloads", arguments: {} } }, "wrong-token");
check("wrong token refused", bad.json.result?.isError === true, `status=${bad.status}`);
phone.close();
console.log("smoke done");
