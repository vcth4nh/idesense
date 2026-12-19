package com.github.vcth4nh.idesense.tools.navigation

import com.github.vcth4nh.idesense.constants.ErrorMessages
import com.github.vcth4nh.idesense.constants.ParamNames
import com.github.vcth4nh.idesense.constants.SchemaConstants
import com.github.vcth4nh.idesense.constants.ToolNames
import com.github.vcth4nh.idesense.server.McpErrors
import com.github.vcth4nh.idesense.server.models.ToolCallResult
import com.github.vcth4nh.idesense.tools.AbstractMcpTool
import com.github.vcth4nh.idesense.tools.SymbolAnchor
import com.github.vcth4nh.idesense.tools.SymbolAnchorResolver
import com.github.vcth4nh.idesense.tools.SymbolResolution
import com.github.vcth4nh.idesense.tools.models.DataFlowResult
import com.github.vcth4nh.idesense.tools.models.SymbolCandidatesResult
import com.github.vcth4nh.idesense.tools.navigation.dataflow.SliceProviders
import com.github.vcth4nh.idesense.tools.navigation.dataflow.SliceTreeWalker
import com.github.vcth4nh.idesense.tools.navigation.dataflow.SliceTruncation
import com.github.vcth4nh.idesense.tools.navigation.dataflow.SliceWalkLimits
import com.github.vcth4nh.idesense.tools.schema.SchemaBuilder
import com.github.vcth4nh.idesense.util.PsiUtils
import com.intellij.analysis.AnalysisScope
import com.intellij.codeInsight.TargetElementUtil
import com.intellij.openapi.editor.Document
import com.intellij.openapi.module.ModuleUtilCore
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.slicer.SliceAnalysisParams
import com.intellij.slicer.SliceFilterParseException
import com.intellij.slicer.SliceLanguageSupportProvider
import com.intellij.slicer.SliceUsage
import com.intellij.util.concurrency.annotations.RequiresReadLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive

/**
 * The data flow to or from a value: the tree of the IDE's "Analyze Data Flow to Here" and
 * "Analyze Data Flow from Here" (the slicer). The target is the element that the IDE action takes
 * at the caret (`SliceHandler.getExpressionAtCaret`); the tree comes from [SliceTreeWalker].
 */
class DataFlowTool : AbstractMcpTool() {

    override val name = ToolNames.DATA_FLOW

    override val readOnly = true

    // Computed on each read: a language plugin that loads later adds its language.
    override val description: String
        get() = """
            Trace the data flow of a value, as the IDE's "Analyze Data Flow to Here" and "Analyze
            Data Flow from Here" do. direction=to_here gives where the value at the anchor can come
            from: the assignments, call arguments and return values that flow into it, and their
            sources in turn. direction=from_here gives where the value goes: the variables,
            parameters and return values that receive it, and the method calls and field accesses
            on it (showDereferences). Use over chains of ide_find_usages calls to follow a value
            through assignments and calls.

            Anchor on a field, a variable or a method by name (symbol), or on the position (file +
            line + column) of an expression, a variable, a method parameter or a method. Java and
            Kotlin take a method, and it stands for its return value: from_here gives where that
            value goes. With to_here, a Kotlin function gives the values that it returns, but a
            Java method gives the method row alone; for Java, anchor on the returned expression
            instead. Groovy and PHP take no method.

            Returns: a tree of rows; root is the analysed element. Each row has file, line, column,
            text (the source line and its location, e.g. "l = d; in X.set(String)"), expression
            (the part of the line that holds the value), remark (a short explanation of the row
            from the IDE, e.g. "Variable dereferenced") and children. Two marks: duplicate=true
            means that another row with the same file, line and column holds the children of the
            row (the first such row in breadth-first order, which can come later in the result);
            truncated=true means that the children of the row are not computed, or only some of
            them are in the result.
            notes give the counts of the marked rows.

            Limits: at most maxNodes rows (default $DEFAULT_MAX_NODES, at most $MAX_NODES_LIMIT),
            filled breadth first; no depth limit unless maxDepth; the analysis stops after
            ${WALK_TIME_BUDGET_MS / 1000} seconds and returns the rows that it has.

            Gotchas: requires smart mode. A file of a language with no analysis gives an error.
            Languages with the analysis in this IDE: ${languageList()}.
        """.trimIndent()

