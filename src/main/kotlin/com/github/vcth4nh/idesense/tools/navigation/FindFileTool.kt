package com.github.vcth4nh.idesense.tools.navigation

import com.github.vcth4nh.idesense.constants.ParamNames
import com.github.vcth4nh.idesense.constants.ToolNames
import com.github.vcth4nh.idesense.handlers.BuiltInSearchScope
import com.github.vcth4nh.idesense.handlers.BuiltInSearchScopeResolver
import com.github.vcth4nh.idesense.handlers.FindUsagesHandlerSearch
import com.github.vcth4nh.idesense.server.PaginationService
import com.github.vcth4nh.idesense.server.ProjectResolver
import com.github.vcth4nh.idesense.server.models.ToolCallResult
import com.github.vcth4nh.idesense.tools.AbstractMcpTool
import com.github.vcth4nh.idesense.tools.models.FileMatch
import com.github.vcth4nh.idesense.tools.models.FindFileResult
import com.github.vcth4nh.idesense.tools.schema.SchemaBuilder
import com.github.vcth4nh.idesense.util.ProjectUtils
import com.intellij.navigation.ChooseByNameContributor
import com.intellij.navigation.ChooseByNameContributorEx
import com.intellij.navigation.NavigationItem
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFile
import com.intellij.psi.codeStyle.MinusculeMatcher
import com.intellij.psi.codeStyle.NameUtil
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.PsiModificationTracker
import com.intellij.util.indexing.FindSymbolParameters
import com.intellij.util.indexing.IdFilter
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive

/**
 * Tool for searching files by name.
 *
 * Uses FILE_EP_NAME index for file lookups.
 *
 * Equivalent to IntelliJ's "Go to File" (Ctrl+Shift+N / Cmd+Shift+O).
 */
@Suppress("unused")
class FindFileTool : AbstractMcpTool() {

    companion object {
        private val LOG = logger<FindFileTool>()
        private const val DEFAULT_PAGE_SIZE = 25
        private const val MAX_PAGE_SIZE = PaginationService.MAX_PAGE_SIZE

        // Prepend "*" so plain queries match as substrings, but never double a leading
        // wildcard: "**.java" resolves inconsistently in the file index (#16).
        internal fun matcherPattern(query: String): String =
            if (query.startsWith("*")) query else "*$query"
    }

    override val name = ToolNames.FIND_FILE

    override val readOnly = true

    override val description = """
        Find files by name using the IDE's file index — the fastest way to locate a file when you
        know its name. Use this over a text search or ide_find_symbol for file-by-name lookups.
        Supports camelCase ("USJ" → "UserService.java"), substring ("User" → "UserService.java"),
        and wildcards ("*Test.kt").

        Returns: matching files with name, project-relative path, and parent directory. Paginated
        — pass the returned cursor for the next page. If a file contributor fails mid-search, a
        warnings list on the first page flags the partial coverage.

        Gotchas: requires smart mode. Searches file names only — not content.
    """.trimIndent()

    override val inputSchema: JsonObject = SchemaBuilder.tool()
        .projectPath()
        .stringProperty(ParamNames.QUERY, "File name pattern. Supports camelCase, substring, and wildcard matching. Required for fresh search; ignored when cursor is provided.")
        .scopeProperty()
        .intProperty(ParamNames.LIMIT, "Maximum results per page (deprecated, use pageSize). Default: $DEFAULT_PAGE_SIZE, max: $MAX_PAGE_SIZE.")
        .stringProperty("cursor", "Pagination cursor from a previous response. When provided, returns the next page of results. Search parameters are ignored; project_path and pageSize may still be provided.")
        .intProperty("pageSize", "Results per page. Default: $DEFAULT_PAGE_SIZE, max: $MAX_PAGE_SIZE.")
        .build()

