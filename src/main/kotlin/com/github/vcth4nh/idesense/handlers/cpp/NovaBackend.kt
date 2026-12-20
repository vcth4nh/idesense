package com.github.vcth4nh.idesense.handlers.cpp

import com.github.vcth4nh.idesense.exceptions.InternalErrorException
import com.github.vcth4nh.idesense.exceptions.ToolAnalysisException
import com.github.vcth4nh.idesense.tools.AbstractMcpTool
import com.github.vcth4nh.idesense.tools.navigation.DataFlowTool
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.jetbrains.rd.framework.FrameworkMarshallers
import com.jetbrains.rd.framework.ISerializers
import com.jetbrains.rd.framework.base.ISerializersOwner
import com.jetbrains.rd.framework.base.RdExtBase
import com.jetbrains.rd.framework.impl.RdCall
import com.jetbrains.rd.util.reactive.RdFault
import com.jetbrains.rider.projectView.solution
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/** Bound to the project's own Nova solution. RD cancels the backend call when the coroutine ends. */
internal object NovaBackend {
    /**
     * The longest time of one request: the wait for the C/C++ symbols and the backend call together.
     * It is the time limit of the data-flow walk, below the 60 second request limit that Claude Code
     * has by default, so that the answer reaches the caller.
     */
    const val REQUEST_TIME_BUDGET_MS = DataFlowTool.WALK_TIME_BUDGET_MS

    suspend fun request(project: Project, operation: String, file: VirtualFile, offset: Int, options: JsonObject? = null): JsonObject {
        val request = readAction {
            val document = FileDocumentManager.getInstance().getDocument(file)
                ?: throw ToolAnalysisException("Could not read the text of ${file.name}.")
            if (offset !in 0..document.textLength) throw ToolAnalysisException("The source position has changed.")
            val line = document.getLineNumber(offset)
            buildJsonObject {
                put("operation", operation)
                if (options != null) put("options", options)
                put("path", file.path)
                put("line", line)
                put("column", offset - document.getLineStartOffset(line))
            }
        }
        val response = try {
            withTimeoutOrNull(REQUEST_TIME_BUDGET_MS) {
                // After the end of dumb mode, CLion still loads the C/C++ symbols. A usage search by
                // position before the end of this load gave a part of the usages as a normal result.
                AbstractMcpTool.waitForSearchEngine(project)
                withContext(Dispatchers.EDT) {
                    project.solution.getOrCreateExtension("IdeSenseNovaV1", ::Endpoint)
                        .query.startSuspending(request.toString())
                }
            }
        } catch (fault: RdFault) {
            logger<NovaBackend>().warn("CLion failed to process $operation for ${file.path}", fault)
            throw InternalErrorException("C/C++ analysis failed for ${file.name}. ${fault.reasonMessage}")
        } ?: throw ToolAnalysisException("C/C++ analysis did not respond in time for ${file.name}.")
        val result = Json.parseToJsonElement(response).jsonObject
        result["error"]?.jsonPrimitive?.contentOrNull?.let { throw ToolAnalysisException(it) }
        return result
    }

    private class Endpoint : RdExtBase() {
        val query = RdCall(FrameworkMarshallers.String, FrameworkMarshallers.String).apply { async = true }

        init {
            bindableChildren.add("query" to query)
        }

        override val serializersOwner: ISerializersOwner get() = Companion

        private companion object : ISerializersOwner {
            override fun registerSerializersCore(serializers: ISerializers) = Unit
        }
    }
}