    override val inputSchema: JsonObject = SchemaBuilder.tool()
        .projectPath()
        .stringProperty(
            ParamNames.SYMBOL,
            "Name or qualified name of a field, a variable or a method (e.g. \"demo.Holder#value\"). Java and Kotlin take a method, and it stands for its return value: from_here gives where that value goes; with to_here, a Kotlin function gives the values that it returns, but a Java method gives the method row alone, so for Java anchor on the returned expression instead. Groovy and PHP take no method. " +
                "${SchemaConstants.DESC_JAVA_OVERLOAD} A local variable or a method parameter needs file/line/column. Mutually exclusive with file/line/column."
        )
        .file(required = false, description = "Project-relative file path, or a dependency/library absolute path or jar:// URL previously returned by the plugin. Use with line and column on an expression, a variable, a method parameter or a method (Java, Kotlin); mutually exclusive with symbol.")
        .lineAndColumn(required = false)
        .enumProperty(
            ParamNames.DIRECTION,
            "'$TO_HERE': where the value at the anchor can come from (the IDE's Analyze Data Flow to Here). '$FROM_HERE': where the value goes (Analyze Data Flow from Here).",
            listOf(TO_HERE, FROM_HERE),
            required = true
        )
        .enumProperty(
            ParamNames.SCOPE,
            "Where to look for the flow. Default: $SCOPE_PROJECT (the whole project). $SCOPE_MODULE: the module of the element. $SCOPE_FILE: the file of the element.",
            SCOPES
        )
        .booleanProperty(ParamNames.INCLUDE_TESTS, "Also look in test sources (default: true).")
        .booleanProperty(
            ParamNames.SHOW_DEREFERENCES,
            "Only with direction '$FROM_HERE': also list the method calls and field accesses on the value (default: true)."
        )
        .stringProperty(
            ParamNames.FILTER,
            "Only with direction '$TO_HERE': keep only the flows of values that match, e.g. null, !null, >=0, an enum constant or a constant expression. The language of the element must support it."
        )
        .intProperty(ParamNames.MAX_DEPTH, "The number of levels of rows below the root (default: no limit; minimum 1).")
        .intProperty(ParamNames.MAX_NODES, "The most rows in the result (default: $DEFAULT_MAX_NODES, at most $MAX_NODES_LIMIT).")
        .build()

