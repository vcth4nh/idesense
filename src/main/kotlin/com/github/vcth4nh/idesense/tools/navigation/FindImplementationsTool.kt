package com.github.vcth4nh.idesense.tools.navigation

import com.github.vcth4nh.idesense.constants.ErrorMessages
import com.github.vcth4nh.idesense.constants.ParamNames
import com.github.vcth4nh.idesense.exceptions.SearchTargetInvalidatedException
import com.github.vcth4nh.idesense.handlers.BuiltInSearchScope
import com.github.vcth4nh.idesense.handlers.BuiltInSearchScopeResolver
import com.github.vcth4nh.idesense.handlers.FindUsagesHandlerSearch
import com.github.vcth4nh.idesense.handlers.LanguageServices
import com.github.vcth4nh.idesense.server.PaginationService
import com.github.vcth4nh.idesense.server.ProjectResolver
import com.github.vcth4nh.idesense.server.models.ToolCallResult
import com.github.vcth4nh.idesense.tools.AbstractMcpTool
import com.github.vcth4nh.idesense.tools.models.ImplementationLocation
import com.github.vcth4nh.idesense.tools.models.ImplementationResult
import com.github.vcth4nh.idesense.tools.navigation.hierarchy.rethrowIfCancellation
import com.github.vcth4nh.idesense.tools.schema.SchemaBuilder
import com.github.vcth4nh.idesense.util.ProjectUtils
import com.github.vcth4nh.idesense.util.PsiUtils
import com.github.vcth4nh.idesense.util.QualifiedNameUtil
import com.intellij.codeInsight.navigation.GotoTargetHandler
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.ControlFlowException
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.project.IndexNotReadyException
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.SmartPointerManager
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.SearchScope
import com.intellij.psi.search.searches.DefinitionsScopedSearch
import com.intellij.psi.util.PsiModificationTracker
import com.intellij.util.ExecutorsQuery
import com.intellij.util.Processor
import com.intellij.util.QueryExecutor
import com.intellij.util.UniqueResultsQuery
import java.util.concurrent.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonPrimitive

/**
 * Tool for finding implementations of interfaces, abstract classes, or methods across all languages.
 *
 * Delegates to the IDE's [DefinitionsScopedSearch] extension point, so it works for any language
 * whose plugin registers a definitions search provider.
 */
class FindImplementationsTool : AbstractMcpTool() {