    override suspend fun doExecute(project: Project, arguments: JsonObject): ToolCallResult {
        val cursor = arguments["cursor"]?.jsonPrimitive?.content
        if (cursor != null) {
            val pageSize = resolveExplicitPageSize(arguments, aliases = arrayOf("limit"))
            return buildPaginatedResult<FileMatch, FindFileResult>(getPageFromCache(cursor, pageSize, project)) { items, page ->
                FindFileResult(
                    files = items,
                    query = page.metadata["query"] ?: "",
                    nextCursor = page.nextCursor,
                    hasMore = page.hasMore,
                    totalCollected = page.totalCollected,
                    offset = page.offset,
                    pageSize = page.pageSize,
                    stale = page.stale
                )
            }
        }

        val query = arguments[ParamNames.QUERY]?.jsonPrimitive?.content
            ?: return createMissingRequiredParamError(ParamNames.QUERY)
        val scope = try {
            BuiltInSearchScopeResolver.parse(arguments, BuiltInSearchScope.PROJECT_FILES)
        } catch (_: IllegalArgumentException) {
            return createInvalidScopeError(arguments[ParamNames.SCOPE], BuiltInSearchScope.supportedWireValues())
        } catch (_: IllegalStateException) {
            return createInvalidScopeError(arguments[ParamNames.SCOPE], BuiltInSearchScope.supportedWireValues())
        }
        val pageSize = resolvePageSize(arguments, DEFAULT_PAGE_SIZE, aliases = arrayOf("limit"))
        val collectLimit = maxOf(PaginationService.DEFAULT_OVERCOLLECT, pageSize)

        if (query.isBlank()) {
            return createErrorResult("Query cannot be empty")
        }

        scopeMatchesNoFilesError(project, scope)?.let { return it }

        requireSmartMode(project)

        // Filled inside the read action; read after it completes. Non-empty when a file
        // contributor threw and its remaining candidates were skipped (#87) — surfaced on
        // the first page of a fresh search.
        val contributorWarnings = mutableListOf<String>()
        val cursorToken = suspendingReadAction {
            val searchScope = resolveSearchScope(project, scope)
            val matcher = createMatcher(query)
            val files = searchFiles(project, query, searchScope, scope, collectLimit, matcher, contributorWarnings)

            val sortedFiles = files
                .distinctBy { it.path }
                .sortedByDescending { matcher.matchingDegree(it.name) }

            val searchExtender: suspend (Set<String>, Int) -> List<PaginationService.SerializedResult> = { seenKeys, limit ->
                suspendingReadAction {
                    extendSearchFiles(project, query, scope, seenKeys, limit)
                }
            }

            val serializedResults = sortedFiles.map { file ->
                PaginationService.SerializedResult(
                    key = file.path,
                    data = json.encodeToJsonElement(file)
                )
            }

            val paginationService = ApplicationManager.getApplication().getService(PaginationService::class.java)
            paginationService.createCursor(
                toolName = name,
                results = serializedResults,
                seenKeys = serializedResults.map { it.key }.toSet(),
                searchExtender = searchExtender,
                psiModCount = PsiModificationTracker.getInstance(project).modificationCount,
                projectBasePath = ProjectResolver.normalizePath(project.basePath ?: ""),
                metadata = mapOf("query" to query)
            )
        }

        return buildPaginatedResult<FileMatch, FindFileResult>(getPageFromCache(cursorToken, pageSize, project)) { items, page ->
            FindFileResult(
                files = items,
                query = page.metadata["query"] ?: "",
                nextCursor = page.nextCursor,
                hasMore = page.hasMore,
                totalCollected = page.totalCollected,
                offset = page.offset,
                pageSize = page.pageSize,
                stale = page.stale,
                warnings = contributorWarnings.takeIf { it.isNotEmpty() }
            )
        }
    }

    /**
     * Re-executes the search to collect more results beyond the initial cache.
     * This re-scans from the beginning, skipping already-seen keys — O(total_results) per extension.
     * This is unavoidable: IntelliJ's search APIs (ReferencesSearch, PsiSearchHelper, etc.)
     * don't support offset-based iteration or resumption.
     */
    private fun extendSearchFiles(
        project: Project,
        query: String,
        scope: BuiltInSearchScope,
        seenKeys: Set<String>,
        limit: Int
    ): List<PaginationService.SerializedResult> {
        val searchScope = resolveSearchScope(project, scope)
        val matcher = createMatcher(query)
        // Warnings ride the first page of a fresh search only; extension pages drop them.
        val files = searchFiles(project, query, searchScope, scope, limit + seenKeys.size, matcher, mutableListOf())

        return files
            .distinctBy { it.path }
            .sortedByDescending { matcher.matchingDegree(it.name) }
            .filter { it.path !in seenKeys }
            .take(limit)
            .map { file ->
                PaginationService.SerializedResult(
                    key = file.path,
                    data = json.encodeToJsonElement(file)
                )
            }
    }

    /**
     * Search for files using FILE_EP_NAME index (optimized for file lookups).
     */
    private fun searchFiles(
        project: Project,
        pattern: String,
        searchScope: GlobalSearchScope,
        scope: BuiltInSearchScope,
        limit: Int,
        matcher: MinusculeMatcher,
        warnings: MutableList<String>
    ): List<FileMatch> {
        val results = mutableListOf<FileMatch>()
        val seen = mutableSetOf<String>()

        // Use FILE_EP_NAME for file search
        val contributors = ChooseByNameContributor.FILE_EP_NAME.extensionList

        for (contributor in contributors) {
            if (results.size >= limit) break

            try {
                processContributor(contributor, project, pattern, searchScope, scope, limit, matcher, results, seen)
            } catch (e: ProcessCanceledException) {
                // Must escape: swallowing it breaks the coroutine readAction retry contract.
                throw e
            } catch (e: Exception) {
                LOG.warn("Contributor ${contributor.javaClass.simpleName} failed for pattern '$pattern'", e)
                val message = "File contributor ${FindUsagesHandlerSearch.warningClassName(contributor.javaClass)} threw mid-search; " +
                    "its remaining candidates were skipped — files may be incomplete."
                if (message !in warnings) warnings.add(message)
            }
        }

        return results
    }

