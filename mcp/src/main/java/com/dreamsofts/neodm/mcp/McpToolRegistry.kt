package com.dreamsofts.neodm.mcp

import com.dreamsofts.neodm.automation.AddDownloadArgs
import com.dreamsofts.neodm.automation.AutomationGate
import com.dreamsofts.neodm.automation.CommandSchema
import com.dreamsofts.neodm.automation.CommandValidationException
import com.dreamsofts.neodm.automation.DownloadCommands
import com.dreamsofts.neodm.automation.ListDownloadsArgs
import com.dreamsofts.neodm.automation.McpTool
import com.dreamsofts.neodm.automation.PauseDownloadsArgs
import com.dreamsofts.neodm.automation.RemoveDownloadsArgs
import com.dreamsofts.neodm.automation.ResumeDownloadsArgs
import com.dreamsofts.neodm.automation.StartQueueArgs
import com.dreamsofts.neodm.automation.StopQueueArgs
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * Phase 7.3 (T058, FR-723, contracts §8.3): the tool registry.
 *
 * The single place where a tool name becomes a command call. Every
 * call runs the same pipeline, in this order:
 *
 * 1. [CommandSchema.validate] — schema + semantic validation, before
 *    any engine call (magnet/`.torrent` → "support nahi").
 * 2. [PermissionGate.require] — the caller's category toggle
 *    (Lane 7B implements the gate; until then the module binds a
 *    deny-all placeholder).
 * 3. The [DownloadCommands] call — the registry NEVER calls the
 *    engine directly. The commands it receives are the
 *    [AutomationGate]-wrapped instance, so a call with the master
 *    switch OFF is refused even if the registry is reached.
 * 4. [AuditLogger.log] — every outcome (allowed / denied / failed)
 *    is recorded; a logging failure never breaks the call.
 *
 * Remote capabilities are exactly the 7 tools + total speed + free
 * disk (contracts §7.6): the `list_downloads` result carries
 * `totalSpeedBps` (sum of live per-download rates) and
 * `freeDiskBytes`, and no tool exposes settings or file paths.
 */
class ToolCallException(message: String) : Exception(message)

data class RegisteredTool(
    val tool: McpTool,
    val description: String,
    val schema: JsonObject,
)

/**
 * Phase 7.6 (T084): one extra (non-baseline) tool — the browser tools
 * live outside the 7-entry [McpTool] enum (that enum is the `:automation`
 * command surface; the browser tools drive `:feature-browser` instead).
 * The registry serves them through the same validate → permission →
 * audit pipeline via [ExtraToolSet].
 */
data class ExtraRegisteredTool(
    val toolName: String,
    val description: String,
    val schema: JsonObject,
)

/** An extra tool set served by the registry (browser tools, 7.6). */
interface ExtraToolSet {
    /** The extra tools, in registration order. */
    fun tools(): List<ExtraRegisteredTool>

    /** The permission category for [toolName], or null when unknown. */
    fun categoryFor(toolName: String): McpPermissionCategory?

    /**
     * Executes the tool (arg validation included — throws
     * [ToolCallException] on bad args). The registry wraps this with
     * the permission check + audit; this method never touches either.
     */
    suspend fun execute(toolName: String, args: JsonObject, callerId: String): JsonObject
}