    companion object {
        private val LOG = logger<FindImplementationsTool>()
        private const val DEFAULT_PAGE_SIZE = 100
        private const val MAX_PAGE_SIZE = PaginationService.MAX_PAGE_SIZE

        private val psiClassClass: Class<*>? by lazy {
            try { Class.forName("com.intellij.psi.PsiClass") } catch (_: ClassNotFoundException) { null }
        }

        private val psiMethodClass: Class<*>? by lazy {
            try { Class.forName("com.intellij.psi.PsiMethod") } catch (_: ClassNotFoundException) { null }
        }

        private val lambdaUtilClass: Class<*>? by lazy {
            try { Class.forName("com.intellij.psi.LambdaUtil") } catch (_: ClassNotFoundException) { null }
        }

        private val functionalExpressionSearchClass: Class<*>? by lazy {
            try { Class.forName("com.intellij.psi.search.searches.FunctionalExpressionSearch") } catch (_: ClassNotFoundException) { null }
        }

        internal fun addFunctionalExpressionImpls(
            target: PsiElement,
            searchScope: com.intellij.psi.search.GlobalSearchScope,
            collector: ImplementationLocations.Collector,
            project: Project
        ) {
            val psiClass = psiClassClass ?: return
            val psiMethod = psiMethodClass ?: return
            if (lambdaUtilClass == null || functionalExpressionSearchClass == null) return
            try {
                val targetClass: Any? = when {
                    psiMethod.isInstance(target) -> target.javaClass.getMethod("getContainingClass").invoke(target)
                    psiClass.isInstance(target) -> target
                    else -> null
                }
                if (targetClass == null || !psiClass.isInstance(targetClass)) return

                val isFunctional = lambdaUtilClass!!
                    .getMethod("isFunctionalClass", psiClass)
                    .invoke(null, targetClass) as? Boolean ?: false
                if (!isFunctional) return

                // A method target gets the search of the method, as in Go to Implementation: only the
                // single abstract method has functional expressions.
                val isMethod = psiMethod.isInstance(target)
                val searchMethod = functionalExpressionSearchClass!!.getMethod(
                    "search", if (isMethod) psiMethod else psiClass, com.intellij.psi.search.SearchScope::class.java
                )
                val query = searchMethod.invoke(null, if (isMethod) target else targetClass, searchScope)
                val forEachMethod = query.javaClass.getMethod("forEach", com.intellij.util.Processor::class.java)
                forEachMethod.invoke(query, com.intellij.util.Processor<PsiElement> { funExpr ->
                    collector.addInCallback { convertFunctionalExprToLocation(funExpr, project) }
                })
            } catch (e: Exception) {
                rethrowIfCancellation(e)
                LOG.debug("FunctionalExpressionSearch failed: ${e.message}")
            }
            collector.throwFailure()
        }

        private fun convertFunctionalExprToLocation(element: PsiElement, project: Project): ImplementationLocation? {
            val file = element.containingFile?.virtualFile ?: return null
            val document = PsiDocumentManager.getInstance(project).getDocument(element.containingFile) ?: return null
            val line = document.getLineNumber(element.textOffset) + 1
            val lineStart = document.getLineStartOffset(document.getLineNumber(element.textOffset))
            val column = element.textOffset - lineStart + 1

            val kind = when (element.javaClass.simpleName) {
                "PsiMethodReferenceExpressionImpl" -> "METHOD_REFERENCE"
                "PsiLambdaExpressionImpl" -> "LAMBDA"
                else -> if (element.javaClass.simpleName.contains("MethodRef")) "METHOD_REFERENCE"
                        else if (element.javaClass.simpleName.contains("Lambda")) "LAMBDA"
                        else "FUNCTIONAL_EXPRESSION"
            }

            val name = ImplementationLocations.listNameOfHitWithNoName(element)

            val qualifiedName = if (kind == "METHOD_REFERENCE") {
                try {
                    val resolveMethod = element.javaClass.getMethod("resolve")
                    val resolved = resolveMethod.invoke(element) as? PsiElement
                    resolved?.let { QualifiedNameUtil.getQualifiedName(it) }
                } catch (_: Exception) { null }
            } else null

            return ImplementationLocation(
                name = name,
                file = ProjectUtils.getToolFilePath(project, file),
                line = line,
                column = column,
                kind = kind,
                qualifiedName = qualifiedName
            )
        }
    }

    override val name = "ide_find_implementations"

    override val readOnly = true

    override val description = """
        Find implementations, inheritors, and overrides for a class/interface/trait/protocol or method — the
        IDE's Go to Implementations (Ctrl+Alt+B). Use over ide_find_usages when you specifically
        need subtypes/overrides, not all references. Also finds lambda/method-reference expressions
        for Java functional interfaces.

        Returns: implementing classes/methods with file paths, 1-based line/column, kind, and
        qualified name. Paginated (each cursor collects up to about ${PaginationService.MAX_CACHED_RESULTS_PER_CURSOR} results) — pass the returned cursor for the next page; the count reflects collected results, not a guaranteed whole-project total.
        If a searcher of the implementation search throws, the first page of a fresh search names it
        in warnings, and the results can be incomplete. No warnings key is no proof of a full list.

        Gotchas: requires smart mode. For the supertype chain use ide_type_hierarchy; for "who
        extends X" in a tree use ide_type_hierarchy with direction=subtypes.
    """.trimIndent()

    override val inputSchema: JsonObject = SchemaBuilder.tool()
        .projectPath()
        .file(required = false, description = "Project-relative file path, or a dependency/library absolute path or jar:// URL previously returned by the plugin. Required for fresh search; ignored when cursor is provided.")
        .lineAndColumn(required = false)
        .scopeProperty()
        .stringProperty("cursor", "Pagination cursor from a previous response. When provided, returns the next page of results. Search parameters are ignored; project_path and pageSize may still be provided.")
        .intProperty("pageSize", "Results per page. Default: $DEFAULT_PAGE_SIZE, max: $MAX_PAGE_SIZE.")
        .build()

