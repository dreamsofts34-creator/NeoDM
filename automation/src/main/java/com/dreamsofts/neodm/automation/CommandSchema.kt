package com.dreamsofts.neodm.automation

import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.DownloadValidation
import com.dreamsofts.neodm.data.SourceType
import com.dreamsofts.neodm.engine.EnqueueRequest
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlinx.serialization.serializer

/**
 * Phase 7.1 (FR-702/FR-706/FR-707, contracts §6.2, SC-7.1): the 7 MCP
 * tools' arguments.
 *
 * Field names match Mister's 7 tools for interop (docs/architecture.md
 * §"MCP ke 7 baseline tools" — add takes URL, start-now/queue, folder,
 * file name, category, checksum, Referer, User-Agent, Cookie; list
 * takes id/status/substring/category/queue filters; remove keeps files
 * unless told otherwise). One deliberate exclusion: **no `cookie`
 * arg** — a raw cookie value may never be stored on a row (G-15);
 * cookies arrive only as an opaque `cookieRef` via the browser
 * handoff (Phase 4.2). A `cookie` key is rejected as unknown.
 *
 * The JSON Schema for each tool is **generated from its arg DTO's
 * serial descriptor** — a schema change without a code change is
 * impossible by construction, and a test pins the generated shape.
 * Validation runs before any engine call: the registry calls
 * [CommandSchema.validate] first, then the gate, then the command.
 */
enum class McpTool(val toolName: String) {
    LIST_DOWNLOADS("list_downloads"),
    ADD_DOWNLOAD("add_download"),
    PAUSE_DOWNLOADS("pause_downloads"),
    RESUME_DOWNLOADS("resume_downloads"),
    REMOVE_DOWNLOADS("remove_downloads"),
    START_QUEUE("start_queue"),
    STOP_QUEUE("stop_queue");

    companion object {
        fun fromName(name: String): McpTool? = entries.firstOrNull { it.toolName == name }
    }
}

/** `list_downloads` args — all filters optional; no filter lists everything. */
@Serializable
data class ListDownloadsArgs(
    val id: Long? = null,
    val status: String? = null,
    val query: String? = null,
    val categoryId: Long? = null,
    val queueId: Long? = null,
)

/** `add_download` args — only `url` is required. */
@Serializable
data class AddDownloadArgs(
    val url: String,
    val startNow: Boolean = true,
    val queueId: Long? = null,
    val folder: String? = null,
    val fileName: String? = null,
    val categoryId: Long? = null,
    val checksum: String? = null,
    val referer: String? = null,
    val userAgent: String? = null,
)

/** `pause_downloads` args — one or more ids. */
@Serializable
data class PauseDownloadsArgs(val ids: List<Long>)

/** `resume_downloads` args — one or more ids. */
@Serializable
data class ResumeDownloadsArgs(val ids: List<Long>)

/** `remove_downloads` args — files stay unless `deleteFiles` is true. */
@Serializable
data class RemoveDownloadsArgs(
    val ids: List<Long>,
    val deleteFiles: Boolean = false,
)

/** `start_queue` args — null queue id means the Main queue. */
@Serializable
data class StartQueueArgs(val queueId: Long? = null)

/** `stop_queue` args — null queue id means the Main queue. */
@Serializable
data class StopQueueArgs(val queueId: Long? = null)

/** Thrown when tool arguments fail schema or semantic validation. */
class CommandValidationException(message: String) : IllegalArgumentException(message)

object CommandSchema {

    /** The exact "not supported yet" error (FR-706) — never a silent failure. */
    const val NOT_SUPPORTED = "support nahi"

    private val strictJson = Json { ignoreUnknownKeys = false }

    private val DESCRIPTIONS: Map<McpTool, Map<String, String>> = mapOf(
        McpTool.LIST_DOWNLOADS to mapOf(
            "id" to "A single download id",
            "status" to "Filter by status (e.g. RUNNING, PAUSED, COMPLETED)",
            "query" to "Substring match on file name or URL",
            "categoryId" to "Filter by category id",
            "queueId" to "Filter by queue id",
        ),
        McpTool.ADD_DOWNLOAD to mapOf(
            "url" to "File URL to download (http/https/ftp/ftps)",
            "startNow" to "true starts now, false adds paused for later",
            "queueId" to "Queue id (null means the Main queue)",
            "folder" to "Destination folder (null means the category default)",
            "fileName" to "File name override",
            "categoryId" to "Category id",
            "checksum" to "Expected hash: 32/40/64-char lowercase hex (MD5/SHA-1/SHA-256)",
            "referer" to "Referer header value",
            "userAgent" to "User-Agent header value",
        ),
        McpTool.PAUSE_DOWNLOADS to mapOf("ids" to "Download ids to pause"),
        McpTool.RESUME_DOWNLOADS to mapOf("ids" to "Download ids to resume"),
        McpTool.REMOVE_DOWNLOADS to mapOf(
            "ids" to "Download ids to remove",
            "deleteFiles" to "true deletes the published file too (default false: files stay)",
        ),
        McpTool.START_QUEUE to mapOf("queueId" to "Queue id (null means the Main queue)"),
        McpTool.STOP_QUEUE to mapOf("queueId" to "Queue id (null means the Main queue)"),
    )

