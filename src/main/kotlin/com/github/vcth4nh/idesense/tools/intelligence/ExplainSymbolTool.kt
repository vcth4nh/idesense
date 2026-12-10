package com.github.vcth4nh.idesense.tools.intelligence

import com.github.vcth4nh.idesense.constants.ErrorMessages
import com.github.vcth4nh.idesense.constants.ParamNames
import com.github.vcth4nh.idesense.constants.ToolNames
import com.github.vcth4nh.idesense.constants.UsageMatch
import com.github.vcth4nh.idesense.constants.UsageTypes
import com.github.vcth4nh.idesense.handlers.BuiltInSearchScope
import com.github.vcth4nh.idesense.handlers.BuiltInSearchScopeResolver
import com.github.vcth4nh.idesense.handlers.FindUsagesHandlerSearch
import com.github.vcth4nh.idesense.handlers.LanguageServices
import com.github.vcth4nh.idesense.handlers.SymbolExplanation
import com.github.vcth4nh.idesense.handlers.SymbolExplanationProvider
import com.github.vcth4nh.idesense.handlers.UsageHit
import com.github.vcth4nh.idesense.server.McpErrors
import com.github.vcth4nh.idesense.server.models.ToolCallResult
import com.github.vcth4nh.idesense.tools.AbstractMcpTool
import com.github.vcth4nh.idesense.tools.SemanticPosition
import com.github.vcth4nh.idesense.tools.SymbolAnchor
import com.github.vcth4nh.idesense.tools.SymbolAnchorResolver
import com.github.vcth4nh.idesense.tools.SymbolResolution
import com.github.vcth4nh.idesense.tools.models.DefinitionResult
import com.github.vcth4nh.idesense.tools.models.ExplainSymbolResult
import com.github.vcth4nh.idesense.tools.models.ImplementationLocation
import com.github.vcth4nh.idesense.tools.models.ProblemInfo
import com.github.vcth4nh.idesense.tools.models.SuperMethodInfo
import com.github.vcth4nh.idesense.tools.models.UsageLocation
import com.github.vcth4nh.idesense.tools.navigation.DroppedUsagesNote
import com.github.vcth4nh.idesense.tools.navigation.FindDefinitionTool
import com.github.vcth4nh.idesense.tools.navigation.FindImplementationsTool
import com.github.vcth4nh.idesense.tools.navigation.FindUsagesTool
import com.github.vcth4nh.idesense.tools.navigation.ImplementationLocations
import com.github.vcth4nh.idesense.tools.navigation.SkippedBasesNote
import com.github.vcth4nh.idesense.tools.schema.SchemaBuilder
import com.github.vcth4nh.idesense.util.HtmlToText
import com.github.vcth4nh.idesense.util.LinePreview
import com.github.vcth4nh.idesense.util.PsiUtils
import com.github.vcth4nh.idesense.util.QualifiedNameUtil
import com.intellij.codeInsight.documentation.DocumentationManager
import com.intellij.platform.backend.documentation.DocumentationData
import com.intellij.platform.backend.documentation.PsiDocumentationTargetProvider
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiNamedElement
import com.intellij.util.Processor
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicIntegerArray

/**
 * Fused "what is this thing?" tool (#41): definition + signature + quick documentation +
 * supers + implementations + usage summary in one round-trip, composing the same engines
 * the discrete tools use, inside a single read action. Accepts a symbol name in addition
 * to an exact position so agents can skip the find-coordinates-first step.
 */
class ExplainSymbolTool : AbstractMcpTool() {