    override suspend fun doExecute(project: Project, arguments: JsonObject): ToolCallResult {
        val cursor = arguments["cursor"]?.jsonPrimitive?.content
        if (cursor != null) {
            val pageSize = resolveExplicitPageSize(arguments)
            return buildPaginatedResult<ImplementationLocation, ImplementationResult>(getPageFromCache(cursor, pageSize, project)) { items, page ->
                ImplementationResult(
                    implementations = items,
                    nextCursor = page.nextCursor,
                    hasMore = page.hasMore,
                    totalCollected = page.totalCollected,
                    offset = page.offset,
                    pageSize = page.pageSize,
                    stale = page.stale
                )
            }
        }

        val pageSize = resolvePageSize(arguments, DEFAULT_PAGE_SIZE)
        val scope = try {
            BuiltInSearchScopeResolver.parse(arguments, BuiltInSearchScope.PROJECT_FILES)
        } catch (_: IllegalArgumentException) {
            return createInvalidScopeError(arguments[ParamNames.SCOPE], BuiltInSearchScope.supportedWireValues())
        } catch (_: IllegalStateException) {
            return createInvalidScopeError(arguments[ParamNames.SCOPE], BuiltInSearchScope.supportedWireValues())
        }
        scopeMatchesNoFilesError(project, scope)?.let { return it }

        requireSmartMode(project)

        // Filled inside the read action; read after it completes. Non-empty when a searcher of the
        // implementation search threw (#387). Only the first page of a fresh search shows it: that
        // rule is the rule of the handler warnings of ide_find_usages.
        val searchWarnings = mutableListOf<String>()
        val cursorToken = suspendingReadAction {
            // The platform runs this block again after it cancels an attempt for a write action.
            searchWarnings.clear()
            val element = resolveElementFromArguments(project, arguments, allowLibraryFilesForPosition = true).getOrElse {
                return@suspendingReadAction null to createErrorResult(it.message ?: ErrorMessages.COULD_NOT_RESOLVE_SYMBOL)
            }
            noLanguageSupportMessage(element.containingFile)?.let { return@suspendingReadAction null to createErrorResult(it) }

            val target = PsiUtils.resolveTargetElement(element)
            if (target == null) {
                return@suspendingReadAction null to createErrorResult(
                    "No method or class found at position." + caretHint(element, arguments)
                )
            }
            val collectLimit = maxOf(PaginationService.DEFAULT_OVERCOLLECT, pageSize)
            val collector = ImplementationLocations.Collector(collectLimit)
            collectImplementations(project, target, scope, collector, searchWarnings)

            // A search that stopped at the limit can have more results: the next pages search again.
            // A search that came to its end is complete and needs no second search.
            val searchExtender: (suspend (Set<String>, Int) -> List<PaginationService.SerializedResult>)? =
                if (!collector.isFull) null else {
                    val targetPointer = SmartPointerManager.getInstance(project).createSmartPsiElementPointer(target)
                    val extender: suspend (Set<String>, Int) -> List<PaginationService.SerializedResult> = { seenKeys, limit ->
                        suspendingReadAction {
                            val element = targetPointer.element
                                ?: throw SearchTargetInvalidatedException()
                            val more = ImplementationLocations.Collector(limit, seenKeys)
                            collectImplementations(project, element, scope, more, mutableListOf())
                            more.results.map(::serialize)
                        }
                    }
                    extender
                }

            val serializedResults = collector.results.map(::serialize)

            val paginationService = ApplicationManager.getApplication().getService(PaginationService::class.java)
            val token = paginationService.createCursor(
                toolName = name,
                results = serializedResults,
                seenKeys = serializedResults.map { it.key }.toSet(),
                searchExtender = searchExtender,
                psiModCount = PsiModificationTracker.getInstance(project).modificationCount,
                projectBasePath = ProjectResolver.normalizePath(project.basePath ?: "")
            )

            token to null
        }

        val (token, errorResult) = cursorToken
        if (errorResult != null) return errorResult

        return buildPaginatedResult<ImplementationLocation, ImplementationResult>(getPageFromCache(token!!, pageSize, project)) { items, page ->
            ImplementationResult(
                implementations = items,
                nextCursor = page.nextCursor,
                hasMore = page.hasMore,
                totalCollected = page.totalCollected,
                offset = page.offset,
                pageSize = page.pageSize,
                stale = page.stale,
                warnings = searchWarnings.takeIf { it.isNotEmpty() }
            )
        }
    }

