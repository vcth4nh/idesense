package com.github.vcth4nh.idesense.tools.navigation

import com.github.vcth4nh.idesense.constants.ErrorMessages
import com.github.vcth4nh.idesense.exceptions.IndexNotReadyException
import com.github.vcth4nh.idesense.exceptions.McpException
import com.github.vcth4nh.idesense.handlers.createFilteredScope
import com.github.vcth4nh.idesense.server.McpErrors
import com.github.vcth4nh.idesense.server.PaginationService
import com.github.vcth4nh.idesense.server.models.ContentBlock
import com.github.vcth4nh.idesense.server.models.ToolCallResult
import com.github.vcth4nh.idesense.server.transport.KtorMcpServer
import com.github.vcth4nh.idesense.tools.models.SearchTextResult
import com.intellij.find.FindInProjectSearchEngine
import com.intellij.find.FindManager
import com.intellij.find.FindModel
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.extensions.LoadingOrder
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileTypes.ExtensionFileNameMatcher
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.fileTypes.PlainTextLanguage
import com.intellij.openapi.fileTypes.SyntaxHighlighter
import com.intellij.openapi.fileTypes.SyntaxHighlighterFactory
import com.intellij.openapi.fileTypes.impl.FileTypeManagerImpl
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.roots.libraries.Library
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.limits.ExtensionSizeLimitInfo
import com.intellij.openapi.vfs.limits.FileSizeLimit
import com.intellij.testFramework.DumbModeTestUtils
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import java.nio.file.Files
import java.nio.file.Path
import java.util.EnumSet
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.swing.Icon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * `ide_search_text` gives the lines of Find in Files with "Words" on and "Match case" as the
 * `caseSensitive` value (#374): one row for each line, at the first match of the line.
 */
class SearchTextToolFindInFilesTest : BasePlatformTestCase() {

    private val json = Json { ignoreUnknownKeys = true }
    private val addedContentRoots = mutableListOf<VirtualFile>()
    private val createdPaths = mutableListOf<Path>()

    override fun tearDown() {
        try {
            addedContentRoots.forEach { PsiTestUtil.removeContentEntry(module, it) }
            createdPaths.forEach { it.toFile().deleteRecursively() }
            LocalFileSystem.getInstance().refreshNioFiles(createdPaths)
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    private class Answer(val isError: Boolean, val text: String)

    private fun answer(arguments: JsonObject): Answer = runBlocking {
        val result = SearchTextTool().execute(project, arguments)
        Answer(result.isError, (result.content.first() as ContentBlock.Text).text)
    }

    /** The result of the call, or the exception that leaves it (the JSON-RPC handler maps it). */
    private fun outcome(arguments: JsonObject): Result<ToolCallResult> =
        runCatching { runBlocking { SearchTextTool().execute(project, arguments) } }

    /** The call off the EDT, as the server makes it, while the EDT dispatches its events. */
    private fun outcomeOffEdt(arguments: JsonObject): Result<ToolCallResult> {
        val future = ApplicationManager.getApplication().executeOnPooledThread<Result<ToolCallResult>> {
            runCatching { runBlocking { KtorMcpServer.runWithIdeModality { SearchTextTool().execute(project, arguments) } } }
        }
        PlatformTestUtil.waitWithEventsDispatching("The call did not end", { future.isDone }, 60)
        return future.get()
    }

    private fun describe(outcome: Result<ToolCallResult>): String =
        outcome.getOrNull()?.let { (it.content.first() as ContentBlock.Text).text } ?: outcome.exceptionOrNull().toString()

    private fun call(arguments: JsonObject): SearchTextResult {
        val answer = answer(arguments)
        assertFalse("The search must succeed: ${answer.text}", answer.isError)
        return json.decodeFromString<SearchTextResult>(answer.text)
    }

    private fun arguments(query: String, caseSensitive: Boolean = true, context: String? = null) = buildJsonObject {
        put("query", query)
        if (!caseSensitive) put("caseSensitive", false)
        if (context != null) put("context", context)
        put("pageSize", PaginationService.MAX_PAGE_SIZE)
    }

    /** The rows of the tool as `file name:line:column`, sorted. */
    private fun rows(query: String, caseSensitive: Boolean = true, context: String? = null): List<String> =
        call(arguments(query, caseSensitive, context)).matches
            .map { "${it.file.substringAfterLast('/')}:${it.line}:${it.column}" }
            .sorted()

    private val filterOfContext = mapOf(
        null to FindModel.SearchContext.ANY,
        "code" to FindModel.SearchContext.EXCEPT_COMMENTS_AND_STRING_LITERALS,
        "comments" to FindModel.SearchContext.IN_COMMENTS,
        "strings" to FindModel.SearchContext.IN_STRING_LITERALS,
    )

    /**
     * The rows of the per-file matcher of Find in Files ([FindManager.findString], the loop of
     * `FindInProjectUtil.processSomeOccurrencesInFile`) with "Words", [caseSensitive] and the
     * filter of [context], over each file of the scope of the tool: the first match of each line,
     * as `file name:line:column`, sorted.
     */
    private fun findInFilesRows(query: String, caseSensitive: Boolean = true, context: String? = null): List<String> =
        ReadAction.compute<List<String>, RuntimeException> {
            val findManager = FindManager.getInstance(project)
            val model = FindModel().apply {
                stringToFind = query
                isCaseSensitive = caseSensitive
                isWholeWordsOnly = true
                searchContext = filterOfContext.getValue(context)
            }
            val scope = createFilteredScope(project)
            val firstColumnOfLine = mutableMapOf<String, Int>()
            ProjectFileIndex.getInstance(project).iterateContent { file ->
                val document = if (file.isDirectory || !scope.contains(file)) null else FileDocumentManager.getInstance().getDocument(file)
                if (document != null) {
                    val text = document.charsSequence
                    var offset = 0
                    while (offset < text.length) {
                        val result = findManager.findString(text, offset, model, file)
                        if (!result.isStringFound) break
                        val line = document.getLineNumber(result.startOffset)
                        val column = result.startOffset - document.getLineStartOffset(line) + 1
                        firstColumnOfLine.merge("${file.name}:${line + 1}", column, ::minOf)
                        val previous = offset
                        offset = result.endOffset
                        if (previous == offset || offset == result.startOffset) offset++
                    }
                }
                true
            }
            firstColumnOfLine.map { (line, column) -> "$line:$column" }.sorted()
        }

    private fun addTemplateSamples() {
        myFixture.addFileToProject(
            "Greeting.kt",
            """
            fun greet(name: String) = "Hi ${'$'}name and ${'$'}{name}!"
            val other = "plain name"
            """.trimIndent()
        )
        myFixture.addFileToProject("Only.kt", "val zorbkt = 1\nval t = \"x \$zorbkt\"\nval u = \"\${zorbkt}\"\n")
    }

    private fun addEscapeSamples() {
        myFixture.addFileToProject(
            "Escapes.java",
            """
            class Escapes {
                String a = "x\nzorbword";
                String b = "x\tzorbword y";
                String c = "zorbword";
                String d = "${'$'}zorbword";
                int zorbword = 1;
                String e = "\\zorbword";
                // zorbword in a comment, and \nzorbword after a backslash
            }
            """.trimIndent()
        )
        myFixture.addFileToProject(
            "notes.txt",
            """
            call zorbreq->zorbuser now
            call ${'$'}zorbreq->zorbuser now
            ZorbWord upper
            zorbword lower
            ${'$'}zorbword dollar
            """.trimIndent()
        )
        myFixture.addFileToProject("OnlyEscape.java", "class OnlyEscape {\n    String a = \"x\\nzorbonly\";\n}\n")
        myFixture.addFileToProject("short.txt", "a zq b\nzqx\n")
    }

    // "Words" takes `$` as a word character, as Java identifiers do: `name` does not match the
    // `name` of `$name`, and `$name` matches it.
    fun testADollarQueryFindsTheTemplateVariableAndTheWordQueryDoesNot() {
        addTemplateSamples()
        IndexingTestUtil.waitUntilIndexesAreReady(project)

        assertEquals(listOf("Greeting.kt:1:11", "Greeting.kt:2:20"), rows("name"))
        assertEquals(listOf("Greeting.kt:1:31"), rows("\$name"))
        assertEquals(listOf("Only.kt:1:5", "Only.kt:3:12"), rows("zorbkt"))
        assertEquals(listOf("Only.kt:2:12"), rows("\$zorbkt"))
    }

    // A keyword of the language is text for Find in Files, as each other word. The files of other
    // test classes can also hold the keyword, so the test reads only the rows of its samples.
    fun testAKeywordIsAMatch() {
        addTemplateSamples()
        IndexingTestUtil.waitUntilIndexesAreReady(project)

        fun sampleRows(query: String) = rows(query).filter { it.startsWith("Greeting.kt:") || it.startsWith("Only.kt:") }
        assertEquals(listOf("Greeting.kt:1:1"), sampleRows("fun"))
        assertEquals(listOf("Greeting.kt:2:1", "Only.kt:1:1", "Only.kt:2:1", "Only.kt:3:1"), sampleRows("val"))
    }

    fun testAQueryOfMoreThanOneWordFollowsTheWordsRule() {
        addEscapeSamples()
        IndexingTestUtil.waitUntilIndexesAreReady(project)

        assertEquals(listOf("notes.txt:1:6"), rows("zorbreq->zorbuser"))
        assertEquals(listOf("notes.txt:2:6"), rows("\$zorbreq->zorbuser"))
        assertEquals(listOf("Escapes.java:5:17", "notes.txt:5:1"), rows("\$zorbword"))
    }

    // A word after a backslash, as in "\n", is a word for "Words" (#309).
    fun testAWordAfterABackslashIsAMatch() {
        addEscapeSamples()
        IndexingTestUtil.waitUntilIndexesAreReady(project)

        assertEquals(listOf("OnlyEscape.java:2:20"), rows("zorbonly"))
        assertEquals(
            listOf(
                "Escapes.java:2:20", "Escapes.java:3:20", "Escapes.java:4:17", "Escapes.java:6:9",
                "Escapes.java:7:19", "Escapes.java:8:8", "notes.txt:4:1",
            ),
            rows("zorbword")
        )
    }

    fun testACaseInsensitiveSearchAndAShortQuery() {
        addEscapeSamples()
        IndexingTestUtil.waitUntilIndexesAreReady(project)

        assertEquals(
            listOf(
                "Escapes.java:2:20", "Escapes.java:3:20", "Escapes.java:4:17", "Escapes.java:6:9",
                "Escapes.java:7:19", "Escapes.java:8:8", "notes.txt:3:1", "notes.txt:4:1",
            ),
            rows("zorbword", caseSensitive = false)
        )
        assertEquals(listOf("short.txt:1:3"), rows("zq"))
    }

    fun testEachContextValue() {
        addEscapeSamples()
        IndexingTestUtil.waitUntilIndexesAreReady(project)

        assertEquals(
            listOf("Escapes.java:2:20", "Escapes.java:3:20", "Escapes.java:4:17", "Escapes.java:7:19"),
            rows("zorbword", context = "strings")
        )
        assertEquals(listOf("Escapes.java:8:8"), rows("zorbword", context = "comments"))
        assertEquals(listOf("Escapes.java:6:9", "notes.txt:4:1"), rows("zorbword", context = "code"))
    }

    // A file type with no word indexer, as the dictionary file of #317.
    fun testAFileTypeWithNoWordIndexerIsSearched() {
        val type = object : FileType {
            override fun getName() = "ZzNoWordIndexer"
            override fun getDescription() = "A plain file type with no word indexer"
            override fun getDefaultExtension() = "zzt"
            override fun getIcon(): Icon? = null
            override fun isBinary() = false
        }
        val fileTypeManager = FileTypeManager.getInstance() as FileTypeManagerImpl
        ApplicationManager.getApplication().runWriteAction {
            fileTypeManager.registerFileType(
                type, listOf(ExtensionFileNameMatcher("zzt")), testRootDisposable,
                PluginManagerCore.getPlugin(PluginManagerCore.CORE_ID)!!
            )
        }
        val file = myFixture.addFileToProject("words.zzt", "alpha\nzorbdic\nbeta\n")
        IndexingTestUtil.waitUntilIndexesAreReady(project)
        assertEquals("ZzNoWordIndexer", file.virtualFile.fileType.name)

        assertEquals(listOf("words.zzt:2:1"), rows("zorbdic"))
    }

    // A Kotlin file in a content root that is no source root (#328).
    fun testAFileInNoSourceRootIsSearched() {
        val root = Files.createTempDirectory("idesense-328-").also { createdPaths.add(it) }
        Files.writeString(root.resolve("NoRootKotlin.kt"), "package p\n\nclass NoRootKotlin {\n    val zorbroot = 1\n}\n")
        Files.writeString(root.resolve("NoRootJava.java"), "package p;\n\nclass NoRootJava {\n    int zorbroot = 1;\n}\n")
        val dir = requireNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(root))
        VfsUtil.markDirtyAndRefresh(false, true, true, dir)
        if (dir !in ModuleRootManager.getInstance(module).contentRoots) {
            PsiTestUtil.addContentRoot(module, dir)
            addedContentRoots += dir
        }
        IndexingTestUtil.waitUntilIndexesAreReady(project)
        assertFalse(ReadAction.compute<Boolean, RuntimeException> {
            ProjectFileIndex.getInstance(project).isInSource(dir.findChild("NoRootKotlin.kt")!!)
        })

        assertEquals(listOf("NoRootJava.java:4:9", "NoRootKotlin.kt:4:9"), rows("zorbroot"))
    }

    // "Words" for a query that starts or ends with no word character: the character before the
    // match must not be the first character of the query, and the character after the match must
    // not be its last character (`FindManagerBase.isWholeWord`).
    fun testAQueryThatStartsOrEndsWithNoWordCharacter() {
        myFixture.addFileToProject("arrows.txt", "a->zorbarrow\n-->zorbarrow\nzorbcall(x\nzorbcall((\n")
        IndexingTestUtil.waitUntilIndexesAreReady(project)

        assertEquals(listOf("arrows.txt:1:2"), rows("->zorbarrow"))
        assertEquals(listOf("arrows.txt:3:1"), rows("zorbcall("))
        for (query in listOf("->zorbarrow", "zorbcall(")) {
            for (context in filterOfContext.keys) {
                for (caseSensitive in listOf(true, false)) {
                    assertEquals(
                        "query '$query', context '$context', caseSensitive $caseSensitive",
                        findInFilesRows(query, caseSensitive, context),
                        rows(query, caseSensitive, context)
                    )
                }
            }
        }
    }

    // A folder of the content that is also a library root and no source root, as a package folder
    // that the IDE takes as a library: "In Project" of Find in Files searches the content scope
    // (`FindInProjectUtil.getScopeFromModel`), which has the files of the folder. The project
    // scope leaves out a library file outside the source roots (`isInProjectScope`).
    fun testAFileBelowALibraryRootInTheContentIsSearched() {
        val root = Files.createTempDirectory("idesense-374-").also { createdPaths.add(it) }
        Files.createDirectories(root.resolve("zorblibrary/pkg"))
        Files.writeString(root.resolve("zorblibrary/pkg/Lib.txt"), "zorblib here\n")
        val dir = requireNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(root))
        VfsUtil.markDirtyAndRefresh(false, true, true, dir)
        PsiTestUtil.addContentRoot(module, dir)
        addedContentRoots += dir
        val file = requireNotNull(dir.findFileByRelativePath("zorblibrary/pkg/Lib.txt"))
        var library: Library? = null
        try {
            library = PsiTestUtil.addProjectLibrary(module, "library-374", listOf(file.parent.parent), emptyList())
            IndexingTestUtil.waitUntilIndexesAreReady(project)
            ReadAction.run<RuntimeException> {
                val index = ProjectFileIndex.getInstance(project)
                assertTrue("The file must be in the content", index.isInContent(file))
                assertTrue("The file must be in a library", index.isInLibrary(file))
                assertFalse("The file must be in no source root", index.isInSourceContent(file))
            }

            assertEquals(listOf("Lib.txt:1:1"), rows("zorblib"))
        } finally {
            library?.let { PsiTestUtil.removeLibrary(module, it) }
        }
    }

    // An exception in the processor of the tool, here from a broken highlighter of plain text that
    // the `context` sets read: the engine catches an exception of its processor, logs it and
    // returns as if the search was complete. The call must fail with the exception, not give the
    // rows before it as a complete result. A platform test throws at the log of an error, which
    // hides the return of the engine, so the test keeps the log from throwing.
    fun testAnExceptionInTheProcessorFailsTheCall() {
        myFixture.addFileToProject("broken.txt", "zorbbroken 1\nzorbbroken 2\n")
        IndexingTestUtil.waitUntilIndexesAreReady(project)
        val failure = IllegalStateException("A broken highlighter")
        SyntaxHighlighterFactory.getLanguageFactory().addExplicitExtension(
            PlainTextLanguage.INSTANCE,
            object : SyntaxHighlighterFactory() {
                override fun getSyntaxHighlighter(project: Project?, virtualFile: VirtualFile?): SyntaxHighlighter =
                    throw failure
            },
            testRootDisposable
        )
        val logged = mutableListOf<Throwable?>()
        var result: Result<ToolCallResult>? = null
        LoggedErrorProcessor.executeWith<Throwable>(object : LoggedErrorProcessor() {
            override fun processError(category: String, message: String, details: Array<out String>, t: Throwable?): Set<Action> {
                synchronized(logged) { logged += t }
                return EnumSet.noneOf(Action::class.java)
            }
        }) {
            result = outcome(arguments("zorbbroken"))
        }

        // The coroutines can give a copy of the exception with a recovered stack trace.
        val ended = result!!
        val error = ended.exceptionOrNull()
        assertTrue(
            "The call must fail with the exception: ${describe(ended)}; logged: $logged",
            error is IllegalStateException && error.message == failure.message
        )
    }

    /**
     * The differential test: for each sample query, each `context` value and each `caseSensitive`
     * value, the rows of the tool are the rows of the per-file matcher of Find in Files with the
     * same model over each file of the scope of the tool.
     */
    fun testTheRowsAreTheRowsOfTheFindInFilesMatcher() {
        addTemplateSamples()
        addEscapeSamples()
        IndexingTestUtil.waitUntilIndexesAreReady(project)

        val queries = listOf(
            "name", "\$name", "zorbkt", "\$zorbkt", "zorbword", "\$zorbword", "zorbreq->zorbuser",
            "\$zorbreq->zorbuser", "zorbonly", "zq",
        )
        for (query in queries) {
            for (context in filterOfContext.keys) {
                for (caseSensitive in listOf(true, false)) {
                    val expected = findInFilesRows(query, caseSensitive, context)
                    assertEquals(
                        "query '$query', context '$context', caseSensitive $caseSensitive",
                        expected,
                        rows(query, caseSensitive, context)
                    )
                }
            }
        }
        assertFalse(findInFilesRows("\$zorbword").isEmpty())
        assertFalse(findInFilesRows("zorbword", context = "comments").isEmpty())
    }

    /** A search engine of Find in Files, first in the order, whose searcher [create] gives. */
    private fun registerSearchEngine(create: (FindModel) -> FindInProjectSearchEngine.FindInProjectSearcher?) {
        FindInProjectSearchEngine.EP_NAME.point.registerExtension(
            FindInProjectSearchEngine { model, _ -> create(model) },
            LoadingOrder.FIRST,
            testRootDisposable
        )
    }

    /** A searcher that covers no file and runs [search] when the engine asks it for its files. */
    private fun searcher(search: () -> Unit) = object : FindInProjectSearchEngine.FindInProjectSearcher {
        override fun searchForOccurrences(): Collection<VirtualFile> {
            search()
            return emptyList()
        }
        override fun isReliable() = false
        override fun isCovered(file: VirtualFile) = false
    }

    private val cancellingSearcher = searcher { throw ProcessCanceledException() }

    // The engine marks the presentation as cancelled and returns (IC-251).
    fun testASearchThatTheEngineMarksAsCancelledIsAnError() {
        addEscapeSamples()
        IndexingTestUtil.waitUntilIndexesAreReady(project)
        registerSearchEngine { cancellingSearcher }

        val answer = answer(arguments("zorbword"))

        assertTrue("The search must be an error: ${answer.text}", answer.isError)
        assertTrue(answer.text, answer.text.contains("cancelled"))
    }

    // The engine throws the cancellation (since 253 after it marks the presentation).
    fun testASearchThatThrowsItsCancellationIsAnError() {
        addEscapeSamples()
        IndexingTestUtil.waitUntilIndexesAreReady(project)
        registerSearchEngine { throw ProcessCanceledException() }

        val answer = answer(arguments("zorbword"))

        assertTrue("The search must be an error: ${answer.text}", answer.isError)
        assertTrue(answer.text, answer.text.contains("cancelled"))
    }

    // The cancel of the call cancels the progress indicator of the engine, so the engine stops.
    fun testTheCancelOfTheCallStopsTheEngine() {
        addEscapeSamples()
        IndexingTestUtil.waitUntilIndexesAreReady(project)
        val started = CountDownLatch(1)
        val sawCancel = AtomicBoolean(false)
        registerSearchEngine {
            searcher {
                started.countDown()
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
                while (System.nanoTime() < deadline && !sawCancel.get()) {
                    if (ProgressManager.getGlobalProgressIndicator()?.isCanceled == true) sawCancel.set(true)
                    Thread.sleep(10)
                }
                ProgressManager.checkCanceled()
            }
        }

        runBlocking {
            val call = launch(Dispatchers.Default) { SearchTextTool().execute(project, arguments("zorbword")) }
            withContext(Dispatchers.IO) { assertTrue("The engine must start", started.await(20, TimeUnit.SECONDS)) }
            call.cancelAndJoin()
        }

        assertTrue("The engine must see the cancel of the call", sawCancel.get())
    }

    // Dumb mode that starts and ends while the engine runs: the engine reads the index with no
    // check for dumb mode, so its result can be short. The call gives index_not_ready, also for a
    // later page.
    fun testDumbModeDuringTheSearchGivesIndexNotReady() {
        val count = PaginationService.DEFAULT_OVERCOLLECT + 20
        myFixture.addFileToProject("many.txt", (0 until count).joinToString("\n") { "zorbdumb $it" })
        IndexingTestUtil.waitUntilIndexesAreReady(project)
        val first = call(arguments("zorbdumb"))
        assertNotNull("The first page must have a cursor", first.nextCursor)
        val dumbRuns = AtomicInteger(0)
        registerSearchEngine {
            searcher { DumbModeTestUtils.runInDumbModeSynchronously(project) { dumbRuns.incrementAndGet() } }
        }

        val fresh = outcomeOffEdt(arguments("zorbdumb"))
        val runsOfTheFreshSearch = dumbRuns.get()
        val later = outcomeOffEdt(buildJsonObject { put("cursor", first.nextCursor!!) })

        assertTrue("Dumb mode must start inside the fresh search", runsOfTheFreshSearch > 0)
        assertTrue("Dumb mode must start inside the search of the later page", dumbRuns.get() > runsOfTheFreshSearch)
        for ((name, outcome) in listOf("fresh search" to fresh, "later page" to later)) {
            val error = outcome.exceptionOrNull()
            assertTrue("The $name must give index_not_ready: ${describe(outcome)}", error is IndexNotReadyException)
            assertEquals(ErrorMessages.INDEX_NOT_READY, error!!.message)
        }
    }

    // A later page comes from a new search. A cancelled one fails with the cancel text of the tool,
    // as the first page does, not with a short page.
    fun testACancelledSearchForALaterPageIsAnError() {
        val count = PaginationService.DEFAULT_OVERCOLLECT + 20
        myFixture.addFileToProject("many.txt", (0 until count).joinToString("\n") { "zorbmany $it" })
        IndexingTestUtil.waitUntilIndexesAreReady(project)
        val first = call(arguments("zorbmany"))
        assertNotNull("The first page must have a cursor", first.nextCursor)
        registerSearchEngine { cancellingSearcher }

        val second = outcome(buildJsonObject {
            put("cursor", first.nextCursor!!)
            put("pageSize", PaginationService.MAX_PAGE_SIZE)
        })

        val error = second.exceptionOrNull()
        assertTrue("The page must fail with the cancel text of the tool: ${describe(second)}", error is McpException)
        assertEquals(McpErrors.generic("tool_error", SearchTextTool.SEARCH_CANCELLED), McpErrors.fromException(error as McpException))
    }

    /** A content size limit of [limit] bytes for the files with the extension [extension]. */
    private fun limitFileSize(extension: String, limit: Int) {
        ExtensionPointName<FileSizeLimit>("com.intellij.fileEditor.fileSizeChecker").point.registerExtension(
            object : FileSizeLimit {
                override val acceptableExtensions = listOf(extension)
                override fun getLimits() = ExtensionSizeLimitInfo(limit, limit, limit)
            },
            testRootDisposable
        )
    }

    // The engine skips a file that is larger than the content size limit. The result says so in
    // a note (rule "No silent drop").
    fun testASkippedLargeFileGivesANote() {
        limitFileSize("txt", 64)
        myFixture.addFileToProject("small.txt", "zorblarge\n")
        myFixture.addFileToProject("big.txt", (0 until 20).joinToString("\n") { "zorblarge $it" })
        IndexingTestUtil.waitUntilIndexesAreReady(project)

        val answer = answer(arguments("zorblarge"))
        assertFalse(answer.text, answer.isError)
        val result = json.parseToJsonElement(answer.text).jsonObject

        assertEquals(listOf("small.txt:1"), result.getValue("matches").jsonArray.map {
            "${it.jsonObject.getValue("file").jsonPrimitive.content}:${it.jsonObject.getValue("line").jsonPrimitive.content}"
        })
        val notes = result["notes"]?.jsonArray?.map { it.jsonPrimitive.content }
        assertNotNull("The result must have notes: ${answer.text}", notes)
        assertEquals(1, notes!!.size)
        assertTrue(notes.single(), notes.single().contains("big.txt"))
    }

    fun testAResultWithNoSkippedFileHasNoNotesKey() {
        addEscapeSamples()
        IndexingTestUtil.waitUntilIndexesAreReady(project)

        val answer = answer(arguments("zorbword"))

        assertFalse(answer.text, answer.isError)
        assertFalse(answer.text, json.parseToJsonElement(answer.text).jsonObject.containsKey("notes"))
    }

    // One collection step gives its rows sorted by path, line and column. A page sequence of one
    // cursor gives each row one time.
    fun testThePagesOfOneCursorGiveEachRowOneTimeInOrder() {
        val lines = 300
        for (name in listOf("c.txt", "a.txt", "b.txt")) {
            myFixture.addFileToProject(name, (0 until lines).joinToString("\n") { "x zorbpage $it" })
        }
        IndexingTestUtil.waitUntilIndexesAreReady(project)

        val pages = mutableListOf(call(buildJsonObject { put("query", "zorbpage"); put("pageSize", 100) }))
        while (pages.last().hasMore) {
            pages += call(buildJsonObject { put("cursor", pages.last().nextCursor!!); put("pageSize", 100) })
        }
        val all = pages.flatMap { it.matches }.map { "${it.file}:${it.line}:${it.column}" }

        assertEquals(3 * lines, all.size)
        assertEquals(all.size, all.toSet().size)
        val firstStep = pages.take(PaginationService.DEFAULT_OVERCOLLECT / 100).flatMap { it.matches }
        assertEquals(
            firstStep.sortedWith(compareBy({ it.file }, { it.line }, { it.column })),
            firstStep
        )
    }
}
