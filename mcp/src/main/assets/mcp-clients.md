# Connecting an AI client to NeoDM (MCP)

NeoDM exposes its downloads to AI assistants over MCP (Model Context
Protocol) on your local network. One MCP server, one tool set — the
same 11 tools, the same permissions, the same audit log, whether the
client reaches the phone over your home Wi-Fi or through the relay.

## 1. Turn the server on

1. In NeoDM, open **Settings → AI access**.
2. Turn **MCP** on. The server binds your phone's private Wi-Fi
   address on fixed port **3000** and shows its URL and SHA-256
   certificate fingerprint, for example:

   `https://192.168.1.5:3000/mcp`
3. Turn on the permission categories the assistant may use
   (Downloads, Queue, Browser). Every category is OFF by default —
   nothing is shared until you switch it on.
4. The server turns itself off automatically after the auto-off
   time (default 30 minutes) and when the screen turns off.

The server only binds on a trusted home Wi-Fi network. It never
binds on mobile data, on a public/captive-portal Wi-Fi, or on a
public IP address.

## 2. Clients that connect directly

These clients speak Streamable HTTP and can reach the phone on your
LAN. Use the URL shown in Settings (with your phone's IP).

### Claude Code

```bash
claude mcp add --transport http neodm https://<phone-ip>:3000/mcp
```

### Cursor

Settings → MCP → Add new MCP server, transport `http`, URL
`https://<phone-ip>:3000/mcp`.

### MCP Inspector

```bash
npx @modelcontextprotocol/inspector
```

Then connect to `https://<phone-ip>:3000/mcp` with transport
`streamable-http`.

## 3. TLS: the certificate

The server uses HTTPS with a self-signed certificate (mode a).
Your client must trust that certificate, or it will refuse to
connect. Two ways:

- **Install the certificate** on the machine running the client
  (export it from Settings — the fingerprint shown there must
  match the certificate you install), or
- **Point Node-based clients at it** with the CA bundle:

  ```bash
  NODE_EXTRA_CA_CERTS=/path/to/neodm-mcp-ca.pem claude mcp add --transport http neodm https://<phone-ip>:3000/mcp
  ```

Always check the SHA-256 fingerprint in Settings against the one
your client reports. If the fingerprints do not match, do not
connect — something is intercepting the connection.

### The pairing token on every call

The LAN endpoint enforces the pairing token — the same key as the
relay. Every request to `/mcp` must carry two headers:

```
X-NeoDM-Device: dev_<your device id>
Authorization: Bearer <your per-device pairing token>
```

A missing or wrong device/token is a `401` before any MCP
handling. Find the device id and token in Settings → Muse se
Connect (the same pair you hand to the relay); if a token leaks,
revoke the device there and pair again — the old token stops
working immediately. Clients that cannot set custom headers
cannot use the LAN server.

### Mode (b): LAN-only HTTP + token — documented opt-in only

A plain-HTTP mode exists in the documentation only, for clients
that cannot do TLS at all: the same URL over `http://`, protected
by the per-device pairing token instead of TLS.

> **Warning:** LAN-only HTTP sends the pairing token in the clear
> on your network. Use it only on a network you fully trust, only
> if your client genuinely cannot do HTTPS, and prefer mode (a)
> whenever you can. The server itself never starts plain HTTP —
> this mode is a documented opt-in, not a shipped default.

## 4. Claude.ai and Claude Desktop cannot reach the LAN server

**Claude.ai** (web) and **Claude Desktop** custom connectors run in
the cloud, not on your machine — they cannot reach a private IP
address on your home network, so they **cannot** connect directly
to `https://<phone-ip>:3000/mcp`.

Use the **mcp-remote** stdio bridge instead: it runs on your
computer, reaches the phone over the LAN, and exposes the server
to the cloud client over stdio:

```bash
npx -y mcp-remote https://<phone-ip>:3000/mcp
```

Point your Claude.ai / Claude Desktop custom connector at that
stdio command. The bridge still uses HTTPS and the same
certificate fingerprint check — the same TLS rules from section 3
apply to the bridge.

## 5. ChatGPT connects through the relay (OAuth, web only)

**ChatGPT custom MCP servers can only be added from ChatGPT on the
web** — the mobile apps cannot add a custom MCP server. Open
[chatgpt.com](https://chatgpt.com) in a browser, then add NeoDM as a
custom MCP server with the relay URL (ask the relay owner for it —
the relay hostname is not fixed yet):

`https://<relay-host>/mcp`

ChatGPT connects through the relay's OAuth bridge — no pairing key
is typed into ChatGPT. The first time you connect, ChatGPT sends
your browser to the relay's approval page, where you:

1. Enter the **pairing key** from NeoDM → Muse se Connect (this
   proves you own the device; the key is checked against your phone
   and never stored), and
2. Pick your **ChatGPT plan tier** — the relay enforces it, and it
   defaults to read-only.

| Your ChatGPT plan | What ChatGPT may do |
| --- | --- |
| Plus / Pro | Read and fetch only: list downloads, extract links/media |
| Business / Enterprise / Edu | Everything, including add, pause, resume, remove, queues, browser open/navigate |

The relay cannot verify your ChatGPT plan against OpenAI — it
enforces the tier you pick on the approval page. If you pick
read-only, every write tool is refused before it reaches your
phone. Your phone's own permission toggles (Settings → AI access)
still apply on top: a category switched off there stops the call
even for a full-write grant.

To disconnect ChatGPT, revoke its grant: the relay deletes the
stored token, and the next call fails. Your phone needs no change —
the grant lives on the relay, not on the phone.

## 6. What the assistant can do

Exactly 11 tools, nothing else:

| Tool | What it does |
| --- | --- |
| `list_downloads` | List downloads (with filters), plus the total transfer speed and free disk space |
| `add_download` | Add a download from a URL |
| `pause_downloads` | Pause downloads by id |
| `resume_downloads` | Resume paused downloads by id |
| `remove_downloads` | Remove downloads by id |
| `start_queue` | Start a queue |
| `stop_queue` | Stop a queue |
| `browser_open` | Open a URL in the in-app browser |
| `browser_navigate` | Navigate the in-app browser to a URL |
| `browser_extract_links` | Extract the links on the open page |
| `browser_extract_media` | Extract the media (audio/video) found on the open page |

No settings, no file paths, no browsing history. Every action the
assistant takes is written to the audit log (Settings → AI access →
Audit log), and revoking a device or turning a category off stops
the next call immediately.
