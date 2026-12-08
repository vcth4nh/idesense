package com.github.vcth4nh.idesense.tools.navigation

import com.github.vcth4nh.idesense.constants.ErrorMessages
import com.github.vcth4nh.idesense.constants.ParamNames
import com.github.vcth4nh.idesense.constants.ToolNames
import com.github.vcth4nh.idesense.exceptions.IndexNotReadyException
import com.github.vcth4nh.idesense.exceptions.SearchCancelledException
import com.github.vcth4nh.idesense.handlers.DEEP_EXCLUDED_SEGMENTS
import com.github.vcth4nh.idesense.handlers.ROOT_ONLY_EXCLUDED_PREFIXES
import com.github.vcth4nh.idesense.handlers.createFilteredScope
import com.github.vcth4nh.idesense.server.PaginationService
import com.github.vcth4nh.idesense.server.ProjectResolver
import com.github.vcth4nh.idesense.server.models.ToolCallResult
import com.github.vcth4nh.idesense.tools.AbstractMcpTool
import com.github.vcth4nh.idesense.tools.models.SearchTextResult
import com.github.vcth4nh.idesense.tools.models.TextMatch
import com.github.vcth4nh.idesense.tools.navigation.hierarchy.rethrowIfCancellation
import com.github.vcth4nh.idesense.tools.schema.SchemaBuilder
import com.github.vcth4nh.idesense.util.LinePreview
import com.intellij.find.FindManager
import com.intellij.find.FindModel
import com.intellij.find.impl.FindInProjectUtil
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.progress.util.ProgressIndicatorBase
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.util.PsiModificationTracker
import com.intellij.usageView.UsageInfo
import com.intellij.usages.FindUsagesProcessPresentation
import com.intellij.usages.UsageViewPresentation
import com.intellij.util.Processor
import java.util.NavigableMap
import java.util.TreeMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive

/**
 * Text search with the engine of Find in Files, with "Words" on and "Match case" as the
 * `caseSensitive` value of the call (#374).
 *
 * Supports context filtering: search only in code, comments, or string literals.
 */
@Suppress("unused")
class SearchTextTool : AbstractMcpTool() {

    companion object {
        private const val DEFAULT_PAGE_SIZE = 100
        private const val MAX_PAGE_SIZE = PaginationService.MAX_PAGE_SIZE

        /** The error of a search that the IDE cancelled before its end. */
        internal const val SEARCH_CANCELLED =
            "The IDE cancelled the search before its end, so the result has no list of matches. Try again later."

        /**
         * The `context` filter: the set of the Find in Files filter of the value (#144). A match
         * in both sets is in the result of "comments" and of "strings", as in the IDE. Another
         * value keeps each match. A membership is a pass of the matcher over the file, so the
         * filter reads only the sets that the value needs.
         */
        internal fun keepsMatch(context: String, inComments: () -> Boolean, inStrings: () -> Boolean): Boolean =
            when (context.lowercase()) {
                "comments" -> inComments()
                "strings" -> inStrings()
                "code" -> !inComments() && !inStrings()
                else -> true
            }

        /**
         * The `contextType` label, COMMENT first (#144), so the strings set is read only for a
         * match outside the comments set. A Python docstring is in both sets, and COMMENT is its
         * group in the Find tool window. That group reads only the highlighting
         * (`ChunkExtractor.deriveUsageTypeFromHighlighting`), and the highlighting of a docstring
         * is a doc comment.
         */
        internal fun contextLabel(inComments: () -> Boolean, inStrings: () -> Boolean): String = when {
            inComments() -> "COMMENT"
            inStrings() -> "STRING_LITERAL"
            else -> "CODE"
        }
    }

    override val name = ToolNames.SEARCH_TEXT

    override val description = """
        Search for a text across the project with the Find in Files engine of the IDE, with "Words" on
        and "Match case" as caseSensitive. The scope is "In Project" of Find in Files, but the tool
        leaves out the folders ${ROOT_ONLY_EXCLUDED_PREFIXES.joinToString()} directly below the project
        folder and the folders ${DEEP_EXCLUDED_SEGMENTS.joinToString()} at each depth. Use for quick
        literal sweeps when you don't need semantic resolution. Prefer ${ToolNames.FIND_USAGES} when you
        need semantic accuracy (aliases, overrides, generics); prefer Grep/external tools when you need
        regex or a part of a word.

        "Words": a query that starts with a word character (a Java identifier character: a letter, a
        digit, _, ${'$'} and a few more) matches only where no word character comes directly before it,
        and a query that ends with one only where none comes directly after it. A word character
        directly after a \ does not count before the query, for example the n of \n. When the first
        character of the query is no word character, the character before the match must not be the
        same character, and the same holds for the last character and the character after. So
        "->user" does not match in "-->user", "foo(" does not match in "foo((", and "request" does not
        match the "request" of "${'$'}request": search "${'$'}request" for it. A query can hold more
        than one word, for example "request->user".

        Supports context filtering: search only in code, comments, or string literals.

        Returns: file paths, 1-based line/column, context snippets, and context type (CODE,
        COMMENT, STRING_LITERAL). Paginated — pass the returned cursor for the next page. The first
        page has notes when the search skipped a file because of its size. When hasMore is true on
        that page, the notes can lack such a file, because the search stops when it has enough lines.

        Gotchas: no wildcards or regex. Requires smart mode.
    """.trimIndent()