    companion object {
        const val DEFAULT_MAX_NODES = 200
        const val MAX_NODES_LIMIT = 1000

        /**
         * The walk stops after this time and gives the rows that it has. The time is below the 60 second
         * request limit that Claude Code has by default, so that the rows of a stopped walk reach the caller (#450).
         */
        const val WALK_TIME_BUDGET_MS = 45_000L

        private const val TO_HERE = "to_here"
        private const val FROM_HERE = "from_here"
        private const val SCOPE_PROJECT = "project"
        private const val SCOPE_MODULE = "module"
        private const val SCOPE_FILE = "file"
        private val SCOPES = listOf(SCOPE_PROJECT, SCOPE_MODULE, SCOPE_FILE)

        /** The notes of a result: the truncated rows, the duplicate rows, and an index update during the walk. */
        internal fun notes(
            truncatedRows: Map<SliceTruncation, Int>,
            duplicateRows: Int,
            maxNodes: Int,
            maxDepth: Int?,
            indexChanged: Boolean,
        ): List<String>? {
            val notes = mutableListOf<String>()
            val truncated = truncatedRows.values.sum()
            if (truncated > 0) {
                val atRow = "call the tool at the file, line and column of the row"
                val raiseNodes = if (maxNodes < MAX_NODES_LIMIT) "raise ${ParamNames.MAX_NODES} (at most $MAX_NODES_LIMIT) or " else ""
                // The count of each reason, and the advice for it (none for a failed analysis).
                val reasons = listOfNotNull(
                    truncatedRows[SliceTruncation.NODE_BUDGET]?.let {
                        "$it after the limit ${ParamNames.MAX_NODES}=$maxNodes" to
                            "For a row after the limit ${ParamNames.MAX_NODES}, $raiseNodes$atRow."
                    },
                    truncatedRows[SliceTruncation.DEPTH]?.let {
                        "$it at ${ParamNames.MAX_DEPTH}=$maxDepth" to
                            "For a row at ${ParamNames.MAX_DEPTH}, raise ${ParamNames.MAX_DEPTH} or omit it."
                    },
                    truncatedRows[SliceTruncation.TIME]?.let {
                        "$it after the time limit of ${WALK_TIME_BUDGET_MS / 1000} seconds" to "For a row after the time limit, $atRow."
                    },
                    truncatedRows[SliceTruncation.FAILED]?.let { "$it where the analysis failed" to null },
                )
                val counts = "${rowsHave(truncated)} truncated=true: the children are not computed, or only some of them are in " +
                    "the result (${reasons.joinToString(", ") { it.first }})."
                notes += (listOf(counts) + reasons.mapNotNull { it.second }).joinToString(" ")
            }
            if (duplicateRows > 0) {
                notes += "${rowsHave(duplicateRows)} duplicate=true: another row with the same file, line and column holds the " +
                    "children (the first such row in breadth-first order, which can come later in the result)."
            }
            if (indexChanged) {
                notes += "The IDE updated its index during the analysis, so rows can be missing. Call the tool again."
            }
            return notes.ifEmpty { null }
        }

        private fun rowsHave(count: Int): String = if (count == 1) "$count row has" else "$count rows have"
    }

    /** The display names of the languages that have the data-flow analysis in this IDE, sorted. */
    internal fun sliceLanguages(): List<String> = SliceProviders.languageNames()

    private fun languageList(): String = sliceLanguages().joinToString(", ").ifEmpty { "none" }

    /** The root usage, and the count of the index state when the target step ended in smart mode. */
    private class Analysis(val rootUsage: SliceUsage, val indexStamp: Long)

    /** The value of a step, or the result of the call when the step ends the call. */
    private sealed interface Outcome<out T> {
        class Done<T>(val value: T) : Outcome<T>
        class Failed(val result: ToolCallResult) : Outcome<Nothing>
    }

