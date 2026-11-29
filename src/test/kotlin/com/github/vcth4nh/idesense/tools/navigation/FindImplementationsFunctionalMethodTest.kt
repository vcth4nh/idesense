package com.github.vcth4nh.idesense.tools.navigation

import com.github.vcth4nh.idesense.server.models.ContentBlock
import com.github.vcth4nh.idesense.server.models.ToolCallResult
import com.github.vcth4nh.idesense.testutil.JAVA_PROJECT_DESCRIPTOR
import com.github.vcth4nh.idesense.tools.intelligence.ExplainSymbolTool
import com.github.vcth4nh.idesense.tools.models.ExplainSymbolResult
import com.github.vcth4nh.idesense.tools.models.ImplementationLocation
import com.github.vcth4nh.idesense.tools.models.ImplementationResult
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFunctionalExpression
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiMethod
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.searches.DefinitionsScopedSearch
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Callable
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Platform tests for #393: the rows of the lambdas and method references of a functional interface
 * belong to its single abstract method only, as in the search of Go to Implementation. A default
 * method and a static method of the interface have no such row.
 */
class FindImplementationsFunctionalMethodTest : BasePlatformTestCase() {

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

    fun testADefaultMethodHasNoFunctionalExpressionRow() {
        assertEquals(emptyList<String>(), functionalRows("twice"))
    }

    fun testAStaticMethodHasNoFunctionalExpressionRow() {
        assertEquals(emptyList<String>(), functionalRows("fixed"))
    }

    fun testTheSingleAbstractMethodHasTheRows() {
        assertEquals(listOf("LAMBDA", "METHOD_REFERENCE"), functionalRows("run").map { it.substringBefore(' ') }.sorted())
    }

    // The search of Go to Implementation is the reference: the rows of the tool equal its
    // functional expressions, for the three kinds of method.
    fun testTheRowsEqualTheFunctionalExpressionsOfGoToImplementation() {
        for (method in listOf("run", "twice", "fixed")) {
            assertEquals("Method $method", ideHits(method).sorted(), functionalRows(method).map { it.substringAfter(' ') }.sorted())
        }
    }

    fun testExplainSymbolOnADefaultMethodHasNoFunctionalExpressionRow() {
        val text = text(offEdt { ExplainSymbolTool().execute(project, positionOf("twice")) })
        val rows = json.decodeFromString<ExplainSymbolResult>(text).implementations.orEmpty()

        assertEquals(emptyList<String>(), rows.map { it.kind })
    }

    /** The functional-expression rows of ide_find_implementations: "KIND line:column". */
    private fun functionalRows(method: String): List<String> {
        val text = text(offEdt { FindImplementationsTool().execute(project, positionOf(method)) })
        return json.decodeFromString<ImplementationResult>(text).implementations
            .filter { it.kind == "LAMBDA" || it.kind == "METHOD_REFERENCE" }
            .map { row(it) }
    }

    private fun row(location: ImplementationLocation) = "${location.kind} ${location.line}:${location.column}"

    /** The functional expressions that DefinitionsScopedSearch finds for [method]: "line:column". */
    private fun ideHits(method: String): List<String> = ReadAction.compute<List<String>, RuntimeException> {
        val file = PsiManager.getInstance(project).findFile(sourceRoot.findFileByRelativePath("$PACKAGE/Coerce.java")!!)!!
        val target = PsiTreeUtil.findChildrenOfType(file, PsiMethod::class.java).first { it.name == method }
        val hits = mutableListOf<String>()
        DefinitionsScopedSearch.search(target, GlobalSearchScope.projectScope(project), true).forEach { hit ->
            if (hit is PsiFunctionalExpression) {
                val hitFile = hit.containingFile
                val text = hitFile.text
                val offset = hit.textOffset
                val line = text.substring(0, offset).count { it == '\n' } + 1
                hits += "$line:${offset - (text.lastIndexOf('\n', offset - 1) + 1) + 1}"
            }
            true
        }
        hits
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

    private fun positionOf(method: String): JsonObject {
        val source = SOURCES.getValue("Coerce.java")
        val offset = source.indexOf(" $method(") + 1
        val line = source.substring(0, offset).count { it == '\n' } + 1
        val column = offset - source.lastIndexOf('\n', offset - 1)
        return buildJsonObject {
            put("file", "$ROOT/$PACKAGE/Coerce.java")
            put("line", line)
            put("column", column)
        }
    }

    private companion object {
        const val ROOT = "functional-method-src"
        const val PACKAGE = "fm"
        const val CALL_TIMEOUT_MS = 60_000L

        val SOURCES = mapOf(
            "Coerce.java" to """
                package fm;

                @FunctionalInterface
                public interface Coerce {
                    int run(String s);

                    default int twice(String s) { return 2 * run(s); }

                    static int fixed(String s) { return 1; }
                }
            """.trimIndent(),
            "Users.java" to """
                package fm;

                public class Users {
                    Coerce a = s -> s.length();
                    Coerce b = Integer::parseInt;
                }
            """.trimIndent(),
        )
    }
}