    private fun descriptorFor(tool: McpTool): SerialDescriptor = when (tool) {
        McpTool.LIST_DOWNLOADS -> serializer<ListDownloadsArgs>().descriptor
        McpTool.ADD_DOWNLOAD -> serializer<AddDownloadArgs>().descriptor
        McpTool.PAUSE_DOWNLOADS -> serializer<PauseDownloadsArgs>().descriptor
        McpTool.RESUME_DOWNLOADS -> serializer<ResumeDownloadsArgs>().descriptor
        McpTool.REMOVE_DOWNLOADS -> serializer<RemoveDownloadsArgs>().descriptor
        McpTool.START_QUEUE -> serializer<StartQueueArgs>().descriptor
        McpTool.STOP_QUEUE -> serializer<StopQueueArgs>().descriptor
    }

    /**
     * The tool's JSON Schema, generated from its arg DTO's serial
     * descriptor: `type: object`, one property per DTO field, `required`
     * = the fields without a default, `additionalProperties: false`.
     */
    fun schemaFor(tool: McpTool): JsonObject {
        val descriptor = descriptorFor(tool)
        return buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                for (i in 0 until descriptor.elementsCount) {
                    val name = descriptor.getElementName(i)
                    val element = descriptor.getElementDescriptor(i)
                    putJsonObject(name) {
                        put("type", jsonTypeOf(element))
                        if (element.kind == StructureKind.LIST) {
                            putJsonObject("items") {
                                put("type", jsonTypeOf(element.getElementDescriptor(0)))
                            }
                        }
                        DESCRIPTIONS[tool]?.get(name)?.let { put("description", it) }
                    }
                }
            }
            putJsonArray("required") {
                for (i in 0 until descriptor.elementsCount) {
                    if (!descriptor.isElementOptional(i)) add(descriptor.getElementName(i))
                }
            }
            put("additionalProperties", false)
        }
    }

    private fun jsonTypeOf(descriptor: SerialDescriptor): String =
        when (descriptor.kind) {
            PrimitiveKind.STRING -> "string"
            PrimitiveKind.LONG,
            PrimitiveKind.INT,
            PrimitiveKind.SHORT,
            PrimitiveKind.BYTE -> "integer"
            PrimitiveKind.BOOLEAN -> "boolean"
            PrimitiveKind.DOUBLE,
            PrimitiveKind.FLOAT -> "number"
            StructureKind.LIST -> "array"
            else -> "string"
        }

    /**
     * Validates raw tool arguments before any engine call: decodes
     * them against the DTO (unknown keys, missing required fields and
     * wrong JSON types are all rejected — that is the
     * `additionalProperties: false` enforcement), then runs the
     * semantic checks. Throws [CommandValidationException].
     */
    fun validate(tool: McpTool, args: JsonObject) {
        when (tool) {
            McpTool.LIST_DOWNLOADS -> validateList(decode(serializer<ListDownloadsArgs>(), args))
            McpTool.ADD_DOWNLOAD -> validateAdd(decode(serializer<AddDownloadArgs>(), args))
            McpTool.PAUSE_DOWNLOADS -> validateIds(decode(serializer<PauseDownloadsArgs>(), args).ids)
            McpTool.RESUME_DOWNLOADS -> validateIds(decode(serializer<ResumeDownloadsArgs>(), args).ids)
            McpTool.REMOVE_DOWNLOADS -> validateIds(decode(serializer<RemoveDownloadsArgs>(), args).ids)
            McpTool.START_QUEUE -> Unit
            McpTool.STOP_QUEUE -> Unit
        }
    }

    private fun <T> decode(serializer: KSerializer<T>, args: JsonObject): T =
        try {
            strictJson.decodeFromJsonElement(serializer, args)
        } catch (e: Exception) {
            throw CommandValidationException(e.message ?: "invalid arguments")
        }

    private fun validateList(args: ListDownloadsArgs) {
        args.status?.let { status ->
            if (DownloadStatus.entries.none { it.name == status }) {
                throw CommandValidationException("unknown status '$status'")
            }
        }
    }

    private fun validateAdd(args: AddDownloadArgs) {
        val url = args.url.trim()
        // Magnet / .torrent before Phase 9 (FR-706): the clear
        // "support nahi" error, checked before the generic URL rule
        // (which would otherwise report a mere "unsupported scheme").
        if (url.lowercase().startsWith("magnet:") || isTorrentUrl(url)) {
            throw CommandValidationException(NOT_SUPPORTED)
        }
        DownloadValidation.isValidUrl(url)?.let {
            throw CommandValidationException(it)
        }
        args.checksum?.let {
            if (!DownloadValidation.isValidExpectedHash(it)) {
                throw CommandValidationException(
                    "checksum must be 32/40/64-char lowercase hex (MD5/SHA-1/SHA-256)",
                )
            }
        }
        args.fileName?.let {
            if (it.isEmpty() || '/' in it || '\\' in it) {
                throw CommandValidationException(
                    "fileName must not be empty and must not contain path separators",
                )
            }
        }
    }

    private fun isTorrentUrl(url: String): Boolean {
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        return path.endsWith(".torrent")
    }

    private fun validateIds(ids: List<Long>) {
        if (ids.isEmpty()) throw CommandValidationException("ids must not be empty")
    }

    /**
     * Maps validated `add_download` args to the engine request.
     * Validates again first, so a caller that skips [validate] still
     * cannot enqueue a magnet link or a bad checksum. The row's
     * `sourceType` is MCP (contracts §11.2).
     */
    fun toEnqueueRequest(args: AddDownloadArgs): EnqueueRequest {
        validateAdd(args)
        return EnqueueRequest(
            url = args.url.trim(),
            fileNameOverride = args.fileName,
            expectedHash = args.checksum,
            startNow = args.startNow,
            queueId = args.queueId,
            categoryId = args.categoryId,
            destination = args.folder,
            referrer = args.referer,
            userAgent = args.userAgent,
            sourceType = SourceType.MCP,
        )
    }
}