    override val inputSchema: JsonObject = SchemaBuilder.tool()
        .projectPath()
        .stringProperty(ParamNames.QUERY, "Text to search for, as Find in Files with \"Words\" on (no wildcards or regex). Required for fresh search; ignored when cursor is provided.")
        .enumProperty(ParamNames.CONTEXT, "Where to search: \"comments\" (a comment), \"strings\" (a string literal, or text that the IDE highlights as a string, for example each line of a Markdown code fence), \"code\" (each other match, also in a file that is no program source), \"all\". Default: \"all\". A match that the IDE takes as a comment and as a string literal (a Python docstring) is in \"comments\" and in \"strings\", with contextType COMMENT.", listOf("code", "comments", "strings", "all"))
        .booleanProperty(ParamNames.CASE_SENSITIVE, "Case sensitive search. Default: true.")
        .intProperty(ParamNames.LIMIT, "Maximum results per page (deprecated, use pageSize). Default: $DEFAULT_PAGE_SIZE, max: $MAX_PAGE_SIZE.")
        .stringProperty("cursor", "Pagination cursor from a previous response. When provided, returns the next page of results. Search parameters are ignored; project_path and pageSize may still be provided.")
        .intProperty("pageSize", "Results per page. Default: $DEFAULT_PAGE_SIZE, max: $MAX_PAGE_SIZE.")
        .build()

