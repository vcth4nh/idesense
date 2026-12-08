package com.github.vcth4nh.idesense.server

import com.github.vcth4nh.idesense.constants.ErrorMessages
import com.github.vcth4nh.idesense.exceptions.IndexNotReadyException
import com.github.vcth4nh.idesense.exceptions.McpException
import com.github.vcth4nh.idesense.tools.schema.Violation
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * Builds canonical MCP error bodies as [JsonObject]s. Pure — callers render them to a
 * [ToolCallResult] via [StructuredToolResult.fromElement]. Canonical shape:
 * `{ "error": "<snake_case_code>", "message": "<human-readable>", ...context }`.
 */
object McpErrors {

    /** Flat `{error, message}` body — the base shape for non-validation errors. */
    fun generic(code: String, message: String): JsonObject = buildJsonObject {
        put("error", code)
        put("message", message)
    }

    /** Maps a thrown [McpException] to its stable snake_case code + message. */
    fun fromException(e: McpException): JsonObject =
        generic(e.errorType, e.message ?: ErrorMessages.UNKNOWN_ERROR)

    /**
     * Structured body for an unsupported `scope` (or other enum-like) argument. A first-class
     * McpErrors code so the five search + two hierarchy tools stop hand-building their own shape.
     */
    fun invalidScope(parameter: String, provided: String, supportedValues: List<String>): JsonObject = buildJsonObject {
        put("error", "invalid_scope")
        put("message", "Unsupported $parameter '$provided'. Supported values: ${supportedValues.joinToString(", ")}.")
        put("parameter", parameter)
        put("provided", provided)
        putJsonArray("supportedValues") { supportedValues.forEach { add(it) } }
    }

    /**
     * Body for a `scope` that can match no file because the project lacks the source roots it
     * needs. An empty result would read as "no matches", so the tool reports the scope instead.
     */
    fun scopeMatchesNoFiles(scope: String, reason: String): JsonObject = buildJsonObject {
        put("error", "scope_matches_no_files")
        put(
            "message",
            "Scope '$scope' matches no files: $reason. An empty result would not mean that no matches " +
                "exist. Omit 'scope' to search all project files."
        )
        put("provided", scope)
    }

    /**
     * True when [t] (or a cause) is the platform's stub-index consistency failure ("PSI and index
     * do not match", `StubTreeLoader`). Before it throws, the platform calls `rebuildStub()` on that
     * file (`FileTrees`, idea/262.8665.337), so the call can succeed later. A wrapper can put the
     * class name first in its message, so the check looks for the text anywhere.
     */
    fun isIndexMismatch(t: Throwable): Boolean =
        generateSequence(t) { it.cause }.take(10).any { it.message?.contains(INDEX_MISMATCH_TEXT) == true }

    /** Retryable body for [isIndexMismatch], instead of the raw platform message. */
    fun indexOutOfSync(): JsonObject = generic(
        "index_out_of_sync",
        "The IDE's index does not match the file content. This is temporary: the IDE rebuilds the index of " +
            "that file. Wait a few seconds, check ide_index_status (wait while isDumbMode is true), then retry."
    )

    /**
     * True when [t] or a cause is the `IndexNotReadyException` of the platform, which code of the
     * IDE throws when it needs an index during indexing (#399). It is not the exception class of
     * the plugin of the same name, which is an [McpException].
     */
    fun isPlatformIndexNotReady(t: Throwable): Boolean =
        generateSequence(t) { it.cause }.take(10).any { it is com.intellij.openapi.project.IndexNotReadyException }

    /** Body for [isPlatformIndexNotReady]: the same body as the [IndexNotReadyException] of the plugin. */
    fun platformIndexNotReady(): JsonObject =
        fromException(IndexNotReadyException(ErrorMessages.INDEX_NOT_READY))

    private const val INDEX_MISMATCH_TEXT = "PSI and index do not match"

    /**
     * The [TimeoutCancellationException] in [t] or in a cause, else null. A `withTimeout` of a
     * service of the IDE throws it inside a call: `CommandQueue.awaitAnswerCancellable` of the
     * JavaScript plugin when the TypeScript service does not answer in 20 s (#333). The plugin has
     * no time limit of its own for a call.
     */
    fun serviceTimeoutIn(t: Throwable): TimeoutCancellationException? =
        generateSequence(t) { it.cause }.take(10).filterIsInstance<TimeoutCancellationException>().firstOrNull()

    /** Retryable body for [serviceTimeoutIn]: the limit of the IDE ends by itself. */
    fun serviceTimeout(timeout: TimeoutCancellationException): JsonObject = generic(
        "ide_service_timeout",
        "A service of the IDE did not answer in its time limit (${timeout.message}). The limit belongs " +
            "to the IDE, not to this request. Try again later."
    )

    /** Aggregate body for argument-validation failures; the agent fixes everything in one retry. */
    fun invalidArguments(toolName: String, violations: List<Violation>): JsonObject = buildJsonObject {
        put("error", "invalid_arguments")
        put("message", "Invalid arguments for $toolName.")
        putJsonArray("violations") { violations.forEach { add(renderViolation(it)) } }
    }

    private fun renderViolation(v: Violation): JsonObject = buildJsonObject {
        put("parameter", v.parameter)
        when (v) {
            is Violation.MissingRequired -> put("problem", "missing_required")
            is Violation.UnknownParameter -> {
                put("problem", "unknown_parameter")
                putJsonArray("allowedParameters") { v.allowedParameters.forEach { add(it) } }
            }
            is Violation.InvalidType -> {
                put("problem", "invalid_type")
                put("expected", v.expected)
                put("provided", v.provided)
            }
            is Violation.InvalidEnum -> {
                put("problem", "invalid_enum")
                put("provided", v.provided)
                putJsonArray("supportedValues") { v.supportedValues.forEach { add(it) } }
            }
        }
    }
}
