package com.github.vcth4nh.idesense.handlers.cpp

import com.github.vcth4nh.idesense.exceptions.ToolAnalysisException
import com.github.vcth4nh.idesense.handlers.DefinitionProvider
import com.github.vcth4nh.idesense.tools.models.DefinitionResult
import com.github.vcth4nh.idesense.util.LinePreview
import com.github.vcth4nh.idesense.util.ProjectUtils
import com.intellij.openapi.application.readAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

internal class NovaDefinitionProvider : DefinitionProvider {
    override suspend fun find(project: Project, file: VirtualFile, offset: Int): List<DefinitionResult> {
        val data = NovaBackend.request(project, "definition", file, offset)
        return readAction {
            (data["targets"] as JsonArray).map { target ->
                definition(project, target.jsonObject)
                    ?: throw ToolAnalysisException("The C/C++ declaration changed while resolving its location.")
            }
        }
    }

    companion object {
        fun definition(project: Project, data: JsonObject): DefinitionResult? {
            val path = data["file"]?.jsonPrimitive?.contentOrNull ?: return null
            val file = LocalFileSystem.getInstance().findFileByPath(FileUtil.toSystemIndependentName(path)) ?: return null
            val doc = FileDocumentManager.getInstance().getDocument(file) ?: return null
            val line = data["line"]?.jsonPrimitive?.intOrNull ?: return null
            val column = data["column"]?.jsonPrimitive?.intOrNull ?: return null
            if (line !in 1..doc.lineCount || column < 1 ||
                column - 1 > doc.getLineEndOffset(line - 1) - doc.getLineStartOffset(line - 1)) return null
            return DefinitionResult(
                file = ProjectUtils.getToolFilePath(project, file),
                line = line,
                column = column,
                name = data["name"]?.jsonPrimitive?.contentOrNull ?: return null,
                kind = data["kind"]?.jsonPrimitive?.contentOrNull ?: return null,
                preview = LinePreview.ofLine(doc, line - 1, column - 1),
                qualifiedName = data["qualifiedName"]?.jsonPrimitive?.contentOrNull,
            )
        }
    }
}
