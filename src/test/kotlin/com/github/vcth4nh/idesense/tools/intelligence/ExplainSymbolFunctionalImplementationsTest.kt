package com.github.vcth4nh.idesense.tools.intelligence

import com.github.vcth4nh.idesense.server.models.ContentBlock
import com.github.vcth4nh.idesense.server.models.ToolCallResult
import com.github.vcth4nh.idesense.testutil.JAVA_PROJECT_DESCRIPTOR
import com.github.vcth4nh.idesense.tools.models.ExplainSymbolResult
import com.github.vcth4nh.idesense.tools.models.ImplementationLocation
import com.github.vcth4nh.idesense.tools.models.ImplementationResult
import com.github.vcth4nh.idesense.tools.navigation.FindImplementationsTool
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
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
 * Platform tests for #393: the `implementations` list of ide_explain_symbol has the rows of the
 * Java lambdas and method references of a functional interface, as ide_find_implementations has.
 */
class ExplainSymbolFunctionalImplementationsTest : BasePlatformTestCase() {

    private val json = Json { ignoreUnknownKeys = true }
    private lateinit var sourceRoot: VirtualFile

    override fun getProjectDescriptor(): LightProjectDescriptor = JAVA_PROJECT_DESCRIPTOR

    override fun setUp() {
        super.setUp()
        val root = Files.createDirectories(Path.of(project.basePath!!).resolve(ROOT))
        val files = sources().map { (name, text) ->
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

    fun testALambdaAndAMethodReferenceAreRowsOfTheList() {
        val explained = explain("Fn.java", "Fn")
        val found = findImplementations("Fn.java", "Fn")

        assertEquals(2, found.size)
        assertEquals(found.map(::row), explained.implementations!!.map(::row))
        assertFalse(explained.implementationsTruncated!!)
    }

    fun testANamedClassComesBeforeTheLambda() {
        val rows = explain("Gn.java", "Gn").implementations!!

        assertEquals(listOf("CLASS", "LAMBDA"), rows.map { it.kind })
        assertEquals(findImplementations("Gn.java", "Gn").map(::row), rows.map(::row))
    }

    fun testTheLimitHoldsForTheFunctionalExpressions() {
        val explained = explain("Hn.java", "Hn")

        assertEquals(ExplainSymbolTool.MAX_IMPLEMENTATIONS, explained.implementations!!.size)
        assertTrue(explained.implementationsTruncated!!)
    }

    private fun explain(file: String, needle: String): ExplainSymbolResult {
        val text = text(offEdt { ExplainSymbolTool().execute(project, positionOf(file, needle)) })
        return json.decodeFromString(text)
    }

    private fun findImplementations(file: String, needle: String): List<ImplementationLocation> {
        val text = text(offEdt { FindImplementationsTool().execute(project, positionOf(file, needle)) })
        return json.decodeFromString<ImplementationResult>(text).implementations
    }

    private fun row(location: ImplementationLocation): String =
        "${location.name} | ${location.kind} | ${location.file} | ${location.line}:${location.column} | ${location.qualifiedName}"

    private fun <T> offEdt(call: suspend () -> T): T {
        val future = ApplicationManager.getApplication().executeOnPooledThread(Callable { runBlocking { call() } })
        return PlatformTestUtil.waitForFuture(future, CALL_TIMEOUT_MS)
    }

    private fun text(result: ToolCallResult): String {
        val text = (result.content.first() as ContentBlock.Text).text
        assertFalse("The call must succeed: $text", result.isError)
        return text
    }

    private fun positionOf(file: String, needle: String): JsonObject {
        val source = sources().getValue(file)
        val offset = source.indexOf(needle)
        val line = source.substring(0, offset).count { it == '\n' } + 1
        val column = offset - source.lastIndexOf('\n', offset - 1)
        return buildJsonObject {
            put("file", "$ROOT/$PACKAGE/$file")
            put("line", line)
            put("column", column)
        }
    }

    private companion object {
        const val ROOT = "explain-functional-src"
        const val PACKAGE = "fx"
        const val CALL_TIMEOUT_MS = 60_000L

        fun sources(): Map<String, String> {
            // One more functional expression than the limit of the list.
            val many = (1..ExplainSymbolTool.MAX_IMPLEMENTATIONS + 1).joinToString("\n") {
                "    static Hn h$it = x -> x + $it;"
            }
            return mapOf(
                "Fn.java" to """
                    package fx;

                    public interface Fn {
                        int apply(String s);
                    }
                """.trimIndent(),
                "FnUsers.java" to """
                    package fx;

                    public class FnUsers {
                        Fn a = s -> s.length();
                        Fn b = Integer::parseInt;
                    }
                """.trimIndent(),
                "Gn.java" to """
                    package fx;

                    public interface Gn {
                        int apply(String s);
                    }
                """.trimIndent(),
                "GnUsers.java" to """
                    package fx;

                    public class GnUsers implements Gn {
                        public int apply(String s) { return 0; }
                        static Gn g = s -> 1;
                    }
                """.trimIndent(),
                "Hn.java" to "package fx;\n\npublic interface Hn {\n    int apply(int i);\n}\n",
                "HnUsers.java" to "package fx;\n\npublic class HnUsers {\n$many\n}\n",
            )
        }
    }
}