    private fun serialize(impl: ImplementationLocation) = PaginationService.SerializedResult(
        key = ImplementationLocations.key(impl),
        data = json.encodeToJsonElement(impl)
    )

    /**
     * Runs the searches of this tool for [target] and gives each hit to [collector]. [warnings] gets
     * an entry for each searcher of the implementation search that threw.
     */
    private fun collectImplementations(
        project: Project,
        target: PsiElement,
        scope: BuiltInSearchScope,
        collector: ImplementationLocations.Collector,
        warnings: MutableList<String>
    ) {
        val searchScope = BuiltInSearchScopeResolver.resolveGlobalScope(project, scope)
        ImplementationLocations.searchDefinitions(target, searchScope, warnings, Processor { impl ->
            collector.addInCallback { ImplementationLocations.convert(impl, project, searchScope) }
        })
        collector.throwFailure()
        if (!collector.isFull) {
            addFunctionalExpressionImpls(target, searchScope, collector, project)
        }
    }
}

/**
 * Converts a [DefinitionsScopedSearch] hit into an [ImplementationLocation], including the
 * Rust-specific impl-block and method naming. Shared by ide_find_implementations and
 * ide_explain_symbol so both render the same implementation identity.
 */
internal object ImplementationLocations {

    private val LOG = logger<ImplementationLocations>()

    /**
     * The extension point of the searcher that the static initializer of [DefinitionsScopedSearch]
     * registers. The platform field for it, `DEFINITIONS_SEARCH_EP_NAME`, is private.
     */
    private val DEFINITIONS_SEARCH_EP_NAME =
        ExtensionPointName<QueryExecutor<PsiElement, PsiElement>>("com.intellij.definitionsSearch")

    /**
     * Runs the search of `DefinitionsScopedSearch.search(target, scope, true)` and gives each hit to
     * [processor].
     *
     * The platform runs the searchers in `ExecutorsQuery.processResults`. For an exception of a
     * searcher that is no `IndexNotReadyException` and no `ProcessCanceledException`, it calls
     * `LOG.error`, goes on with the next searcher and returns as for a complete search: the short
     * list has no signal (#387). It also goes on after an `IndexNotReadyException`, with no log
     * record. This function builds the same query, a `UniqueResultsQuery` of an `ExecutorsQuery`,
     * with the searchers of the platform in their order: the searcher that the static initializer
     * of [DefinitionsScopedSearch] registers, then the extensions of [DefinitionsScopedSearch.EP_NAME]
     * (`SmartExtensionPoint.getExtensions`; IC-251.26927.53 and IU-263.7307.200). Each searcher runs
     * in a [ReportingSearcher].
     *
     * @throws com.github.vcth4nh.idesense.exceptions.IndexNotReadyException (the error
     *   `index_not_ready`) when a searcher threw the `IndexNotReadyException` of the platform. The
     *   search stops at that searcher.
     */
    fun searchDefinitions(
        target: PsiElement,
        scope: SearchScope,
        warnings: MutableList<String>,
        processor: Processor<in PsiElement>
    ) {
        val searchers = (listOf<QueryExecutor<PsiElement, DefinitionsScopedSearch.SearchParameters>>(DefinitionsSearchSearcher()) +
            DefinitionsScopedSearch.EP_NAME.extensionList).map { ReportingSearcher(it, warnings) }
        val query = ExecutorsQuery(DefinitionsScopedSearch.SearchParameters(target, scope, true), searchers)
        UniqueResultsQuery<PsiElement, PsiElement>(query).forEach(processor)
        // ExecutorsQuery does not let an IndexNotReadyException through, so it is thrown here.
        if (searchers.any { it.indexNotReady }) {
            throw com.github.vcth4nh.idesense.exceptions.IndexNotReadyException(ErrorMessages.INDEX_NOT_READY)
        }
    }

    /**
     * The searcher that the static initializer of [DefinitionsScopedSearch] registers
     * (`lambda$static$0`): it runs the extensions of `com.intellij.definitionsSearch` with the
     * element of the search, and it stops at the first that returns false. An exception of one
     * extension ends this searcher, as in the platform. [running] is the extension that runs, so
     * that a warning can name it.
     */
    private class DefinitionsSearchSearcher : QueryExecutor<PsiElement, DefinitionsScopedSearch.SearchParameters> {
        var running: Any = this