    private fun processContributor(
        contributor: ChooseByNameContributor,
        project: Project,
        pattern: String,
        searchScope: GlobalSearchScope,
        scope: BuiltInSearchScope,
        limit: Int,
        matcher: MinusculeMatcher,
        results: MutableList<FileMatch>,
        seen: MutableSet<String>
    ) {
        if (contributor is ChooseByNameContributorEx) {
            // Modern API with Processor pattern
            val matchingNames = mutableListOf<String>()

            // The name enumeration must never be truncated: the default contributor walks the
            // machine-global VFS name table (FSRecords.processAllNames — scope and IdFilter are
            // ignored on that path, see FileBasedIndexScanUtil.processAllKeys) in append order,
            // so any cap fills with whatever names the VFS saw first — e.g. bundled stub names
            // admitted by an un-anchored "*.py" — and starves recently indexed in-scope files
            // (#87). The item phase below is scope-filtered and stops at `limit`, which bounds
            // the real work. The IdFilter matches the popup's parameters and prunes when a
            // storage-backed path honors it.
            val idFilter = IdFilter.getProjectIdFilter(project, searchScope.isSearchInLibraries)
            contributor.processNames(
                { name ->
                    if (matcher.matches(name)) {
                        matchingNames.add(name)
                    }
                    true
                },
                searchScope,
                idFilter
            )

            // Rank once so the best names reach the item limit first, like the IDE popup's
            // ordering. Degree is precomputed — sortedByDescending would re-run the matcher
            // O(n log n) times on flood-sized name sets.
            val rankedNames = matchingNames
                .map { it to matcher.matchingDegree(it) }
                .sortedByDescending { it.second }
                .map { it.first }

            for (name in rankedNames) {
                if (results.size >= limit) break

                val params = FindSymbolParameters.wrap(pattern, searchScope)
                contributor.processElementsWithName(
                    name,
                    { item ->
                        if (results.size >= limit) return@processElementsWithName false

                        val fileMatch = convertToFileMatch(item, project, searchScope)
                        if (fileMatch != null) {
                            val key = fileMatch.path
                            if (key !in seen) {
                                seen.add(key)
                                results.add(fileMatch)
                            }
                        }
                        true
                    },
                    params
                )
            }
        } else {
            // Legacy API
            val names = contributor.getNames(project, scope == BuiltInSearchScope.PROJECT_AND_LIBRARIES)
            val matchingNames = names.filter { matcher.matches(it) }

            for (name in matchingNames) {
                if (results.size >= limit) break

                val items = contributor.getItemsByName(name, pattern, project, scope == BuiltInSearchScope.PROJECT_AND_LIBRARIES)
                for (item in items) {
                    if (results.size >= limit) break

                    val fileMatch = convertToFileMatch(item, project, searchScope)
                    if (fileMatch != null) {
                        val key = fileMatch.path
                        if (key !in seen) {
                            seen.add(key)
                            results.add(fileMatch)
                        }
                    }
                }
            }
        }
    }

    private fun resolveSearchScope(project: Project, scope: BuiltInSearchScope): GlobalSearchScope {
        return BuiltInSearchScopeResolver.resolveGlobalScope(project, scope)
    }

    private fun convertToFileMatch(item: NavigationItem, project: Project, scope: GlobalSearchScope): FileMatch? {
        val virtualFile = extractVirtualFile(item) ?: return null
        if (!scope.contains(virtualFile)) return null

        val relativePath = ProjectUtils.getToolFilePath(project, virtualFile)
        val directory = virtualFile.parent?.let { ProjectUtils.getToolFilePath(project, it) } ?: ""

        return FileMatch(
            name = virtualFile.name,
            path = relativePath,
            directory = directory
        )
    }

    private fun extractVirtualFile(item: NavigationItem): VirtualFile? {
        return when (item) {
            is PsiFile -> item.virtualFile
            else -> {
                try {
                    val method = item.javaClass.getMethod("getElement")
                    val element = method.invoke(item)
                    if (element is PsiFile) {
                        element.virtualFile
                    } else {
                        null
                    }
                } catch (_: Exception) {
                    null
                }
            }
        }
    }

    private fun createMatcher(pattern: String): MinusculeMatcher {
        return NameUtil.buildMatcher(matcherPattern(pattern)).build()
    }
}