    override suspend fun doExecute(project: Project, arguments: JsonObject): ToolCallResult {
        val cursor = arguments["cursor"]?.jsonPrimitive?.content
        if (cursor != null) {
            val pageSize = resolveExplicitPageSize(arguments, aliases = arrayOf("limit"))
            return buildPaginatedResult<TextMatch, SearchTextResult>(getPageFromCache(cursor, pageSize, project)) { items, page ->
                SearchTextResult(
                    matches = items,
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
        val contextStr = arguments[ParamNames.CONTEXT]?.jsonPrimitive?.content ?: "all"
        val caseSensitive = arguments[ParamNames.CASE_SENSITIVE]?.jsonPrimitive?.boolean ?: true
        val pageSize = resolvePageSize(arguments, DEFAULT_PAGE_SIZE, aliases = arrayOf("limit"))
        val collectLimit = maxOf(PaginationService.DEFAULT_OVERCOLLECT, pageSize)

        if (query.isBlank()) {
            return createErrorResult("Query cannot be empty")
        }

        requireSmartMode(project)

        // Before the search: a change during the search makes the pages stale.
        val psiModCount = PsiModificationTracker.getInstance(project).modificationCount
        val collected = searchText(project, query, contextStr, caseSensitive, emptySet(), collectLimit)
            ?: return createErrorResult(SEARCH_CANCELLED)
        val largeFiles = suspendingReadAction { collected.largeFiles.map { getRelativePath(project, it) } }
        val notes = LargeFilesNote.build(largeFiles)?.let(::listOf)

        val searchExtender: suspend (Set<String>, Int) -> List<PaginationService.SerializedResult> = { seenKeys, limit ->
            val more = searchText(project, query, contextStr, caseSensitive, seenKeys, limit)
                ?: throw SearchCancelledException(SEARCH_CANCELLED)
            more.matches.map(::serialized)
        }

        val serializedResults = collected.matches.map(::serialized)
        val paginationService = ApplicationManager.getApplication().getService(PaginationService::class.java)
        val cursorToken = paginationService.createCursor(
            toolName = name,
            results = serializedResults,
            seenKeys = serializedResults.map { it.key }.toSet(),
            searchExtender = searchExtender,
            psiModCount = psiModCount,
            projectBasePath = ProjectResolver.normalizePath(project.basePath ?: ""),
            metadata = mapOf("query" to query)
        )

        return buildPaginatedResult<TextMatch, SearchTextResult>(getPageFromCache(cursorToken, pageSize, project)) { items, page ->
            SearchTextResult(
                matches = items,
                query = page.metadata["query"] ?: "",
                nextCursor = page.nextCursor,
                hasMore = page.hasMore,
                totalCollected = page.totalCollected,
                offset = page.offset,
                pageSize = page.pageSize,
                stale = page.stale,
                notes = notes
            )
        }
    }

    private fun serialized(match: TextMatch) =
        PaginationService.SerializedResult(key = lineKey(match.file, match.line), data = json.encodeToJsonElement(match))

    /** The key of a row: one row for each line. */
    private fun lineKey(file: String, line: Int) = "$file:$line"

    /** The rows of one collection step, and the files that the engine skipped because of their size. */
    private class Collected(val matches: List<TextMatch>, val largeFiles: Collection<VirtualFile>)

    /**
     * One collection step: at most [limit] rows, one for each line that is not in [seenKeys], at
     * the first match of the line that the [context] filter keeps. The rows are sorted by path,
     * line and column. A later page comes from a new step that skips the keys of the rows before:
     * the engine cannot go on from an offset. Null when the search was cancelled before its end.
     *
     * An exception in the processor fails the step: the engine catches it, logs it and returns as
     * if the search was complete (`FindInProjectTask.findUsages`), so the processor keeps it and
     * the step throws it. For an exception that the engine catches outside the processor (in a
     * searcher, or in the read of a file), the engine gives no signal that the tool can read.
     * Dumb mode that starts during the step gives [IndexNotReadyException]: the engine reads the
     * index with no check for dumb mode.
     */
    private suspend fun searchText(
        project: Project,
        query: String,
        context: String,
        caseSensitive: Boolean,
        seenKeys: Set<String>,
        limit: Int
    ): Collected? {
        // A read action of the call: in a call with a cursor it makes the check for dumb mode.
        val (scope, dumbCount) = suspendingReadAction {
            createFilteredScope(project) to DumbService.getInstance(project).modificationTracker.modificationCount
        }
        val model = FindModel().apply {
            stringToFind = query
            isCaseSensitive = caseSensitive
            isWholeWordsOnly = true
            isMultipleFiles = true
            isProjectScope = false
            isCustomScope = true
            customScope = scope
        }
        val contexts = FindInFilesContexts(project, query, caseSensitive)
        val results = ConcurrentLinkedQueue<TextMatch>()
        val seenLines = ConcurrentHashMap.newKeySet<String>()
        val count = AtomicInteger(0)
        val failure = AtomicReference<Throwable?>(null)
        val presentation = FindUsagesProcessPresentation(UsageViewPresentation())

        // The engine calls the processor from several threads, in a read action, and the
        // occurrences of a file in their order. A processor that returns false stops the search,
        // but more calls can come: the count decides.
        val complete = findInFiles(project, model, presentation) { usage ->
            try {
                if (count.get() >= limit) return@findInFiles false
                val match = convertToTextMatch(project, usage, query.length, context, contexts, seenKeys)
                    ?: return@findInFiles true
                if (!seenLines.add(lineKey(match.file, match.line))) return@findInFiles true
                val slot = count.incrementAndGet()
                if (slot <= limit) {
                    results.add(match)
                }
                slot < limit
            } catch (e: Throwable) {
                rethrowIfCancellation(e)
                failure.compareAndSet(null, e)
                false
            }
        }
        if (DumbService.getInstance(project).modificationTracker.modificationCount != dumbCount || DumbService.isDumb(project)) {
            throw IndexNotReadyException(ErrorMessages.INDEX_NOT_READY)
        }
        failure.get()?.let { throw it }
        if (!complete) return null
        return Collected(results.sortedWith(compareBy({ it.file }, { it.line }, { it.column })), presentation.largeFiles)
    }

    /**
     * Runs the engine of Find in Files for [model] (`FindInProjectUtil.findUsages`) on a
     * background thread, with no read action, under a progress indicator that the cancellation of
     * the call cancels. False when the search was cancelled before its end: on IC-251 the engine
     * marks [presentation] and returns, from 253 it also throws the cancellation
     * (`FindInProjectTask.findUsages`).
     */
    private suspend fun findInFiles(
        project: Project,
        model: FindModel,
        presentation: FindUsagesProcessPresentation,
        processor: Processor<UsageInfo>
    ): Boolean = coroutineScope {
        val indicator = ProgressIndicatorBase()
        val cancelSearch = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                indicator.cancel()
            }
        }
        try {
            withContext(Dispatchers.Default) {
                try {
                    FindInProjectUtil.findUsages(model, project, indicator, presentation, emptySet(), processor)
                    !presentation.isCanceled
                } catch (e: CancellationException) {
                    // A cancelled call ends here with its cancellation.
                    ensureActive()
                    false
                }
            }
        } finally {
            cancelSearch.cancel()
        }
    }

    /**
     * Converts one occurrence of the engine to a match. Line, column, context and the context type
     * come from the start of the occurrence in the document of its file. Null when the line is in
     * [seenKeys], before the preview and the context sets, or when the [context] filter does not
     * keep the occurrence.
     */
    private fun convertToTextMatch(
        project: Project,
        usage: UsageInfo,
        length: Int,
        context: String,
        contexts: FindInFilesContexts,
        seenKeys: Set<String>
    ): TextMatch? {
        val virtualFile = usage.virtualFile ?: return null
        val occurrence = usage.segment?.startOffset ?: return null
        val document = FileDocumentManager.getInstance().getDocument(virtualFile) ?: return null
        if (occurrence > document.textLength) return null
        val lineNumber = document.getLineNumber(occurrence)
        val columnNumber = occurrence - document.getLineStartOffset(lineNumber)
        val path = getRelativePath(project, virtualFile)
        if (lineKey(path, lineNumber + 1) in seenKeys) return null

        val text = document.charsSequence
        val inComments = { contexts.inComments(virtualFile, text, occurrence) }
        val inStrings = { contexts.inStrings(virtualFile, text, occurrence) }

        if (!keepsMatch(context, inComments, inStrings)) {
            return null
        }

        return TextMatch(
            file = path,
            line = lineNumber + 1,
            column = columnNumber + 1,
            context = LinePreview.ofLine(document, lineNumber, columnNumber, length),
            contextType = contextLabel(inComments, inStrings)
        )
    }
}

/**
 * The memberships of an occurrence in the sets of the Find in Files filters, from the per-file
 * matcher of Find in Files ([FindManager.findString] with a [FindModel.SearchContext], as
 * `FindInProjectUtil` calls it) (#144). "In Comments" and "In String Literals" are two runs of the
 * matcher. "Except Comments and String Literals" keeps each occurrence outside the ranges of these
 * two runs (`FindExceptCommentsOrLiteralsData`). The filter and the label are
 * [SearchTextTool.keepsMatch] and [SearchTextTool.contextLabel].
 *
 * The matcher walks the highlighting lexer of the file. One run for each of the two contexts
 * finds all occurrences of a file, and its ranges hold for each match of the file. A run starts
 * at the first read of its set in the file.
 */
private class FindInFilesContexts(project: Project, word: String, caseSensitive: Boolean) {
    private val findManager = FindManager.getInstance(project)
    private val comments = model(word, caseSensitive, FindModel.SearchContext.IN_COMMENTS)
    private val strings = model(word, caseSensitive, FindModel.SearchContext.IN_STRING_LITERALS)
    private val commentRanges = ConcurrentHashMap<VirtualFile, NavigableMap<Int, Int>>()
    private val stringRanges = ConcurrentHashMap<VirtualFile, NavigableMap<Int, Int>>()