    companion object {
        private val LOG = logger<ExplainSymbolTool>()
        internal const val MAX_IMPLEMENTATIONS = 10
        internal const val MAX_TOP_USAGES = 5
        internal const val MAX_USAGE_COUNT = 200
        internal const val MAX_DOC_LENGTH = 4000
        private const val MAX_DECLARATION_PROBLEMS = 50

        private const val SURE_CODE_USAGE = 0
        private const val BASE_CODE_USAGE = 1
        private const val OVERRIDE_CODE_USAGE = 2
        private const val OTHER_MARKED_CODE_USAGE = 3
        private const val COMMENT_USAGE = 4

        /**
         * The class of a usage for [preferSureUsages]: a sure code usage, a code usage with the match
         * [UsageMatch.BASE], a code usage with the match [UsageMatch.OVERRIDE], a code usage with
         * another match (today only [UsageMatch.DYNAMIC]), or a COMMENT usage.
         */
        private fun usageClass(usageType: String, match: String?): Int = when {
            usageType == UsageTypes.COMMENT -> COMMENT_USAGE
            match == null -> SURE_CODE_USAGE
            match == UsageMatch.BASE -> BASE_CODE_USAGE
            match == UsageMatch.OVERRIDE -> OVERRIDE_CODE_USAGE
            else -> OTHER_MARKED_CODE_USAGE
        }

        /**
         * The first [limit] of [usages], the less uncertain usages first: the code usages with no
         * match, then the code usages with the match [UsageMatch.BASE], then the code usages with
         * the match [UsageMatch.OVERRIDE], then the code usages with another match (#171, #196),
         * then the COMMENT usages (#132). A BASE usage is a resolved usage of a base declaration.
         * An OVERRIDE usage is a resolved usage of an overriding declaration. A DYNAMIC usage is a
         * name match only. Arrival order inside each class.
         */
        internal fun preferSureUsages(usages: List<UsageLocation>, limit: Int): List<UsageLocation> =
            usages.sortedBy { usageClass(it.usageType, it.match) }.take(limit)
    }

    /**
     * The state of the usage part: each position one time, at most [MAX_USAGE_COUNT] usages, and the
     * candidates for topUsages. The reference search of the platform searches the files on more than
     * one thread (`PsiSearchHelperImpl.processFilesConcurrentlyDespiteWriteActions` with `JobLauncher`,
     * `lib/intellij.platform.indexing.impl.jar`, build 263.7307). `AbstractQuery.forEach` gives the
     * calls of the processor one at a time, but a thread can give a usage after the processor returned
     * false on another thread (#215). Thus a usage counts only when it gets one of the
     * [MAX_USAGE_COUNT] slots. The state is in concurrent collections, as in ide_find_usages, so it
     * does not depend on the lock of the query.
     */
    internal class UsageCollector {
        private val seen = ConcurrentHashMap.newKeySet<String>()
        private val counted = AtomicInteger(0)
        // In arrival order until it has MAX_TOP_USAGES sure code usages, at most MAX_TOP_USAGES
        // of each class; preferSureUsages selects.
        private val top = ConcurrentLinkedQueue<UsageLocation>()
        private val classCounts = AtomicIntegerArray(COMMENT_USAGE + 1)

        /** The count of the usages, at most [MAX_USAGE_COUNT]. */
        val usageCount: Int get() = minOf(counted.get(), MAX_USAGE_COUNT)

        /** True when the count is at [MAX_USAGE_COUNT]: the search stops, and it can have more usages. */
        val isFull: Boolean get() = counted.get() >= MAX_USAGE_COUNT

        val topUsages: List<UsageLocation> get() = preferSureUsages(top.toList(), MAX_TOP_USAGES)

        /**
         * Counts the usage at [key] when the position is new and a slot is free. While the candidates
         * have fewer than [MAX_TOP_USAGES] sure code usages, [usageType] gives the type of a counted
         * usage, and [usage] gives a candidate when its class has a free slot.
         */
        fun add(key: String, match: String?, usageType: () -> String, usage: (String) -> UsageLocation) {
            if (seen.add(key) && counted.incrementAndGet() <= MAX_USAGE_COUNT && classCounts[SURE_CODE_USAGE] < MAX_TOP_USAGES) {
                val type = usageType()
                if (classCounts.incrementAndGet(usageClass(type, match)) <= MAX_TOP_USAGES) top.add(usage(type))
            }
        }
    }

