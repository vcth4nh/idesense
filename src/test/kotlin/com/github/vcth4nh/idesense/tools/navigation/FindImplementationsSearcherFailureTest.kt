package com.github.vcth4nh.idesense.tools.navigation

import com.github.vcth4nh.idesense.constants.ErrorMessages
import com.github.vcth4nh.idesense.handlers.BuiltInSearchScope
import com.github.vcth4nh.idesense.handlers.BuiltInSearchScopeResolver
import com.github.vcth4nh.idesense.server.models.ContentBlock
import com.github.vcth4nh.idesense.server.models.ToolCallResult
import com.github.vcth4nh.idesense.testutil.JAVA_PROJECT_DESCRIPTOR
import com.github.vcth4nh.idesense.tools.intelligence.ExplainSymbolTool
import com.github.vcth4nh.idesense.tools.models.ExplainSymbolResult
import com.github.vcth4nh.idesense.tools.models.ImplementationResult
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.diagnostic.ControlFlowException
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.extensions.LoadingOrder
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.project.IndexNotReadyException
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.searches.DefinitionsScopedSearch
import com.intellij.psi.search.searches.ExtensibleQueryFactory
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.util.Processor
import com.intellij.util.QueryExecutor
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
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Platform tests for #387: the platform runs each searcher of the implementation search in
 * `ExecutorsQuery.processResults`, which logs the exception of a failed searcher, goes on with the
 * next searcher and returns as for a complete search. ide_find_implementations keeps the rows of
 * the other searchers and names the failed searcher in `warnings`. A search with no failed searcher
 * gives the result of the platform search, with no `warnings` key.
 */
class FindImplementationsSearcherFailureTest : BasePlatformTestCase() {

    private val json = Json { ignoreUnknownKeys = true }
    private lateinit var sourceRoot: VirtualFile

    override fun getProjectDescriptor(): LightProjectDescriptor = JAVA_PROJECT_DESCRIPTOR

    override fun setUp() {
        super.setUp()
        val root = Files.createDirectories(Path.of(project.basePath!!).resolve(ROOT))
        val files = SOURCES.map { (name, text) ->
            root.resolve("$PACKAGE/$name").also {
                Files.createDirectories(it.parent)
                Files.writeString(it, text)
            }
        }
        sourceRoot = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(root)!!
        files.forEach { LocalFileSystem.getInstance().refreshAndFindFileByNioFile(it)!! }
        PsiTestUtil.addSourceRoot(module, sourceRoot)
        IndexingTestUtil.waitUntilIndexesAreReady(project)
    }