    override suspend fun doExecute(project: Project, arguments: JsonObject): ToolCallResult {
        val anchor = SymbolAnchor.parse(arguments)
        if (anchor is SymbolAnchor.Invalid) return invalidArguments(anchor.message)
        val direction = arguments[ParamNames.DIRECTION]?.jsonPrimitive?.content
            ?: return createMissingRequiredParamError(ParamNames.DIRECTION)
        val dataFlowToThis = when (direction) {
            TO_HERE -> true
            FROM_HERE -> false
            else -> return invalidArguments("'${ParamNames.DIRECTION}' must be '$TO_HERE' or '$FROM_HERE'.")
        }
        val filter = arguments[ParamNames.FILTER]?.jsonPrimitive?.contentOrNull
        if (filter != null && !dataFlowToThis) {
            return invalidArguments("'${ParamNames.FILTER}' needs direction '$TO_HERE'.")
        }
        val showDereferences = arguments[ParamNames.SHOW_DEREFERENCES]?.jsonPrimitive?.boolean
        if (showDereferences != null && dataFlowToThis) {
            return invalidArguments("'${ParamNames.SHOW_DEREFERENCES}' needs direction '$FROM_HERE'.")
        }
        val maxDepth = arguments[ParamNames.MAX_DEPTH]?.jsonPrimitive?.int
        if (maxDepth != null && maxDepth < 1) {
            return invalidArguments("'${ParamNames.MAX_DEPTH}' must be at least 1.")
        }
        val maxNodes = arguments[ParamNames.MAX_NODES]?.jsonPrimitive?.int ?: DEFAULT_MAX_NODES
        if (maxNodes !in 1..MAX_NODES_LIMIT) {
            return invalidArguments("'${ParamNames.MAX_NODES}' must be from 1 to $MAX_NODES_LIMIT.")
        }
        val scope = arguments[ParamNames.SCOPE]?.jsonPrimitive?.content ?: SCOPE_PROJECT
        if (scope !in SCOPES) return createInvalidScopeError(arguments[ParamNames.SCOPE], SCOPES)
        val includeTests = arguments[ParamNames.INCLUDE_TESTS]?.jsonPrimitive?.boolean ?: true

        requireSmartMode(project)

        val target: Outcome<Analysis> = suspendingReadAction {
            ProgressManager.checkCanceled()
            val found = when (anchor) {
                is SymbolAnchor.BySymbol -> elementForSymbol(project, anchor.symbol, dataFlowToThis)
                is SymbolAnchor.ByPosition -> elementAtPosition(project, arguments, anchor, dataFlowToThis)
                is SymbolAnchor.Invalid -> error("unreachable: Invalid anchor handled above")
            }
            val (element, provider) = when (found) {
                is Outcome.Failed -> return@suspendingReadAction found
                is Outcome.Done -> found.value
            }
            val analysisScope = when (scope) {
                SCOPE_MODULE -> AnalysisScope(
                    ModuleUtilCore.findModuleForPsiElement(element)
                        ?: return@suspendingReadAction Outcome.Failed(
                            createErrorResult("The element has no module; use scope '$SCOPE_PROJECT' or '$SCOPE_FILE'.")
                        )
                )
                SCOPE_FILE -> AnalysisScope(element.containingFile)
                else -> AnalysisScope(project)
            }
            analysisScope.setIncludeTestSource(includeTests)
            val params = SliceAnalysisParams().also {
                it.dataFlowToThis = dataFlowToThis
                it.showInstanceDereferences = showDereferences ?: true
                it.scope = analysisScope
            }
            // The IDE trims the filter text and takes an empty text as no filter.
            val filterText = filter?.trim().orEmpty()
            if (filterText.isNotEmpty()) {
                if (!provider.supportValueFilters(element)) {
                    return@suspendingReadAction Outcome.Failed(
                        createErrorResult("The data-flow analysis of ${element.containingFile.language.displayName} takes no value filter.")
                    )
                }
                params.valueFilter = try {
                    provider.parseFilter(element, filterText)
                } catch (e: SliceFilterParseException) {
                    return@suspendingReadAction Outcome.Failed(createErrorResult("Invalid filter '$filter': ${e.message}"))
                }
            }
            val rootUsage = provider.createRootUsage(element, params)
            // The last step of the smart read action: here the IDE is in smart mode.
            Outcome.Done(Analysis(rootUsage, DumbService.getInstance(project).modificationTracker.modificationCount))
        }
        val analysis = when (target) {
            is Outcome.Failed -> return target.result
            is Outcome.Done -> target.value
        }

        // A search in dumb mode drops results with no signal (the platform query skips the
        // searcher), so a change of the index state since the target step, or dumb mode at the
        // end of the walk, gets a note.
        val walk = SliceTreeWalker.walk(project, analysis.rootUsage, SliceWalkLimits(maxNodes, maxDepth, WALK_TIME_BUDGET_MS))
        val indexChanged = DumbService.getInstance(project).modificationTracker.modificationCount != analysis.indexStamp ||
            DumbService.isDumb(project)

        return createJsonResult(
            DataFlowResult(
                direction = direction,
                root = walk.root,
                nodeCount = walk.nodeCount,
                truncated = walk.truncatedRows.values.sum() > 0,
                notes = notes(walk.truncatedRows, walk.duplicateRows, maxNodes, maxDepth, indexChanged),
            )
        )
    }

    /** The element to analyse and the provider of its file language. */
    private data class Element(val element: PsiElement, val provider: SliceLanguageSupportProvider)