    override val name = ToolNames.EXPLAIN_SYMBOL

    override val description = """
        Explain a symbol in one round-trip: declaration + signature + quick documentation +
        supers + implementations + usage summary, fused from the IDE's navigation and
        documentation engines. Prefer this over chaining ide_find_definition /
        ide_find_super_methods / ide_find_implementations / ide_find_usages when the question
        is "what is this thing?".

        Anchor with either symbol (name or qualified name, e.g. "UserService" or
        "demo.UserService.authenticate") or an exact file+line+column position. An ambiguous
        name returns a candidates list instead of guessing. Set includeDiagnostics=true to add
        code problems overlapping the declaration (runs a file analysis pass — slower).

        Returns: symbol (declaration location, kind, preview), signature, documentation (plain
        text), supers, implementations (capped at $MAX_IMPLEMENTATIONS), usageCount (project files,
        counted up to $MAX_USAGE_COUNT) with topUsages ($MAX_TOP_USAGES), problems (only with
        includeDiagnostics), warnings naming any degraded facet, and notes naming the usages that
        usageCount leaves out and the base methods that the usage search does not search.

        Gotchas: requires smart mode. Facets are capped summaries — page through the dedicated
        tools for full result sets.
    """.trimIndent()

    override val inputSchema: JsonObject = SchemaBuilder.tool()
        .projectPath()
        .stringProperty(
            ParamNames.SYMBOL,
            "Symbol name or qualified name (e.g. \"UserService\", \"demo.UserService\", \"UserService.authenticate\"); an overloaded method needs its parameter list to select one overload (e.g. \"demo.Quirks#parse(java.lang.String)\"), otherwise the overloads come back as candidates. Mutually exclusive with file/line/column."
        )
        .file(required = false, description = "Project-relative file path, or a dependency/library absolute path or jar:// URL previously returned by the plugin. Use with line and column; mutually exclusive with symbol.")
        .lineAndColumn(required = false)
        .booleanProperty(
            ParamNames.INCLUDE_DIAGNOSTICS,
            "Also analyze the declaration's file and return problems overlapping the declaration. Default: false (the analysis pass is slower)."
        )
        .build()