    override fun tearDown() {
        try {
            PsiTestUtil.removeSourceRoot(module, sourceRoot)
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    fun testAFailedSearcherGivesTheRowsOfTheOtherSearchersAndAWarning() {
        val baseline = rows(callTool(SHAPE))
        assertEquals(listOf("shapes.Circle", "shapes.Square"), baseline.sorted())

        register(FailingSearcher { IllegalStateException("of the test") })
        val errors = ConcurrentLinkedQueue<String>()
        val result = withErrorsInto(errors) { callTool(SHAPE) }

        assertEquals("The rows of the other searchers", baseline, rows(result))
        assertEquals("The warnings", listOf(FAILED_SEARCHER_WARNING), warnings(result))
        assertEquals("Errors logged during the call", emptyList<String>(), errors.toList())
    }

    // The warning is on the first page of a fresh search, as in ide_find_usages; a page from the
    // cursor has no warnings key.
    fun testTheWarningIsOnTheFirstPage() {
        register(FailingSearcher { IllegalStateException("of the test") })
        val errors = ConcurrentLinkedQueue<String>()
        val (first, next) = withErrorsInto(errors) {
            val first = callTool(buildJsonObject {
                SHAPE.forEach { (key, value) -> put(key, value) }
                put("pageSize", 1)
            })
            first to callTool(buildJsonObject {
                put("cursor", first.getValue("nextCursor").jsonPrimitive.content)
                put("pageSize", 1)
            })
        }

        assertEquals(listOf(FAILED_SEARCHER_WARNING), warnings(first))
        assertEquals(1, rows(next).size)
        assertFalse("A page from the cursor has no warnings key: $next", "warnings" in next)
        assertEquals("Errors logged during the call", emptyList<String>(), errors.toList())
    }

    fun testASearchWithNoFailedSearcherHasTheKeysOfTodayAndNoWarnings() {
        val result = callTool(SHAPE)

        assertEquals(
            listOf("implementations", "nextCursor", "hasMore", "totalCollected", "offset", "pageSize", "stale"),
            result.keys.toList()
        )
        assertEquals(listOf("shapes.Circle", "shapes.Square"), rows(result).sorted())
    }

    // The rows are the hits of DefinitionsScopedSearch.search in their order.
    fun testTheRowsAreTheHitsOfThePlatformSearchInTheirOrder() {
        val expected = platformHits("Figure")
        assertTrue("The hits: $expected", expected.containsAll(listOf("shapes.Triangle", "shapes.Quad", "shapes.Ring", "shapes.Star")))

        assertEquals(expected, rows(callTool(positionOf("Figure.java", "Figure {"))))
    }

    // A second searcher runs first, gives a hit of the Java searcher, and gives one more element:
    // the rows are the hits of DefinitionsScopedSearch.search in their order, each one time.
    fun testTheRowsWithASecondSearcherAreTheHitsOfThePlatformSearchInTheirOrder() {
        register(GivingSearcher(listOf("Square", "Ring")))
        val expected = platformHits("Shape")
        assertEquals("The hits", listOf("shapes.Square", "shapes.Ring", "shapes.Circle"), expected)

        assertEquals(expected, rows(callTool(SHAPE)))
    }

    // A searcher that gave a hit before it threw: the row stays, and the warning names the searcher.
    fun testTheHitOfASearcherBeforeItThrewStays() {
        val baseline = rows(callTool(SHAPE))
        register(FailingSearcher(gives = listOf("Ring")) { IllegalStateException("of the test") })
        val errors = ConcurrentLinkedQueue<String>()
        val result = withErrorsInto(errors) { callTool(SHAPE) }

        assertEquals("The rows", listOf("shapes.Ring") + baseline, rows(result))
        assertEquals("The warnings", listOf(FAILED_SEARCHER_WARNING), warnings(result))
        assertEquals("Errors logged during the call", emptyList<String>(), errors.toList())
    }

    // The searcher that the static initializer of DefinitionsScopedSearch registers runs the
    // extensions of com.intellij.definitionsSearch: the warning names the extension that threw.
    fun testTheWarningNamesTheFailedExtensionOfTheDefinitionsSearch() {
        val baseline = rows(callTool(SHAPE))
        DEFINITIONS_SEARCH.point.registerExtension(FailingDefinitionsSearcher(), LoadingOrder.FIRST, testRootDisposable)
        val errors = ConcurrentLinkedQueue<String>()
        val result = withErrorsInto(errors) { callTool(SHAPE) }

        assertEquals("The rows", baseline, rows(result))
        assertEquals("The warnings", listOf(warning("FailingDefinitionsSearcher", "IllegalStateException")), warnings(result))
        assertEquals("Errors logged during the call", emptyList<String>(), errors.toList())
    }

    // ImplementationLocations.searchDefinitions runs its own list of the searchers of the platform:
    // the searcher that the static initializer of DefinitionsScopedSearch registers, then the
    // extensions of DefinitionsScopedSearch.EP_NAME. This test reads the list of the platform.
    fun testThePlatformRunsOneSearcherBeforeTheExtensions() {
        val getExecutors = ExtensibleQueryFactory::class.java.getDeclaredMethod("getExecutors").apply { isAccessible = true }
        val executors = getExecutors.invoke(DefinitionsScopedSearch.INSTANCE) as List<*>
        val extensions = DefinitionsScopedSearch.EP_NAME.extensionList
        val message = "The searcher list of ImplementationLocations.searchDefinitions no longer equals the list of " +
            "the platform: DefinitionsScopedSearch.INSTANCE.getExecutors() is not one searcher, then " +
            "DefinitionsScopedSearch.EP_NAME.extensionList. Make searchDefinitions run the searchers of the platform."
        assertEquals(message, extensions.size + 1, executors.size)
        assertEquals(message, extensions, executors.drop(1))
    }

    // A searcher that throws IndexNotReadyException stops the search, and the call gives the error
    // index_not_ready. The platform passes over such a searcher, with no signal.
    fun testAnIndexNotReadyExceptionOfASearcherGivesTheErrorIndexNotReady() {
        register(FailingSearcher { IndexNotReadyException.create() })
        val after = GivingSearcher(emptyList())
        DefinitionsScopedSearch.EP_NAME.point.registerExtension(after, LoadingOrder.LAST, testRootDisposable)
        val errors = ConcurrentLinkedQueue<String>()
        val outcome = withErrorsInto(errors) {
            offEdt { runCatching { FindImplementationsTool().execute(project, SHAPE) } }
        }

        val error = outcome.exceptionOrNull()
        assertTrue(
            "Expected index_not_ready, got ${outcome.getOrNull()?.let { (it.content.first() as ContentBlock.Text).text } ?: error}",
            error is com.github.vcth4nh.idesense.exceptions.IndexNotReadyException
        )
        assertEquals(ErrorMessages.INDEX_NOT_READY, error!!.message)
        assertFalse("The search stopped at the searcher that threw", after.ran)
        assertEquals("Errors logged during the call", emptyList<String>(), errors.toList())
    }

    // ide_explain_symbol keeps the form of a facet that failed: no implementations facet, and an
    // entry in warnings.
    fun testExplainSymbolHasNoImplementationsFacetForAnIndexNotReadyException() {
        register(FailingSearcher { IndexNotReadyException.create() })
        val errors = ConcurrentLinkedQueue<String>()
        val explained = withErrorsInto(errors) {
            json.decodeFromString<ExplainSymbolResult>(text(offEdt { ExplainSymbolTool().execute(project, SHAPE) }))
        }

        assertNull("The implementations facet", explained.implementations)
        assertEquals(listOf("Implementations facet failed: ${ErrorMessages.INDEX_NOT_READY}"), explained.warnings)
        assertEquals("Errors logged during the call", emptyList<String>(), errors.toList())
    }

    // A control-flow exception that is no cancellation is a failure as each other: a warning, and
    // the search goes on. A control-flow exception must not go to a logger, so the WARN record has
    // no throwable.
    fun testAControlFlowExceptionOfASearcherGivesAWarningAndAWarnRecordWithNoThrowable() {
        val baseline = rows(callTool(SHAPE))
        register(FailingSearcher { FlowException() })
        val errors = ConcurrentLinkedQueue<String>()
        val warns = ConcurrentLinkedQueue<String>()
        val result = withErrorsInto(errors, warns) { callTool(SHAPE) }

        assertEquals("The rows", baseline, rows(result))
        assertEquals("The warnings", listOf(warning("FailingSearcher", "FlowException")), warnings(result))
        assertEquals(
            "The WARN records",
            listOf("Implementation searcher ${FailingSearcher::class.java.name} threw ${FlowException::class.java.name} (no throwable)"),
            warns.filter { it.startsWith("Implementation searcher") }
        )
        assertEquals("Errors logged during the call", emptyList<String>(), errors.toList())
    }

    // The platform throws a ProcessCanceledException of a searcher again. The tool does not catch it.
    fun testAProcessCanceledExceptionOfASearcherKeepsTheBehaviourOfToday() {
        val armed = AtomicBoolean(true)
        register(FailingSearcher(onlyWhen = { armed.compareAndSet(true, false) }) { ProcessCanceledException() })
        val errors = ConcurrentLinkedQueue<String>()
        val outcome = withErrorsInto(errors) {
            offEdt { runCatching { FindImplementationsTool().execute(project, SHAPE) } }
        }

        assertFalse("The searcher ran", armed.get())
        assertEquals(
            "The outcome of the call",
            "error ${ProcessCanceledException::class.java.name}",
            outcome.fold({ "result ${(it.content.first() as ContentBlock.Text).text}" }, { "error ${it.javaClass.name}" })
        )
        assertEquals("Errors logged during the call", emptyList<String>(), errors.toList())
    }

    // ide_explain_symbol runs the same search for its implementations facet.
    fun testExplainSymbolNamesAFailedSearcherInWarnings() {
        register(FailingSearcher { IllegalStateException("of the test") })
        val errors = ConcurrentLinkedQueue<String>()
        val explained = withErrorsInto(errors) {
            val text = text(offEdt { ExplainSymbolTool().execute(project, SHAPE) })
            json.decodeFromString<ExplainSymbolResult>(text)
        }

        assertEquals(listOf("shapes.Circle", "shapes.Square"), explained.implementations!!.map { it.qualifiedName }.sortedBy { it })
        assertEquals(listOf(FAILED_SEARCHER_WARNING), explained.warnings)
        assertEquals("Errors logged during the call", emptyList<String>(), errors.toList())
    }

    /**
     * A searcher that gives the classes of [gives], then throws the exception of [failure] when
     * [onlyWhen] is true, for each search.
     */
    private class FailingSearcher(
        private val gives: List<String> = emptyList(),
        private val onlyWhen: () -> Boolean = { true },
        private val failure: () -> Exception
    ) : QueryExecutor<PsiElement, DefinitionsScopedSearch.SearchParameters> {
        override fun execute(
            queryParameters: DefinitionsScopedSearch.SearchParameters,
            consumer: Processor<in PsiElement>
        ): Boolean {
            if (!give(queryParameters.element, gives, consumer)) return false
            if (onlyWhen()) throw failure()
            return true
        }
    }

    /** A searcher that gives the classes of [gives]. [ran] is true after its first search. */
    private class GivingSearcher(private val gives: List<String>) : QueryExecutor<PsiElement, DefinitionsScopedSearch.SearchParameters> {
        @Volatile
        var ran = false

        override fun execute(
            queryParameters: DefinitionsScopedSearch.SearchParameters,
            consumer: Processor<in PsiElement>
        ): Boolean {
            ran = true
            return give(queryParameters.element, gives, consumer)
        }
    }

    /** An extension of com.intellij.definitionsSearch that throws. */
    private class FailingDefinitionsSearcher : QueryExecutor<PsiElement, PsiElement> {
        override fun execute(queryParameters: PsiElement, consumer: Processor<in PsiElement>): Boolean =
            throw IllegalStateException("of the test")
    }

    /** A control-flow exception that is no cancellation. */
    private class FlowException : RuntimeException("of the test"), ControlFlowException

    private fun register(searcher: QueryExecutor<PsiElement, DefinitionsScopedSearch.SearchParameters>) {
        DefinitionsScopedSearch.EP_NAME.point.registerExtension(searcher, LoadingOrder.FIRST, testRootDisposable)
    }

    /** The hits of `DefinitionsScopedSearch.search` for the class [name], collected with forEach. */
    private fun platformHits(name: String): List<String> = offEdt {
        ReadAction.compute<List<String>, RuntimeException> {
            val target = JavaPsiFacade.getInstance(project).findClass("$PACKAGE.$name", GlobalSearchScope.projectScope(project))!!
            val scope = BuiltInSearchScopeResolver.resolveGlobalScope(project, BuiltInSearchScope.PROJECT_FILES)
            val hits = mutableListOf<String>()
            // In a test, findAll gives the hits in a random order.
            DefinitionsScopedSearch.search(target, scope, true).forEach(Processor { hits.add((it as PsiClass).qualifiedName!!) })
            hits
        }
    }

    private fun <T> withErrorsInto(
        errors: MutableCollection<String>,
        warns: MutableCollection<String> = mutableListOf(),
        action: () -> T
    ): T {
        var result: T? = null
        LoggedErrorProcessor.executeWith<Throwable>(object : LoggedErrorProcessor() {
            override fun processWarn(category: String, message: String, t: Throwable?): Boolean {
                warns.add("$message (${t ?: "no throwable"})")
                return true
            }

            override fun processError(category: String, message: String, details: Array<out String>, t: Throwable?): Set<Action> {
                errors.add("$category: $message${t?.let { " ($it)" } ?: ""}")
                return EnumSet.of(Action.LOG)
            }
        }) { result = action() }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    private fun callTool(arguments: JsonObject): JsonObject =
        json.parseToJsonElement(text(offEdt { FindImplementationsTool().execute(project, arguments) })).jsonObject

    private fun rows(result: JsonObject): List<String> =
        json.decodeFromJsonElement(ImplementationResult.serializer(), result).implementations.map { it.qualifiedName ?: it.name }

    private fun warnings(result: JsonObject): List<String>? =
        result["warnings"]?.takeUnless { it is kotlinx.serialization.json.JsonNull }?.jsonArray?.map { it.jsonPrimitive.content }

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
        const val ROOT = "searcher-failure-src"
        const val PACKAGE = "shapes"
        const val CALL_TIMEOUT_MS = 60_000L

        val DEFINITIONS_SEARCH = ExtensionPointName<QueryExecutor<PsiElement, PsiElement>>("com.intellij.definitionsSearch")

        fun warning(searcher: String, exception: String) = "Implementation searcher $searcher threw $exception; " +
            "its remaining results were skipped — implementations may be incomplete. Try again later."

        val FAILED_SEARCHER_WARNING = warning("FailingSearcher", "IllegalStateException")

        /** Gives the classes [names] of the package of the test to [consumer]. */
        fun give(element: PsiElement, names: List<String>, consumer: Processor<in PsiElement>): Boolean {
            val facade = JavaPsiFacade.getInstance(element.project)
            return names.all { consumer.process(facade.findClass("$PACKAGE.$it", GlobalSearchScope.projectScope(element.project))!!) }
        }

        val SOURCES = mapOf(
            "Shape.java" to """
                package shapes;

                public interface Shape {
                    double area();
                    String label();
                }
            """.trimIndent(),
            "Circle.java" to """
                package shapes;

                public class Circle implements Shape {
                    public double area() { return 3.0; }
                    public String label() { return "circle"; }
                }
            """.trimIndent(),
            "Square.java" to """
                package shapes;

                public class Square implements Shape {
                    public double area() { return 1.0; }
                    public String label() { return "square"; }
                }
            """.trimIndent(),
            "Figure.java" to """
                package shapes;

                public abstract class Figure {
                    abstract int corners();
                }
            """.trimIndent(),
            "Figures.java" to """
                package shapes;

                abstract class Polygon extends Figure {}
                class Triangle extends Polygon { int corners() { return 3; } }
                class Quad extends Polygon { int corners() { return 4; } }
                class Ring extends Figure { int corners() { return 0; } }
                class Star extends Figure { int corners() { return 10; } }
            """.trimIndent(),
        )

        val SHAPE = positionOf("Shape.java", "Shape {")

        fun positionOf(file: String, needle: String): JsonObject {
            val source = SOURCES.getValue(file)
            val offset = source.indexOf(needle)
            val line = source.substring(0, offset).count { it == '\n' } + 1
            val column = offset - source.lastIndexOf('\n', offset - 1)
            return buildJsonObject {
                put("file", "$ROOT/$PACKAGE/$file")
                put("line", line)
                put("column", column)
            }
        }
    }
}