class McpToolRegistry(
    private val commands: DownloadCommands,
    private val permissionGate: PermissionGate,
    private val audit: AuditLogger,
    private val freeDiskBytes: () -> Long,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    /**
     * Beta (Settings lane): when the user's "Ask before remove"
     * setting is ON, a remove tool call must refuse — removal needs
     * confirmation in the app, which an MCP caller cannot give.
     * Read live per call (the setting can change between calls).
     * Defaults to false so callers without a settings source
     * (tests) keep the old behaviour.
     */
    private val askBeforeRemove: suspend () -> Boolean = { false },
    /** Extra tools (7.6 browser tools); null until they land. */
    private val extraTools: ExtraToolSet? = null,
) {

    private val descriptions: Map<McpTool, String> = mapOf(
        McpTool.LIST_DOWNLOADS to
            "List downloads with optional filters, plus the total transfer speed and free disk space.",
        McpTool.ADD_DOWNLOAD to
            "Add a download from a file URL (http, https, ftp, ftps).",
        McpTool.PAUSE_DOWNLOADS to "Pause one or more downloads by id.",
        McpTool.RESUME_DOWNLOADS to "Resume one or more paused downloads by id.",
        McpTool.REMOVE_DOWNLOADS to
            "Remove one or more downloads by id. Files are kept unless deleteFiles is true.",
        McpTool.START_QUEUE to
            "Start a queue: promote its queued downloads up to the queue cap.",
        McpTool.STOP_QUEUE to
            "Stop a queue: pause its active downloads.",
    )

    /** The 7 baseline tools, in registry order. */
    fun registeredTools(): List<RegisteredTool> =
        McpTool.entries.map { tool ->
            RegisteredTool(
                tool = tool,
                description = descriptions.getValue(tool),
                schema = CommandSchema.schemaFor(tool),
            )
        }

    /** The extra tools (7.6 browser tools); empty until they land. */
    fun registeredExtraTools(): List<ExtraRegisteredTool> =
        extraTools?.tools() ?: emptyList()

    /**
     * Name-based dispatch — the single entry point for every transport
     * (LAN + relay). Baseline names run the [call] pipeline; extra
     * names run the same pipeline (permission + audit) around the
     * extra set's [ExtraToolSet.execute]. Unknown names fail — the
     * server never serves a tool the registry does not know.
     */
    suspend fun callByName(toolName: String, args: JsonObject, callerId: String): JsonObject {
        val tool = McpTool.fromName(toolName)
        if (tool != null) return call(tool, args, callerId)
        val extras = extraTools ?: throw ToolCallException("unknown tool: $toolName")
        val category = extras.categoryFor(toolName)
            ?: throw ToolCallException("unknown tool: $toolName")
        try {
            permissionGate.require(category)
        } catch (e: PermissionDeniedException) {
            auditSafe(toolName, callerId, AuditOutcome.DENIED, e.message)
            throw ToolCallException(e.message ?: "permission denied")
        }
        return try {
            val result = extras.execute(toolName, args, callerId)
            auditSafe(toolName, callerId, AuditOutcome.ALLOWED, null)
            result
        } catch (e: Exception) {
            auditSafe(toolName, callerId, AuditOutcome.FAILED, e.message)
            throw ToolCallException(e.message ?: "tool call failed")
        }
    }

    /**
     * Runs one tool call through the validate → permission → command
     * → audit pipeline. Returns the result object (JSON). Throws
     * [ToolCallException] on validation failure, permission denial,
     * or a command failure — the server maps it to an MCP error
     * result; the failure is audit-logged either way.
     */
    suspend fun call(tool: McpTool, args: JsonObject, callerId: String): JsonObject {
        val category = when (tool) {
            McpTool.LIST_DOWNLOADS,
            McpTool.ADD_DOWNLOAD,
            McpTool.PAUSE_DOWNLOADS,
            McpTool.RESUME_DOWNLOADS,
            McpTool.REMOVE_DOWNLOADS -> McpPermissionCategory.DOWNLOADS
            McpTool.START_QUEUE,
            McpTool.STOP_QUEUE -> McpPermissionCategory.QUEUE
        }
        try {
            CommandSchema.validate(tool, args)
        } catch (e: CommandValidationException) {
            auditSafe(tool.toolName, callerId, AuditOutcome.FAILED, e.message)
            throw ToolCallException(e.message ?: "invalid arguments")
        }
        try {
            permissionGate.require(category)
        } catch (e: PermissionDeniedException) {
            auditSafe(tool.toolName, callerId, AuditOutcome.DENIED, e.message)
            throw ToolCallException(e.message ?: "permission denied")
        }
        return try {
            val result = execute(tool, args)
            auditSafe(tool.toolName, callerId, AuditOutcome.ALLOWED, null)
            result
        } catch (e: Exception) {
            auditSafe(tool.toolName, callerId, AuditOutcome.FAILED, e.message)
            throw ToolCallException(e.message ?: "tool call failed")
        }
    }

    private fun auditSafe(toolName: String, callerId: String, outcome: AuditOutcome, error: String?) {
        // Logging must never break the call (spec §7.8) — the seam
        // promises not to throw, and this is the second line of defence.
        runCatching {
            audit.log(AuditEntry(toolName, callerId, outcome, error, clockMs()))
        }
    }

    private suspend fun execute(tool: McpTool, args: JsonObject): JsonObject =
        when (tool) {
            McpTool.LIST_DOWNLOADS -> list(Json.decodeFromJsonElement(ListDownloadsArgs.serializer(), args))
            McpTool.ADD_DOWNLOAD -> add(Json.decodeFromJsonElement(AddDownloadArgs.serializer(), args))
            McpTool.PAUSE_DOWNLOADS -> idsResult(
                "paused",
                Json.decodeFromJsonElement(PauseDownloadsArgs.serializer(), args).ids,
            ) { commands.pause(it) }
            McpTool.RESUME_DOWNLOADS -> idsResult(
                "resumed",
                Json.decodeFromJsonElement(ResumeDownloadsArgs.serializer(), args).ids,
            ) { commands.resume(it) }
            McpTool.REMOVE_DOWNLOADS -> {
                // Beta (Settings lane): ask-before-remove ON means the
                // user must confirm in the app — an MCP caller cannot.
                if (askBeforeRemove()) {
                    throw ToolCallException("Removal needs confirmation in the app")
                }
                val remove = Json.decodeFromJsonElement(RemoveDownloadsArgs.serializer(), args)
                idsResult("removed", remove.ids) { commands.remove(it, remove.deleteFiles) }
            }
            McpTool.START_QUEUE -> {
                val queueId = Json.decodeFromJsonElement(StartQueueArgs.serializer(), args).queueId
                commands.startQueue(queueId)
                buildJsonObject { put("queueId", queueId?.let { JsonPrimitive(it) } ?: JsonNull) }
            }
            McpTool.STOP_QUEUE -> {
                val queueId = Json.decodeFromJsonElement(StopQueueArgs.serializer(), args).queueId
                commands.stopQueue(queueId)
                buildJsonObject { put("queueId", queueId?.let { JsonPrimitive(it) } ?: JsonNull) }
            }
        }

    private suspend fun list(args: ListDownloadsArgs): JsonObject {
        val summaries = commands.list().first()
        // Locals, not `args.*` in the predicate: `args.query` is a
        // public property from another module, so Kotlin cannot smart
        // cast it after the null check.
        val id = args.id
        val status = args.status
        val query = args.query
        val categoryId = args.categoryId
        val queueId = args.queueId
        val filtered = summaries.filter { summary ->
            (id == null || summary.id == id) &&
                (status == null || summary.status.name == status) &&
                (query == null || summary.fileName.contains(query, ignoreCase = true)) &&
                (categoryId == null || summary.categoryId == categoryId) &&
                (queueId == null || summary.queueId == queueId)
        }
        return buildJsonObject {
            putJsonArray("downloads") {
                for (summary in filtered) {
                    add(buildJsonObject {
                        put("id", summary.id)
                        put("fileName", summary.fileName)
                        put("status", summary.status.name)
                        put("downloadedBytes", summary.downloadedBytes)
                        put("totalBytes", summary.totalBytes?.let { JsonPrimitive(it) } ?: JsonNull)
                        put("bytesPerSecond", summary.bytesPerSecond)
                        put("categoryId", summary.categoryId?.let { JsonPrimitive(it) } ?: JsonNull)
                        put("queueId", summary.queueId?.let { JsonPrimitive(it) } ?: JsonNull)
                    })
                }
            }
            // Total speed is engine-wide (sum of live per-download
            // rates), not the filtered subset's — a filter never hides
            // the aggregate rate.
            put("totalSpeedBps", summaries.sumOf { it.bytesPerSecond })
            put("freeDiskBytes", freeDiskBytes())
        }
    }

    private suspend fun add(args: AddDownloadArgs): JsonObject {
        val id = commands.add(CommandSchema.toEnqueueRequest(args))
        return buildJsonObject { put("id", id) }
    }

    private suspend fun idsResult(
        key: String,
        ids: List<Long>,
        action: suspend (Long) -> Unit,
    ): JsonObject {
        for (id in ids) action(id)
        return buildJsonObject {
            putJsonArray(key) {
                for (id in ids) add(id)
            }
        }
    }
}