    override suspend fun doExecute(project: Project, arguments: JsonObject): ToolCallResult {
        val anchor = SymbolAnchor.parse(arguments)
        if (anchor is SymbolAnchor.Invalid) {
            return createStructuredErrorResult(McpErrors.generic("invalid_arguments", anchor.message))
        }
        val includeDiagnostics = arguments[ParamNames.INCLUDE_DIAGNOSTICS]?.jsonPrimitive?.booleanOrNull ?: false
        requireSmartMode(project)

        val prepared = suspendingReadAction {
            val target = when (anchor) {
                is SymbolAnchor.BySymbol -> when (val resolution = SymbolAnchorResolver.resolve(project, anchor.symbol)) {
                    is SymbolResolution.Resolved -> resolution.element
                    is SymbolResolution.Ambiguous -> return@suspendingReadAction Complete(createJsonResult(
                        ExplainSymbolResult(
                            candidates = resolution.candidates,
                            message = "Ambiguous symbol '${anchor.symbol}': ${resolution.matchCount}. " +
                                "Pass a qualified name or a file/line/column position.",
                        )
                    ))
                    is SymbolResolution.SearchLocation -> return@suspendingReadAction backend(project, resolution.position)
                        ?: Complete(createErrorResult(resolution.message))
                    SymbolResolution.NotFound -> return@suspendingReadAction Complete(createErrorResult(
                        "Symbol not found in project files: '${anchor.symbol}'. Try a qualified name, or ide_find_symbol with fuzzySearch=true."
                    ))
                }
                is SymbolAnchor.ByPosition -> {
                    backend(project, SemanticPosition.from(project, anchor))?.let { return@suspendingReadAction it }
                    val element = resolveElementFromArguments(project, arguments, allowLibraryFilesForPosition = true).getOrElse {
                        return@suspendingReadAction Complete(createErrorResult(it.message ?: ErrorMessages.COULD_NOT_RESOLVE_SYMBOL))
                    }
                    element as? PsiNamedElement
                        ?: PsiUtils.resolveTargetElement(element)
                        ?: return@suspendingReadAction Complete(createErrorResult(ErrorMessages.SYMBOL_NOT_RESOLVED))
                }
                is SymbolAnchor.Invalid -> error("unreachable: Invalid anchor handled above")
            }
            val declaration = FindDefinitionTool.effectiveDeclarationTarget(target)
            buildCore(project, declaration, FindDefinitionTool.declarationIdentity(target, declaration))
        }
        val core = when (prepared) {
            is Complete -> return prepared.result
            is Frontend -> prepared.explanation
            is Backend -> prepared.provider.explain(project, prepared.position)
                ?: return createErrorResult(ErrorMessages.SYMBOL_NOT_RESOLVED)
        }

        if (!includeDiagnostics || core.declarationFile == null) {
            return createJsonResult(core.result.copy(warnings = core.warnings.ifEmpty { null }))
        }

        val warnings = core.warnings.toMutableList()
        var problems: List<ProblemInfo>? = null
        val declarationFile = core.declarationFile
        if (!declarationFile.isInLocalFileSystem) {
            warnings += "Diagnostics skipped: declaration is not in a local project file."
        } else if (prepared is Backend && (core.declarationStartLine == null || core.declarationEndLine == null)) {
            warnings += "Diagnostics skipped: declaration range is unavailable."
        } else {
            try {
                val analysis = DiagnosticsAnalysisService.getInstance(project).analyzeFile(
                    virtualFile = declarationFile,
                    filePath = core.result.symbol?.file ?: "",
                    severity = "all",
                    startLine = core.declarationStartLine,
                    endLine = core.declarationEndLine,
                    maxProblems = MAX_DECLARATION_PROBLEMS,
                )
                problems = analysis.problems
                analysis.analysisMessage?.let { warnings += it }
                if (analysis.analysisTimedOut && analysis.analysisMessage == null) {
                    warnings += "Diagnostics analysis timed out; problems may be incomplete."
                }
            } catch (e: ProcessCanceledException) {
                throw e
            } catch (e: Exception) {
                LOG.warn("explain_symbol diagnostics facet failed", e)
                warnings += "Diagnostics facet failed: ${e.message}"
            }
        }
        return createJsonResult(core.result.copy(problems = problems, warnings = warnings.ifEmpty { null }))
    }

    private sealed interface Prepared
    private data class Complete(val result: ToolCallResult) : Prepared
    private data class Frontend(val explanation: SymbolExplanation) : Prepared
    private data class Backend(val position: SemanticPosition, val provider: SymbolExplanationProvider) : Prepared

    private fun backend(project: Project, position: SemanticPosition?): Backend? =
        position?.let { SymbolExplanationProvider.forPosition(project, it)?.let { provider -> Backend(it, provider) } }