        override fun execute(
            queryParameters: DefinitionsScopedSearch.SearchParameters,
            consumer: Processor<in PsiElement>
        ): Boolean = DEFINITIONS_SEARCH_EP_NAME.extensionList.all { searcher ->
            running = searcher
            searcher.execute(queryParameters.element, consumer)
        }
    }

    /**
     * Runs [searcher] for [searchDefinitions]:
     * - `IndexNotReadyException` stops the search: this searcher returns false and sets
     *   [indexNotReady], and [searchDefinitions] throws after the query.
     * - A `CancellationException`, also a `ProcessCanceledException`, goes on to `ExecutorsQuery`, so
     *   the platform decides. IU-263.7307.200 cancels the search. IC-251.26927.53 and
     *   IU-253.28294.334 throw a `ProcessCanceledException` again, but they give another
     *   `CancellationException` to `LOG.error` and go on with the next searcher.
     * - Each other exception, also a `ControlFlowException`, becomes an entry of [warnings] and a
     *   WARN record, and the search goes on with the next searcher, as in the platform. A
     *   control-flow exception must not go to a logger, so its WARN record has only its class name.
     */
    private class ReportingSearcher(
        private val searcher: QueryExecutor<PsiElement, DefinitionsScopedSearch.SearchParameters>,
        private val warnings: MutableList<String>
    ) : QueryExecutor<PsiElement, DefinitionsScopedSearch.SearchParameters> {
        var indexNotReady = false
            private set

        override fun execute(
            queryParameters: DefinitionsScopedSearch.SearchParameters,
            consumer: Processor<in PsiElement>
        ): Boolean = try {
            searcher.execute(queryParameters, consumer)
        } catch (_: IndexNotReadyException) {
            indexNotReady = true
            false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val failed = (searcher as? DefinitionsSearchSearcher)?.running ?: searcher
            if (e is ControlFlowException) {
                LOG.warn("Implementation searcher ${failed.javaClass.name} threw ${e.javaClass.name}")
            } else {
                LOG.warn("Implementation searcher ${failed.javaClass.name} threw", e)
            }
            val message = "Implementation searcher ${FindUsagesHandlerSearch.warningClassName(failed.javaClass)} threw " +
                "${FindUsagesHandlerSearch.warningClassName(e.javaClass)}; its remaining results were skipped — " +
                "implementations may be incomplete. Try again later."
            if (message !in warnings) warnings.add(message)
            true
        }
    }

    private val rsImplItemClass: Class<*>? by lazy {
        try { Class.forName("org.rust.lang.core.psi.RsImplItem") } catch (_: ClassNotFoundException) { null }
    }

    private val rsFunctionClass: Class<*>? by lazy {
        try { Class.forName("org.rust.lang.core.psi.RsFunction") } catch (_: ClassNotFoundException) { null }
    }

    /** The identity of a hit. It is also the pagination key of ide_find_implementations. */
    fun key(location: ImplementationLocation): String =
        "${location.file}:${location.line}:${location.column}:${location.name}"

    /** Collects the hits of a search: each position one time, none of [skipKeys], at most [limit]. */
    class Collector(private val limit: Int, skipKeys: Set<String> = emptySet()) {
        private val seenKeys = HashSet(skipKeys)
        private var failure: Exception? = null
        val results = mutableListOf<ImplementationLocation>()

        /** True when the search stopped at the limit, so it can have more hits. */
        val isFull: Boolean get() = results.size >= limit

        /** Adds [location] when it is new. Returns false when the search must stop. */
        fun add(location: ImplementationLocation?): Boolean {
            if (location != null && seenKeys.add(key(location))) results.add(location)
            return !isFull
        }

        /**
         * Converts and adds one hit, inside the callback of a search. Returns false when the search
         * must stop. A failure of [convert] that is no cancellation stops the search and does not
         * leave the callback: GoLand calls the callback inside `StubIndexEx.processElements`, and
         * that function takes an IndexOutOfBoundsException from the callback for index damage and
         * rebuilds the stub index (#129). [throwFailure] throws the failure after the search.
         */
        fun addInCallback(convert: () -> ImplementationLocation?): Boolean =
            try {
                add(convert())
            } catch (e: Exception) {
                rethrowIfCancellation(e)
                failure = e
                false
            }

