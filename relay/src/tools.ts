/**
 * NeoDM relay — the tool surface the relay exposes to MCP clients.
 *
 * These 11 tools MUST match the phone's registry exactly (the 7
 * baseline schemas are generated on the phone by `CommandSchema` from
 * the arg DTOs; the 4 browser schemas mirror `BrowserTools`). If a
 * schema drifts, the phone rejects the call with a validation error —
 * the combined gate's MCP Inspector run proves parity. Keep this file
 * in sync with `mcp/.../McpToolRegistry.kt` + `BrowserTools.kt` by
 * hand; there is no shared schema artifact between Kotlin and the
 * Worker (recorded drift risk, relay/README.md).
 */

export interface ToolDef {
  name: string;
  description: string;
  inputSchema: Record<string, unknown>;
}

const obj = (
  properties: Record<string, unknown>,
  required: string[],
): Record<string, unknown> => ({
  type: "object",
  properties,
  required,
  additionalProperties: false,
});

export const TOOLS: ToolDef[] = [
  {
    name: "list_downloads",
    description:
      "List downloads with optional filters, plus the total transfer speed and free disk space.",
    inputSchema: obj(
      {
        id: { type: "integer", description: "A single download id" },
        status: {
          type: "string",
          description: "Filter by status (e.g. RUNNING, PAUSED, COMPLETED)",
        },
        query: {
          type: "string",
          description: "Substring match on file name or URL",
        },
        categoryId: { type: "integer", description: "Filter by category id" },
        queueId: { type: "integer", description: "Filter by queue id" },
      },
      [],
    ),
  },
  {
    name: "add_download",
    description: "Add a download from a file URL (http, https, ftp, ftps).",
    inputSchema: obj(
      {
        url: { type: "string", description: "File URL to download (http/https/ftp/ftps)" },
        startNow: {
          type: "boolean",
          description: "true starts now, false adds paused for later",
        },
        queueId: { type: "integer", description: "Queue id (null means the Main queue)" },
        folder: {
          type: "string",
          description: "Destination folder (null means the category default)",
        },
        fileName: { type: "string", description: "File name override" },
        categoryId: { type: "integer", description: "Category id" },
        checksum: {
          type: "string",
          description:
            "Expected hash: 32/40/64-char lowercase hex (MD5/SHA-1/SHA-256)",
        },
        referer: { type: "string", description: "Referer header value" },
        userAgent: { type: "string", description: "User-Agent header value" },
      },
      ["url"],
    ),
  },
  {
    name: "pause_downloads",
    description: "Pause one or more downloads by id.",
    inputSchema: obj(
      {
        ids: {
          type: "array",
          items: { type: "integer" },
          description: "Download ids to pause",
        },
      },
      ["ids"],
    ),
  },
  {
    name: "resume_downloads",
    description: "Resume one or more paused downloads by id.",
    inputSchema: obj(
      {
        ids: {
          type: "array",
          items: { type: "integer" },
          description: "Download ids to resume",
        },
      },
      ["ids"],
    ),
  },
  {
    name: "remove_downloads",
    description:
      "Remove one or more downloads by id. Files are kept unless deleteFiles is true.",
    inputSchema: obj(
      {
        ids: {
          type: "array",
          items: { type: "integer" },
          description: "Download ids to remove",
        },
        deleteFiles: {
          type: "boolean",
          description:
            "true deletes the published file too (default false: files stay)",
        },
      },
      ["ids"],
    ),
  },
  {
    name: "start_queue",
    description: "Start a queue: promote its queued downloads up to the queue cap.",
    inputSchema: obj(
      {
        queueId: {
          type: "integer",
          description: "Queue id (null means the Main queue)",
        },
      },
      [],
    ),
  },
  {
    name: "stop_queue",
    description: "Stop a queue: pause its active downloads.",
    inputSchema: obj(
      {
        queueId: {
          type: "integer",
          description: "Queue id (null means the Main queue)",
        },
      },
      [],
    ),
  },
  {
    name: "browser_open",
    description: "Open a URL in the phone's in-app browser (lazy start, one implicit tab).",
    inputSchema: obj(
      {
        url: { type: "string", description: "URL to open" },
      },
      ["url"],
    ),
  },
  {
    name: "browser_navigate",
    description: "Navigate the in-app browser's implicit tab to a URL.",
    inputSchema: obj(
      {
        url: { type: "string", description: "URL to navigate to" },
      },
      ["url"],
    ),
  },
  {
    name: "browser_extract_links",
    description:
      "List the hyperlinks on the current page (href + text). Page-text reading, forms, and clicking are out of scope and refused.",
    inputSchema: obj({}, []),
  },
  {
    name: "browser_extract_media",
    description:
      "List the media the browser observed on the current page (direct files + playlists).",
    inputSchema: obj({}, []),
  },
];

/** Write tools (Plus/Pro read/fetch-only): everything except list + extract. */
export const WRITE_TOOLS = new Set([
  "add_download",
  "pause_downloads",
  "resume_downloads",
  "remove_downloads",
  "start_queue",
  "stop_queue",
  "browser_open",
  "browser_navigate",
]);