    /** In the set of "In Comments". */
    fun inComments(file: VirtualFile, text: CharSequence, occurrence: Int): Boolean =
        covers(commentRanges.getOrPut(file) { ranges(text, comments, file) }, occurrence)

    /** In the set of "In String Literals". */
    fun inStrings(file: VirtualFile, text: CharSequence, occurrence: Int): Boolean =
        covers(stringRanges.getOrPut(file) { ranges(text, strings, file) }, occurrence)

    /** The ranges, start to end, of the loop of `FindInProjectUtil.processSomeOccurrencesInFile`. */
    private fun ranges(text: CharSequence, model: FindModel, file: VirtualFile): NavigableMap<Int, Int> {
        val ranges = TreeMap<Int, Int>()
        var offset = 0
        while (offset < text.length) {
            val result = findManager.findString(text, offset, model, file)
            if (!result.isStringFound) break
            ranges[result.startOffset] = result.endOffset
            val previous = offset
            offset = result.endOffset
            if (previous == offset || offset == result.startOffset) offset++
        }
        return ranges
    }

    /**
     * The test of `FindExceptCommentsOrLiteralsData`: the range with the nearest start at or
     * before [occurrence] covers it, both ends included. So an occurrence that overlaps a run
     * occurrence is in the set, for example the second "0.0" of "0.0.0.0", which the run skips.
     */
    private fun covers(ranges: NavigableMap<Int, Int>, occurrence: Int): Boolean =
        ranges.floorEntry(occurrence)?.let { occurrence <= it.value } == true

    private companion object {
        // No "Words" option: the search already gave the occurrence, and the label is the token
        // class of the occurrence.
        fun model(word: String, caseSensitive: Boolean, context: FindModel.SearchContext) = FindModel().apply {
            stringToFind = word
            isCaseSensitive = caseSensitive
            searchContext = context
        }
    }
}
