package com.github.vcth4nh.idesense.handlers.cpp

import com.github.vcth4nh.idesense.constants.UsageMatch
import com.github.vcth4nh.idesense.exceptions.ToolAnalysisException
import com.github.vcth4nh.idesense.handlers.BuiltInSearchScope
import com.github.vcth4nh.idesense.handlers.BuiltInSearchScopeResolver
import com.github.vcth4nh.idesense.handlers.PositionUsages
import com.github.vcth4nh.idesense.handlers.PositionUsagesProvider
import com.github.vcth4nh.idesense.server.PaginationService
import com.github.vcth4nh.idesense.tools.SemanticPosition
import com.github.vcth4nh.idesense.tools.models.SymbolCandidatesResult
import com.github.vcth4nh.idesense.tools.models.SymbolMatch
import com.github.vcth4nh.idesense.tools.models.UsageLocation
import com.github.vcth4nh.idesense.tools.navigation.BaseDeclarationRef
import com.github.vcth4nh.idesense.tools.navigation.BaseDeclarationsNote
import com.github.vcth4nh.idesense.tools.navigation.OverridingDeclarationsNote
import com.github.vcth4nh.idesense.util.LinePreview
import com.github.vcth4nh.idesense.util.ProjectUtils
import com.intellij.openapi.application.readAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.psi.util.PsiModificationTracker
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

internal class NovaPositionUsages : PositionUsagesProvider {
    @Serializable
    private data class Hit(
        val path: String, val line: Int, val column: Int,
        val usageType: String? = null, val enclosingScope: List<String> = emptyList(),
        val match: String? = null, val unlocated: Int = 0,
    )

    @Serializable
    private data class Target(val name: String, val file: String? = null, val line: Int? = null, val column: Int? = null) {
        fun describe(project: Project): BaseDeclarationRef {
            val location = if (file != null && line != null && column != null) {
                "${ProjectUtils.getRelativePath(project, FileUtil.toSystemIndependentName(file))}:$line:$column"
            } else null
            return BaseDeclarationRef(name, location)
        }
    }

    @Serializable
    private data class Search(val symbol: String, val usages: List<Hit>, val bases: List<Target>, val overrides: List<Target>,
                              val next: JsonObject? = null)

    private data class Batch(val usages: List<UsageLocation>, val unlocated: Int, val unknownScope: Int)

    override suspend fun find(project: Project, position: SemanticPosition, scope: BuiltInSearchScope): PositionUsages {
        val stamp = PsiModificationTracker.getInstance(project).modificationCount
        val raw = request(project, position, scope, null)
        raw["candidates"]?.let { candidates ->
            val matches = readAction {
                candidates.jsonArray.map { item ->
                    val target = NovaDefinitionProvider.definition(project, item.jsonObject.getValue("target").jsonObject)
                        ?: throw ToolAnalysisException("The C/C++ declaration changed while resolving its location.")
                    SymbolMatch(target.name, target.qualifiedName, target.kind, target.file, target.line, target.column,
                        item.jsonObject["signature"]?.jsonPrimitive?.contentOrNull)
                }
            }
            return PositionUsages(emptyList(), ambiguity = SymbolCandidatesResult(matches,
                "Multiple Find Usages targets at this position. Pass a candidate's file, line and column."))
        }
        return complete(project, position, scope, raw, stamp = stamp)
    }

    companion object {
        private suspend fun request(project: Project, position: SemanticPosition, scope: BuiltInSearchScope, after: JsonObject?): JsonObject {
            val operation = if (scope == BuiltInSearchScope.PROJECT_AND_LIBRARIES) "usagesWithLibraries" else "usages"
            val options = buildJsonObject {
                put("limit", PaginationService.DEFAULT_OVERCOLLECT)
                if (after != null) put("after", after)
            }
            return NovaBackend.request(project, operation, position.file, position.offset, options)
        }

        suspend fun complete(project: Project, position: SemanticPosition, scope: BuiltInSearchScope, raw: JsonObject, limit: Int? = null,
                             stamp: Long = PsiModificationTracker.getInstance(project).modificationCount): PositionUsages {
            val max = limit ?: PaginationService.MAX_CACHED_RESULTS_PER_CURSOR
            val tracker = PsiModificationTracker.getInstance(project)
            val first = Json.decodeFromJsonElement<Search>(raw)
            var page = first
            val collected = mutableListOf<UsageLocation>()
            var unlocated = 0
            var unknownScope = 0
            while (true) {
                val batch = readAction {
                    if (tracker.modificationCount != stamp) {
                        throw ToolAnalysisException("The project changed during Find Usages. Run the search again.")
                    }
                    select(project, scope, page.usages)
                }
                collected.addAll(batch.usages)
                unlocated += batch.unlocated
                unknownScope += batch.unknownScope
                val next = page.next ?: break
                if (collected.size > max || (limit != null && collected.size >= max)) break
                page = Json.decodeFromJsonElement(request(project, position, scope, next))
            }
            val usages = collected.take(max)
            val cut = collected.size > max || (limit != null && collected.size >= max)
            val notes = readAction {
                buildList {
                    if (first.bases.isNotEmpty()) {
                        add(BaseDeclarationsNote.build(first.symbol, first.bases.map { it.describe(project) },
                            usages.count { it.match == UsageMatch.BASE }, usages.size, cut))
                    }
                    OverridingDeclarationsNote.build(first.symbol, first.overrides.map { it.describe(project) },
                        usages.count { it.match == UsageMatch.OVERRIDE }, usages.size, cut)?.let(::add)
                    if (limit == null && collected.size > max) add("More than $max usages match the selected scope. Only the first $max are available through this search.")
                    if (unlocated > 0) add("CLion found $unlocated additional ${occurrences(unlocated)} in this scope without a navigable source position.")
                    if (unknownScope > 0) add("CLion found $unknownScope additional ${occurrences(unknownScope)} whose source file and search scope could not be verified.")
                }
            }
            return PositionUsages(usages, notes)
        }

        private fun occurrences(count: Int) = if (count == 1) "occurrence" else "occurrences"

        private fun select(project: Project, scope: BuiltInSearchScope, hits: List<Hit>): Batch {
            val searchScope = BuiltInSearchScopeResolver.resolveGlobalScope(project, scope)
            val usages = mutableListOf<UsageLocation>()
            var unlocated = 0
            var unknownScope = 0
            for (hit in hits) {
                ProgressManager.checkCanceled()
                val path = FileUtil.toSystemIndependentName(hit.path)
                val file = if (path.isEmpty()) null else LocalFileSystem.getInstance().findFileByPath(path)
                if (file == null) {
                    unknownScope += maxOf(1, hit.unlocated)
                    continue
                }
                if (!searchScope.contains(file)) continue
                if (hit.unlocated > 0) {
                    unlocated += hit.unlocated
                    continue
                }
                val document = FileDocumentManager.getInstance().getDocument(file)
                if (document == null || hit.line !in 1..document.lineCount || hit.column < 1) {
                    unlocated++
                    continue
                }
                usages.add(UsageLocation(ProjectUtils.getRelativePath(project, file), hit.line, hit.column,
                    LinePreview.ofLine(document, hit.line - 1, hit.column - 1), requireNotNull(hit.usageType), hit.enclosingScope, hit.match))
            }
            return Batch(usages, unlocated, unknownScope)
        }
    }
}