    /** The element of the IDE action at the position (see [elementAtOffset]). */
    @RequiresReadLock
    private fun elementAtPosition(
        project: Project,
        arguments: JsonObject,
        anchor: SymbolAnchor.ByPosition,
        dataFlowToThis: Boolean,
    ): Outcome<Element> {
        val leaf = resolveElementFromArguments(project, arguments, allowLibraryFilesForPosition = true).getOrElse {
            return Outcome.Failed(createErrorResult(it.message ?: ErrorMessages.COULD_NOT_RESOLVE_SYMBOL))
        }
        val file = leaf.containingFile
        noLanguageSupportMessage(file)?.let { return Outcome.Failed(createErrorResult(it)) }
        val provider = providerOf(file) ?: return noProviderError(file)
        val document = PsiDocumentManager.getInstance(project).getDocument(file)
        val noTarget = {
            Outcome.Failed(
                createErrorResult(
                    "Cannot find a value to analyze at this position. Give the position of an expression, a variable or a method parameter." +
                        // A named element of the hint passes the test of the position at its first column.
                        caretHint(leaf, arguments) {
                            document != null && elementAtOffset(file, document, it.textRange.startOffset, provider, dataFlowToThis) != null
                        }
                )
            )
        }
        if (document == null) return noTarget()
        val offset = getOffset(document, anchor.line, anchor.column) ?: return noTarget()
        val element = elementAtOffset(file, document, offset, provider, dataFlowToThis) ?: return noTarget()
        return Outcome.Done(Element(element, provider))
    }

    /**
     * The element of the IDE action with the caret at [offset], as `SliceHandler.getExpressionAtCaret`:
     * the offset adjusted as for a caret (`TargetElementUtil.adjustOffset`), no element at offset 0,
     * the element that [provider] takes there, and only a physical one.
     */
    private fun elementAtOffset(
        file: PsiFile,
        document: Document,
        offset: Int,
        provider: SliceLanguageSupportProvider,
        dataFlowToThis: Boolean,
    ): PsiElement? {
        val adjusted = TargetElementUtil.adjustOffset(file, document, offset)
        if (adjusted == 0) return null
        val atCaret = file.findElementAt(adjusted) ?: return null
        return analyzedElement(provider, atCaret, dataFlowToThis)
    }

    /** The element of the IDE action with the caret on the name of the declaration of [symbol]. */
    @RequiresReadLock
    private fun elementForSymbol(project: Project, symbol: String, dataFlowToThis: Boolean): Outcome<Element> {
        val declaration = when (val resolution = SymbolAnchorResolver.resolve(project, symbol)) {
            is SymbolResolution.Resolved -> resolution.element
            is SymbolResolution.Ambiguous -> return Outcome.Failed(
                createJsonResult(
                    SymbolCandidatesResult(
                        candidates = resolution.candidates,
                        message = resolution.message(symbol),
                    )
                )
            )
            is SymbolResolution.SearchLocation -> return Outcome.Failed(createErrorResult(ErrorMessages.noLanguageSupport(name, resolution.language)))
            SymbolResolution.NotFound -> return Outcome.Failed(
                createErrorResult(ErrorMessages.symbolNotFound(symbol))
            )
        }
        val noTarget = Outcome.Failed(createErrorResult("Cannot find a value to analyze for symbol '$symbol'."))
        val file = declaration.containingFile ?: return noTarget
        val provider = providerOf(file) ?: return noProviderError(file)
        val atName = file.findElementAt(PsiUtils.identifierOffset(declaration)) ?: return noTarget
        val element = analyzedElement(provider, atName, dataFlowToThis) ?: return noTarget
        return Outcome.Done(Element(element, provider))
    }

    private fun providerOf(file: PsiFile): SliceLanguageSupportProvider? = SliceProviders.forLanguage(file.language)

    private fun noProviderError(file: PsiFile) = Outcome.Failed(
        createErrorResult("No data-flow analysis for ${file.language.displayName} in this IDE. The IDE has it for: ${languageList()}.")
    )

    private fun analyzedElement(provider: SliceLanguageSupportProvider, atCaret: PsiElement, dataFlowToThis: Boolean): PsiElement? =
        provider.getExpressionAtCaret(atCaret, dataFlowToThis)?.takeIf { it.isPhysical }

    private fun invalidArguments(message: String): ToolCallResult =
        createStructuredErrorResult(McpErrors.generic("invalid_arguments", message))
}
