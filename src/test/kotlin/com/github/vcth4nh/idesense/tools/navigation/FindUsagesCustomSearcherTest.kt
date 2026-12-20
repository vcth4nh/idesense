package com.github.vcth4nh.idesense.tools.navigation

import com.github.vcth4nh.idesense.constants.UsageMatch
import com.github.vcth4nh.idesense.server.models.ContentBlock
import com.github.vcth4nh.idesense.server.models.ToolCallResult
import com.github.vcth4nh.idesense.testutil.DiskSourceRoots
import com.github.vcth4nh.idesense.testutil.JAVA_PROJECT_DESCRIPTOR
import com.github.vcth4nh.idesense.tools.intelligence.ExplainSymbolTool
import com.github.vcth4nh.idesense.tools.models.ExplainSymbolResult
import com.github.vcth4nh.idesense.tools.models.FindUsagesResult
import com.github.vcth4nh.idesense.util.ProjectUtils
import com.intellij.find.findUsages.CustomUsageSearcher
import com.intellij.find.findUsages.FindUsagesHandler
import com.intellij.find.findUsages.FindUsagesHandlerFactory
import com.intellij.find.findUsages.FindUsagesOptions
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.extensions.LoadingOrder
import com.intellij.openapi.fileEditor.FileEditorLocation
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiLiteralExpression
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiMember
import com.intellij.psi.PsiMethod
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.usageView.UsageInfo
import com.intellij.usages.Usage
import com.intellij.usages.UsageInfo2UsageAdapter
import com.intellij.usages.UsagePresentation
import com.intellij.util.Processor
import java.nio.file.Files
import java.nio.file.Path
import java.util.EnumSet
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Platform tests for #489: the Find Usages action of the IDE also lists the usages of each
 * extension of `com.intellij.customUsageSearcher` (`FindUsagesManager.createUsageSearcher` runs each
 * searcher for each element of the handler, after the search of the handler for that element).
 * ide_find_usages and ide_explain_symbol list them in the same form as the other usages. The
 * searchers of the tests give string literals of the file `Notes.java` that name a member.
 */
class FindUsagesCustomSearcherTest : BasePlatformTestCase() {

    private val json = Json { ignoreUnknownKeys = true }
    private lateinit var roots: DiskSourceRoots

    override fun getProjectDescriptor(): LightProjectDescriptor = JAVA_PROJECT_DESCRIPTOR

    override fun setUp() {
        super.setUp()
        roots = DiskSourceRoots(module)
        roots.add(SRC)
        roots.add(TEST_SRC, isTest = true)
        SOURCES.forEach { (path, text) -> roots.write(path, text) }
    }