        /** Throws the conversion failure that stopped the search. Call it after the search. */
        fun throwFailure() {
            failure?.let {
                failure = null
                throw it
            }
        }
    }

    /**
     * Converts one hit. Null for a hit with no position in [scope] ([PsiUtils.positionElement]):
     * not every search keeps to the scope that it gets (the Go search returns library types under
     * the project scope, #134).
     */
    fun convert(element: PsiElement, project: Project, scope: GlobalSearchScope): ImplementationLocation? {
        val positioned = PsiUtils.positionElement(element, scope) ?: return null
        val psiFile = positioned.containingFile ?: return null
        val file = psiFile.virtualFile ?: return null
        val document = PsiDocumentManager.getInstance(project).getDocument(psiFile) ?: return null
        val offset = positioned.textOffset
        val lineIndex = document.getLineNumber(offset)
        val line = lineIndex + 1
        val column = offset - document.getLineStartOffset(lineIndex) + 1

        val name: String
        val kind: String
        val qualifiedName: String?
        if (rsImplItemClass?.isInstance(element) == true) {
            name = buildRustImplName(element)
            kind = "IMPL"
            qualifiedName = QualifiedNameUtil.getQualifiedName(element)
        } else if (rsFunctionClass?.isInstance(element) == true) {
            val namedElement = element as? PsiNamedElement ?: return null
            val bareName = namedElement.name ?: return null
            kind = LanguageServices.getKind(element)
            name = if (kind == "METHOD") buildRustMethodName(element, bareName) else bareName
            qualifiedName = QualifiedNameUtil.getQualifiedName(element)
        } else {
            val namedElement = element as? PsiNamedElement ?: return null
            val bareName = namedElement.name
            kind = LanguageServices.getKind(element)
            if (bareName == null) {
                name = listNameOfHitWithNoName(element)
                // No qualified name: the walk of QualifiedNameUtil to the parents gives the name of
                // the declaration that holds the hit.
                qualifiedName = null
            } else {
                name = bareName
                qualifiedName = QualifiedNameUtil.getQualifiedName(element)
            }
        }

        return ImplementationLocation(
            name = name,
            file = ProjectUtils.getToolFilePath(project, file),
            line = line,
            column = column,
            kind = kind,
            qualifiedName = qualifiedName
        )
    }

    /**
     * The name of a hit whose name is null, for example a Java anonymous class or a Kotlin object
     * expression: the text of the Go to Implementation list of the IDE for the hit (#277). Also the
     * name of a Java lambda or method reference of the functional expression search (#386). A hit
     * with a blank name keeps that name: for a PHP anonymous class, the list text of PhpStorm holds
     * only the namespace, which is the location part of the list item.
     */
    fun listNameOfHitWithNoName(element: PsiElement): String =
        GotoTargetHandler.computePresentation(element, false).presentableText

    private fun buildRustMethodName(element: PsiElement, bareName: String): String {
        return try {
            var current = element.parent
            var depth = 0
            while (current != null && depth < 5) {
                if (rsImplItemClass?.isInstance(current) == true) {
                    val typeRef = current.javaClass.getMethod("getTypeReference").invoke(current)
                    val typeName = typeRef?.let { it.javaClass.getMethod("getText").invoke(it) as? String }?.trim()
                    if (typeName != null) return "$typeName::$bareName"
                }
                current = current.parent
                depth++
            }
            bareName
        } catch (_: Exception) { bareName }
    }

    private fun buildRustImplName(implItem: PsiElement): String {
        return try {
            val traitRef = implItem.javaClass.getMethod("getTraitRef").invoke(implItem)
            val typeRef = implItem.javaClass.getMethod("getTypeReference").invoke(implItem)
            val traitName = traitRef?.let { it.javaClass.getMethod("getText").invoke(it) as? String }
            val typeName = typeRef?.let { it.javaClass.getMethod("getText").invoke(it) as? String }
            when {
                traitName != null && typeName != null -> "impl $traitName for $typeName"
                typeName != null -> "impl $typeName"
                else -> "impl"
            }
        } catch (_: Exception) { "impl" }
    }
}
