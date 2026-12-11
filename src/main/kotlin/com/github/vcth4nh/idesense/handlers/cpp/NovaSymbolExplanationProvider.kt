package com.github.vcth4nh.idesense.handlers.cpp

import com.github.vcth4nh.idesense.exceptions.ToolAnalysisException
import com.github.vcth4nh.idesense.handlers.BuiltInSearchScope
import com.github.vcth4nh.idesense.handlers.SymbolExplanation
import com.github.vcth4nh.idesense.handlers.SymbolExplanationProvider
import com.github.vcth4nh.idesense.tools.SemanticPosition
import com.github.vcth4nh.idesense.tools.intelligence.ExplainSymbolTool
import com.github.vcth4nh.idesense.tools.models.ExplainSymbolResult
import com.github.vcth4nh.idesense.tools.models.ImplementationLocation
import com.github.vcth4nh.idesense.tools.models.SuperMethodInfo
import com.github.vcth4nh.idesense.tools.models.SymbolMatch
import com.github.vcth4nh.idesense.util.HtmlToText
import com.intellij.openapi.application.readAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.psi.util.PsiModificationTracker
import com.intellij.psi.search.GlobalSearchScope
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

internal class NovaSymbolExplanationProvider : SymbolExplanationProvider {
    @Serializable
    private data class Details(
        val symbol: JsonObject,
        val signature: String?,
        val documentation: String?,
        val supers: List<JsonObject>?,
        val implementations: List<JsonObject>?,
        val usages: JsonObject?,
        val warnings: List<String>,
        val startLine: Int?,
        val endLine: Int?,
    )

    override suspend fun explain(project: Project, position: SemanticPosition): SymbolExplanation? {
        val stamp = PsiModificationTracker.getInstance(project).modificationCount
        val raw = NovaBackend.request(project, "explain", position.file, position.offset)
        raw["candidates"]?.let { candidates ->
            return readAction {
                val matches = candidates.jsonArray.map {
                    val target = NovaDefinitionProvider.definition(project, it.jsonObject)
                        ?: throw ToolAnalysisException("The C/C++ declaration changed while resolving its location.")
                    SymbolMatch(target.name, target.qualifiedName, target.kind, target.file, target.line, target.column)
                }
                SymbolExplanation(ExplainSymbolResult(candidates = matches, message = "Multiple declaration targets at this position."))
            }
        }
        val details = Json.decodeFromJsonElement<Details>(raw)
        val warnings = details.warnings.toMutableList()
        val search = try {
            details.usages?.let {
                NovaPositionUsages.complete(project, position, BuiltInSearchScope.PROJECT_FILES, it, ExplainSymbolTool.MAX_USAGE_COUNT, stamp)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            warnings += "Usages facet failed: ${e.message}"
            null
        }
        return readAction {
            val definition = NovaDefinitionProvider.definition(project, details.symbol) ?: return@readAction null
            val declarationFile = localFile(details.symbol) ?: return@readAction null
            val doc = details.documentation?.let(HtmlToText::convert)?.takeIf { it.isNotBlank() }
            val supers = details.supers?.map { item ->
                val target = NovaDefinitionProvider.definition(project, item)
                SuperMethodInfo(
                    name = item.getValue("name").jsonPrimitive.content,
                    qualifiedName = item["qualifiedName"]?.jsonPrimitive?.contentOrNull,
                    kind = item.getValue("kind").jsonPrimitive.content,
                    file = target?.file,
                    line = target?.line,
                    column = target?.column,
                )
            }
            val projectScope = GlobalSearchScope.projectScope(project)
            val implementations = details.implementations?.mapNotNull { item ->
                val file = localFile(item)
                if (file == null || !projectScope.contains(file)) return@mapNotNull null
                val target = NovaDefinitionProvider.definition(project, item) ?: return@mapNotNull null
                ImplementationLocation(target.name, target.file, target.line, target.column, target.kind, target.qualifiedName)
            }?.distinctBy { Triple(it.file, it.line, it.column) }?.sortedWith(compareBy({ it.file }, { it.line }, { it.column }))
            val usages = search?.usages
            SymbolExplanation(
                result = ExplainSymbolResult(
                    symbol = definition,
                    signature = details.signature?.takeIf { it.isNotBlank() },
                    documentation = doc?.take(ExplainSymbolTool.MAX_DOC_LENGTH),
                    documentationTruncated = true.takeIf { doc != null && doc.length > ExplainSymbolTool.MAX_DOC_LENGTH },
                    supers = supers,
                    implementations = implementations?.take(ExplainSymbolTool.MAX_IMPLEMENTATIONS),
                    implementationsTruncated = implementations?.let { it.size > ExplainSymbolTool.MAX_IMPLEMENTATIONS },
                    usageCount = usages?.size,
                    usagesTruncated = usages?.let { it.size >= ExplainSymbolTool.MAX_USAGE_COUNT },
                    topUsages = usages?.let { ExplainSymbolTool.preferSureUsages(it, ExplainSymbolTool.MAX_TOP_USAGES) },
                    notes = search?.notes?.ifEmpty { null },
                ),
                warnings = warnings,
                declarationFile = declarationFile,
                declarationStartLine = details.startLine,
                declarationEndLine = details.endLine,
            )
        }
    }

    private fun localFile(symbol: JsonObject) = LocalFileSystem.getInstance().findFileByPath(
        FileUtil.toSystemIndependentName(symbol.getValue("file").jsonPrimitive.content)
    )
}