    override fun tearDown() {
        try {
            roots.removeAll()
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    // A Java method takes the path of the direct references: the searcher still runs for it.
    fun testTheToolListsTheUsageOfACustomSearcherForAJavaMethod() {
        assertEquals(listOf(CLIENT_CALL), rows(findUsages(OPEN)))

        register(LiteralSearcher())
        val result = findUsages(OPEN)

        assertEquals(listOf(CLIENT_CALL, NOTES_OPEN), rows(result))
        val custom = result.usages.single { it.file == NOTES }
        assertNull("A usage of a custom searcher is a sure usage", custom.match)
        assertEquals("String a = \"open\";", custom.preview)
        assertNull(result.warnings)
        assertEquals(emptyList<String>(), otherNotes(result))
    }

    // A Java class takes the path of the handler: the searcher runs for each element of the handler.
    fun testTheToolListsTheUsageOfACustomSearcherForAJavaClass() {
        val baseline = rows(findUsages(STORE_CLASS))
        assertTrue("The handler gives the usages of the class: $baseline", baseline.isNotEmpty())

        register(LiteralSearcher())

        assertEquals(baseline + NOTES_STORE, rows(findUsages(STORE_CLASS)))
    }

    // The searcher gives the reference that the handler also gives: the window merges the two
    // usages of one line, and the tool keeps the first hit at a location.
    fun testAUsageThatTheHandlerAlsoGivesIsListedOneTime() {
        register(ReferenceSearcher())

        assertEquals(listOf(CLIENT_CALL), rows(findUsages(OPEN)))
    }

    // The IDE logs the exception of a searcher and runs the next searcher.
    fun testASearcherThatThrowsGivesTheOtherRowsAndAWarning() {
        register(FailingSearcher(gives = true))
        register(LiteralSearcher(), LoadingOrder.LAST)
        val errors = ConcurrentLinkedQueue<String>()
        val result = withErrorsInto(errors) { findUsages(OPEN) }

        assertEquals("The usage before the failure stays", listOf(CLIENT_CALL, NOTES_OPEN), rows(result))
        assertEquals(listOf(FAILED_SEARCHER_WARNING), result.warnings)
        assertEquals("Errors logged during the call", emptyList<String>(), errors.toList())
    }

    fun testAProcessCanceledExceptionOfASearcherCancelsTheCall() {
        val armed = AtomicBoolean(true)
        register(object : CustomUsageSearcher() {
            override fun processElementUsages(element: PsiElement, processor: Processor<in Usage>, options: FindUsagesOptions) {
                if (armed.compareAndSet(true, false)) throw ProcessCanceledException()
            }
        })
        val outcome = offEdt { runCatching { FindUsagesTool().execute(project, OPEN) } }

        assertFalse("The searcher ran", armed.get())
        assertEquals(
            "error ${ProcessCanceledException::class.java.name}",
            outcome.fold({ "result ${(it.content.first() as ContentBlock.Text).text}" }, { "error ${it.javaClass.name}" })
        )
    }

    // The searcher gets the options of the handler with the scope of the call. A usage in a file
    // outside the production scope is not in the list: for a scope other than the project scope,
    // the project and libraries scope or the everything scope, the usage view of the IDE lists a
    // usage only when its file is in the scope (`UsageViewManagerImpl.isInScope`).
    fun testTheSearcherGetsTheScopeOfTheCallAndAUsageOutsideTheScopeIsNotListed() {
        val searcher = LiteralSearcher(file = STORE_TEST)
        register(searcher)

        assertEquals(listOf(CLIENT_CALL, STORE_TEST_OPEN), rows(findUsages(OPEN)))
        val inProduction = findUsages(withScope(OPEN, "project_production_files"))

        assertEquals(listOf(CLIENT_CALL), rows(inProduction))
        val options = searcher.options!!
        assertEquals("JavaMethodFindUsagesOptions", options.javaClass.simpleName)
        assertTrue(options.isUsages)
        assertFalse(options.isSearchForTextOccurrences)
        assertTrue(options.searchScope.contains(file(CLIENT)))
        assertFalse(options.searchScope.contains(file(STORE_TEST)))
    }

    // For the project scope and the project and libraries scope, the usage view of the IDE lists a
    // usage with an element also when its file is outside the scope (`UsageViewManagerImpl.isInScope`).
    fun testAUsageInAFileOutsideTheProjectIsListedForTheProjectScopes() {
        val outside = outsideFile()
        register(LiteralSearcher(file = outside.path))
        val row = "${ProjectUtils.getRelativePath(project, outside)}:4:16"

        assertEquals(listOf(CLIENT_CALL, row), rows(findUsages(OPEN)))
        assertEquals(listOf(CLIENT_CALL, row), rows(findUsages(withScope(OPEN, "project_and_libraries"))))
    }

    fun testAUsageInAFileOutsideTheProjectIsNotListedForANarrowerScope() {
        register(LiteralSearcher(file = outsideFile().path))

        assertEquals(listOf(CLIENT_CALL), rows(findUsages(withScope(OPEN, "project_production_files"))))
        assertEquals(emptyList<String>(), rows(findUsages(withScope(OPEN, "project_test_files"))))
    }

    // On the path of the direct references, the options of the searchers come from a handler.
    // When the factory throws, the searchers do not run, and the result says so.
    fun testAFactoryThatThrowsOnThePathOfTheDirectReferencesGivesAWarning() {
        register(LiteralSearcher())
        FindUsagesHandlerFactory.EP_NAME.getPoint(project).registerExtension(ThrowingFactory(), LoadingOrder.FIRST, testRootDisposable)

        val result = findUsages(OPEN)

        assertEquals(listOf(CLIENT_CALL), rows(result))
        assertEquals(listOf(FAILED_FACTORY_WARNING), result.warnings)
    }

    fun testThePagesCountTheRowsOfACustomSearcher() {
        register(LiteralSearcher())

        val first = findUsages(withPageSize(OPEN, 1))
        assertEquals(listOf(CLIENT_CALL), rows(first))
        assertTrue(first.hasMore)
        assertEquals(2, first.totalCollected)
        val second = findUsages(buildJsonObject {
            put("cursor", first.nextCursor!!)
            put("pageSize", 1)
        })
        assertEquals(listOf(NOTES_OPEN), rows(second))
        assertFalse(second.hasMore)
    }

    // The base pass searches the method that Store.close implements; the searcher runs for it too.
    fun testTheSearcherRunsForEachBaseDeclarationWithTheMarkBase() {
        register(LiteralSearcher(qualified = true))

        val result = findUsages(CLOSE)

        assertEquals(listOf(CLIENT_CLOSE, NOTES_STORE_CLOSE, NOTES_BASE_CLOSE), rows(result))
        assertEquals(listOf(null, null, UsageMatch.BASE), result.usages.map { it.match })
    }

    fun testAUsageWithNoPositionIsCountedInANote() {
        register(object : CustomUsageSearcher() {
            override fun processElementUsages(element: PsiElement, processor: Processor<in Usage>, options: FindUsagesOptions) {
                processor.process(NoPositionUsage())
            }
        })

        val result = findUsages(OPEN)

        assertEquals(listOf(CLIENT_CALL), rows(result))
        assertEquals(listOf("1 usage that a plugin of the IDE adds with no position in a file is not in the list."), otherNotes(result))
    }

    // The sources hold the name of the method as a string literal, so the result can also have the
    // note about such literals (NameInStringNote). These tests look at the other notes.
    private fun otherNotes(result: FindUsagesResult): List<String> =
        result.notes.orEmpty().filterNot { "string literal" in it }

    // ide_explain_symbol runs the same search for its usages.
    fun testExplainSymbolCountsAndShowsTheUsageOfACustomSearcher() {
        register(FailingSearcher(gives = false))
        register(LiteralSearcher(), LoadingOrder.LAST)
        val errors = ConcurrentLinkedQueue<String>()
        val explained = withErrorsInto(errors) {
            json.decodeFromString<ExplainSymbolResult>(text(offEdt { ExplainSymbolTool().execute(project, OPEN) }))
        }

        assertEquals(2, explained.usageCount)
        assertEquals(listOf(CLIENT_CALL, NOTES_OPEN), explained.topUsages!!.map { "${it.file}:${it.line}:${it.column}" })
        assertEquals(listOf(FAILED_SEARCHER_WARNING), explained.warnings)
        assertEquals("Errors logged during the call", emptyList<String>(), errors.toList())
    }

    /**
     * Gives the string literal of [file] that holds the name of the member, or its class name and
     * its name when [qualified] is true. Keeps the options of the last search in [options].
     */
    private class LiteralSearcher(private val file: String = NOTES, private val qualified: Boolean = false) : CustomUsageSearcher() {
        @Volatile
        var options: FindUsagesOptions? = null

        override fun processElementUsages(element: PsiElement, processor: Processor<in Usage>, options: FindUsagesOptions) {
            this.options = options
            val member = element as? PsiMember ?: return
            val name = if (qualified) "${member.containingClass?.name}.${member.name}" else member.name!!
            literal(element, file, name)?.let { processor.process(UsageInfo2UsageAdapter(UsageInfo(it))) }
        }
    }

    /** Gives each reference to the element in the scope of the options, as the handler does. */
    private class ReferenceSearcher : CustomUsageSearcher() {
        override fun processElementUsages(element: PsiElement, processor: Processor<in Usage>, options: FindUsagesOptions) {
            ReferencesSearch.search(element, options.searchScope).forEach(Processor { processor.process(UsageInfo2UsageAdapter(UsageInfo(it))) })
        }
    }

    /** Gives the literal of the name of the member when [gives] is true, then throws. */
    private class FailingSearcher(private val gives: Boolean) : CustomUsageSearcher() {
        override fun processElementUsages(element: PsiElement, processor: Processor<in Usage>, options: FindUsagesOptions) {
            val member = element as? PsiMember
            if (gives && member != null) literal(element, NOTES, member.name!!)?.let { processor.process(UsageInfo2UsageAdapter(UsageInfo(it))) }
            throw IllegalStateException("of the test")
        }
    }

    /** Claims the method `open` and throws when it creates a handler. */
    private class ThrowingFactory : FindUsagesHandlerFactory() {
        override fun canFindUsages(element: PsiElement) = element is PsiMethod && element.name == "open"
        override fun createFindUsagesHandler(element: PsiElement, forHighlightUsages: Boolean): FindUsagesHandler =
            throw IllegalStateException("of the test")
    }

    /** A usage with no element and no file. */
    private class NoPositionUsage : Usage {
        override fun getPresentation(): UsagePresentation = throw UnsupportedOperationException()
        override fun isValid() = true
        override fun isReadOnly() = true
        override fun getLocation(): FileEditorLocation? = null
        override fun selectInEditor() = Unit
        override fun highlightInEditor() = Unit
        override fun navigate(requestFocus: Boolean) = Unit
        override fun canNavigate() = false
        override fun canNavigateToSource() = false
    }

    /** A Java file in a temporary folder outside the project base path and outside each root of the project. */
    private fun outsideFile(): VirtualFile {
        val dir = FileUtil.createTempDirectory("custom-searcher-outside", null, true).toPath()
        val path = dir.resolve("Outside.java")
        Files.writeString(path, OUTSIDE_SOURCE)
        return LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)!!
    }

    private fun register(searcher: CustomUsageSearcher, order: LoadingOrder = LoadingOrder.FIRST) {
        CustomUsageSearcher.EP_NAME.point.registerExtension(searcher, order, testRootDisposable)
    }

    private fun findUsages(arguments: JsonObject): FindUsagesResult =
        json.decodeFromString<FindUsagesResult>(text(offEdt { FindUsagesTool().execute(project, arguments) }))

    private fun rows(result: FindUsagesResult): List<String> = result.usages.map { "${it.file}:${it.line}:${it.column}" }

    private fun file(path: String): VirtualFile =
        LocalFileSystem.getInstance().findFileByNioFile(Path.of(project.basePath!!).resolve(path))!!

    private fun <T> withErrorsInto(errors: MutableCollection<String>, action: () -> T): T {
        var result: T? = null
        LoggedErrorProcessor.executeWith<Throwable>(object : LoggedErrorProcessor() {
            override fun processWarn(category: String, message: String, t: Throwable?): Boolean = false

            override fun processError(category: String, message: String, details: Array<out String>, t: Throwable?): Set<Action> {
                errors.add("$category: $message${t?.let { " ($it)" } ?: ""}")
                return EnumSet.of(Action.LOG)
            }
        }) { result = action() }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    private fun <T> offEdt(call: suspend () -> T): T {
        val future = ApplicationManager.getApplication().executeOnPooledThread(Callable { runBlocking { call() } })
        return PlatformTestUtil.waitForFuture(future, CALL_TIMEOUT_MS)
    }

    private fun text(result: ToolCallResult): String {
        val text = (result.content.first() as ContentBlock.Text).text
        assertFalse("The call must succeed: $text", result.isError)
        return text
    }

    private companion object {
        const val SRC = "custom-searcher-src"
        const val TEST_SRC = "custom-searcher-test"
        const val CALL_TIMEOUT_MS = 60_000L

        const val BASE_STORE = "$SRC/shop/BaseStore.java"
        const val STORE = "$SRC/shop/Store.java"
        const val CLIENT = "$SRC/shop/Client.java"
        const val NOTES = "$SRC/shop/Notes.java"
        const val STORE_TEST = "$TEST_SRC/shop/StoreTest.java"

        const val CLIENT_CALL = "$CLIENT:5:15"
        const val CLIENT_CLOSE = "$CLIENT:6:15"
        const val NOTES_OPEN = "$NOTES:4:16"
        const val NOTES_STORE = "$NOTES:5:16"
        const val NOTES_STORE_CLOSE = "$NOTES:6:16"
        const val NOTES_BASE_CLOSE = "$NOTES:7:16"
        const val STORE_TEST_OPEN = "$STORE_TEST:4:16"

        val OPEN = buildJsonObject {
            put("file", STORE)
            put("line", 4)
            put("column", 17)
        }
        val CLOSE = buildJsonObject {
            put("file", STORE)
            put("line", 7)
            put("column", 17)
        }
        val STORE_CLASS = buildJsonObject { put("symbol", "shop.Store") }

        val SOURCES = mapOf(
            BASE_STORE to """
                package shop;

                public interface BaseStore {
                    void close();
                }
            """.trimIndent(),
            STORE to """
                package shop;

                public class Store implements BaseStore {
                    public void open() {
                    }

                    public void close() {
                    }
                }
            """.trimIndent(),
            CLIENT to """
                package shop;

                class Client {
                    void run(Store store) {
                        store.open();
                        store.close();
                    }
                }
            """.trimIndent(),
            NOTES to """
                package shop;

                class Notes {
                    String a = "open";
                    String b = "Store";
                    String c = "Store.close";
                    String d = "BaseStore.close";
                }
            """.trimIndent(),
            STORE_TEST to """
                package shop;

                class StoreTest {
                    String a = "open";
                }
            """.trimIndent(),
        )

        val FAILED_SEARCHER_WARNING = "Custom usage searcher FailingSearcher threw IllegalStateException; " +
            "its remaining usages were skipped — usages may be incomplete."

        val FAILED_FACTORY_WARNING = "Find-usages handler factory ThrowingFactory threw while creating the handler; " +
            "skipped the custom usage searchers — usages may be incomplete."

        val OUTSIDE_SOURCE = """
            package outside;

            class Outside {
                String a = "open";
            }
        """.trimIndent()

        fun withScope(arguments: JsonObject, scope: String) = buildJsonObject {
            arguments.forEach { (key, value) -> put(key, value) }
            put("scope", scope)
        }

        fun withPageSize(arguments: JsonObject, pageSize: Int) = buildJsonObject {
            arguments.forEach { (key, value) -> put(key, value) }
            put("pageSize", pageSize)
        }

        /** The string literal of [path] (below the project base path, or absolute) with the text [value], or null. */
        fun literal(context: PsiElement, path: String, value: String): PsiElement? {
            val project = context.project
            val virtualFile = LocalFileSystem.getInstance().findFileByNioFile(Path.of(project.basePath!!).resolve(path)) ?: return null
            val psiFile = PsiManager.getInstance(project).findFile(virtualFile) ?: return null
            val offset = psiFile.text.indexOf("\"$value\"").takeIf { it >= 0 } ?: return null
            return PsiTreeUtil.getParentOfType(psiFile.findElementAt(offset), PsiLiteralExpression::class.java)
        }
    }
}