    /**
     * Collects every read-action facet for [target]. Each facet degrades independently:
     * a failure lands in warnings and leaves the facet null instead of failing the call
     * (cancellation always propagates so the read action can retry). [identity] gives the name,
     * the kind and the qualified name of the symbol ([FindDefinitionTool.declarationIdentity]).
     */
    private fun buildCore(project: Project, target: PsiElement, identity: PsiElement): Prepared {
        val targetFile = target.containingFile?.virtualFile
            ?: return Complete(createErrorResult(ErrorMessages.DEFINITION_FILE_NOT_FOUND))
        val document = PsiDocumentManager.getInstance(project).getDocument(target.containingFile)
            ?: return Complete(createErrorResult(ErrorMessages.DEFINITION_DOCUMENT_NOT_FOUND))

        val warnings = mutableListOf<String>()

        val line = document.getLineNumber(target.textOffset) + 1
        val column = target.textOffset - document.getLineStartOffset(line - 1) + 1
        val preview = LinePreview.ofLine(document, line - 1, column - 1)
        val qualifiedName = QualifiedNameUtil.getQualifiedName(identity)
        val definition = DefinitionResult(
            file = getRelativePath(project, targetFile),
            line = line,
            column = column,
            name = (identity as? PsiNamedElement)?.name ?: identity.text.take(50),
            kind = LanguageServices.getKind(identity),
            preview = preview,
            qualifiedName = qualifiedName,
            enclosingScope = if (qualifiedName == null) PsiUtils.getEnclosingScope(identity) else null,
        )

        var signature: String? = null
        var documentation: String? = null
        var documentationTruncated: Boolean? = null
        try {
            val provider = DocumentationManager.getProviderFromElement(target)
            var signatureHtml = provider.getQuickNavigateInfo(target, target)
            var docHtml = provider.generateDoc(target, target)
            if (signatureHtml == null || docHtml == null) {
                // Languages on the newer documentation stack (e.g. Kotlin K2) serve quick doc
                // through the DocumentationTarget EP, not the classic DocumentationProvider.
                // Async DocumentationResult variants are skipped — the facet stays null.
                for (targetProvider in PsiDocumentationTargetProvider.EP_NAME.extensionList) {
                    val docTarget = targetProvider.documentationTargets(target, target).firstOrNull() ?: continue
                    if (signatureHtml == null) signatureHtml = docTarget.computeDocumentationHint()
                    if (docHtml == null) {
                        docHtml = (docTarget.computeDocumentation() as? DocumentationData)?.html
                    }
                    if (signatureHtml != null && docHtml != null) break
                }
            }
            signature = signatureHtml?.let { HtmlToText.convert(it) }?.takeIf { it.isNotBlank() }
            val doc = docHtml?.let { HtmlToText.convert(it) }?.takeIf { it.isNotBlank() }
            if (doc != null && doc.length > MAX_DOC_LENGTH) {
                documentation = doc.take(MAX_DOC_LENGTH)
                documentationTruncated = true
            } else {
                documentation = doc
            }
        } catch (e: ProcessCanceledException) {
            throw e
        } catch (e: Exception) {
            LOG.warn("explain_symbol documentation facet failed for ${target.javaClass.name}", e)
            warnings += "Documentation facet failed: ${e.message}"
        }

        var supers: List<SuperMethodInfo>? = null
        try {
            supers = LanguageServices.findSuperMethods(target, project)?.hierarchy?.map { superMethod ->
                SuperMethodInfo(
                    name = superMethod.name,
                    qualifiedName = superMethod.qualifiedName,
                    kind = superMethod.kind,
                    file = superMethod.file,
                    line = superMethod.line,
                    column = superMethod.column,
                )
            }
        } catch (e: ProcessCanceledException) {
            throw e
        } catch (e: Exception) {
            LOG.warn("explain_symbol supers facet failed for ${target.javaClass.name}", e)
            warnings += "Supers facet failed: ${e.message}"
        }

        val searchScope = BuiltInSearchScopeResolver.resolveGlobalScope(project, BuiltInSearchScope.PROJECT_FILES)

        var implementations: List<ImplementationLocation>? = null
        var implementationsTruncated: Boolean? = null
        try {
            val collector = ImplementationLocations.Collector(MAX_IMPLEMENTATIONS + 1)
            ImplementationLocations.searchDefinitions(target, searchScope, warnings, Processor { impl ->
                ProgressManager.checkCanceled()
                collector.addInCallback { ImplementationLocations.convert(impl, project, searchScope) }
            })
            collector.throwFailure()
            if (!collector.isFull) {
                FindImplementationsTool.addFunctionalExpressionImpls(target, searchScope, collector, project)
            }
            implementationsTruncated = collector.results.size > MAX_IMPLEMENTATIONS
            implementations = collector.results.take(MAX_IMPLEMENTATIONS)
        } catch (e: ProcessCanceledException) {
            throw e
        } catch (e: Exception) {
            LOG.warn("explain_symbol implementations facet failed for ${target.javaClass.name}", e)
            warnings += "Implementations facet failed: ${e.message}"
        }

        var usageCount: Int? = null
        var usagesTruncated: Boolean? = null
        var topUsages: List<UsageLocation>? = null
        var notes: List<String>? = null
        try {
            val usages = UsageCollector()
            val collectRef: (UsageHit) -> Boolean = { hit ->
                ProgressManager.checkCanceled()
                val refElement = hit.element
                if (refElement.isValid) {
                    val refFile = refElement.containingFile?.virtualFile
                    val refDocument = refElement.containingFile?.let {
                        PsiDocumentManager.getInstance(project).getDocument(it)
                    }
                    if (refFile != null && refDocument != null && searchScope.contains(refFile)) {
                        val refLine = refDocument.getLineNumber(hit.offset) + 1
                        val refColumn = hit.offset - refDocument.getLineStartOffset(refLine - 1) + 1
                        val path = getRelativePath(project, refFile)
                        usages.add("$path:$refLine:$refColumn", hit.match, { FindUsagesTool.classifyUsage(refElement) }) { usageType ->
                            UsageLocation(
                                file = path,
                                line = refLine,
                                column = refColumn,
                                preview = LinePreview.ofLine(refDocument, refLine - 1, refColumn - 1),
                                usageType = usageType,
                                enclosingScope = PsiUtils.getEnclosingScope(refElement),
                                match = hit.match,
                            )
                        }
                    }
                }
                !usages.isFull
            }
            val skippedBases = mutableListOf<PsiElement>()
            val dropped = LinkedHashMap<String, Int>()
            FindUsagesHandlerSearch.processReferences(
                project = project,
                element = target,
                scope = searchScope,
                processor = Processor { hit -> collectRef(hit) },
                warnings = warnings,
                skippedBases = skippedBases,
                dropped = dropped
            )
            usageCount = usages.usageCount
            usagesTruncated = usages.isFull
            topUsages = usages.topUsages
            // The same entries as the notes of ide_find_usages; the search stops at MAX_USAGE_COUNT usages.
            notes = (listOfNotNull(SkippedBasesNote.build(skippedBases.map(FindUsagesTool::declarationName))) +
                DroppedUsagesNote.build(dropped, cut = usagesTruncated)).ifEmpty { null }
        } catch (e: ProcessCanceledException) {
            throw e
        } catch (e: LinkageError) {
            LOG.warn("explain_symbol usages facet failed for ${target.javaClass.name}", e)
            warnings += "Usages facet failed: ${FindUsagesTool.searchInfrastructureErrorMessage(e)}"
        } catch (e: Exception) {
            LOG.warn("explain_symbol usages facet failed for ${target.javaClass.name}", e)
            warnings += "Usages facet failed: ${e.message}"
        }

        val declarationRange = target.textRange
        return Frontend(SymbolExplanation(
            result = ExplainSymbolResult(
                symbol = definition,
                signature = signature,
                documentation = documentation,
                documentationTruncated = documentationTruncated,
                supers = supers,
                implementations = implementations,
                implementationsTruncated = implementationsTruncated,
                usageCount = usageCount,
                usagesTruncated = usagesTruncated,
                topUsages = topUsages,
                notes = notes,
            ),
            warnings = warnings,
            declarationFile = targetFile,
            declarationStartLine = declarationRange?.let { document.getLineNumber(it.startOffset) + 1 },
            declarationEndLine = declarationRange?.let {
                document.getLineNumber(it.endOffset.coerceAtMost(document.textLength)) + 1
            },
        ))
    }
}
