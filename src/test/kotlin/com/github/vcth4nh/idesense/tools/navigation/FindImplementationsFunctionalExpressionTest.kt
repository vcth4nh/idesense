package com.github.vcth4nh.idesense.tools.navigation

import com.github.vcth4nh.idesense.server.models.ContentBlock
import com.github.vcth4nh.idesense.server.models.ToolCallResult
import com.github.vcth4nh.idesense.testutil.JAVA_PROJECT_DESCRIPTOR
import com.github.vcth4nh.idesense.tools.models.ImplementationLocation
import com.github.vcth4nh.idesense.tools.models.ImplementationResult
import com.intellij.codeInsight.navigation.GotoTargetHandler
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFunctionalExpression
import com.intellij.psi.PsiManager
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
 * Platform tests for #386: the row of a Java lambda (kind `LAMBDA`) or method reference (kind
 * `METHOD_REFERENCE`) of ide_find_implementations has the text of the Go to Implementation list
 * of the IDE as its name, as a row with no name has since #277.
 */
class FindImplementationsFunctionalExpressionTest : BasePlatformTestCase() {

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

    /** Pins the name of each row to the function of the IDE, not to a copied text. */
    fun testRowNameIsTheTextOfTheGoToImplementationList() {
        val expected = offEdt { ReadAction.compute<Map<String, String>, RuntimeException> { listTextsOfExpressions() } }
        val names = implementations().associate { "${it.line}:${it.column}" to it.name }

        assertEquals("The sources have four functional expressions", EXPRESSIONS.size, expected.size)
        for ((position, listText) in expected) {
            assertEquals("The row at $position", listText, names[position])
        }
    }

    fun testRowsOfALambdaAndOfAMethodReference() {
        assertEquals(
            setOf(
                "x -> {...} in plain() in Lambdas | LAMBDA | null | 7:25",
                "y -> {...} in block() in Lambdas | LAMBDA | null | 11:25",
                "s -> {...} in nested() in Lambdas | LAMBDA | null | 17:24",
                "Integer::parseInt in reference() in Lambdas | METHOD_REFERENCE | java.lang.Integer#parseInt(java.lang.String) | 21:24",
            ),
            implementations().map(::row).toSet()
        )
    }

    private fun implementations(): List<ImplementationLocation> {
        val text = text(offEdt { FindImplementationsTool().execute(project, positionOf("Fn.java", "Fn")) })
        return json.decodeFromString<ImplementationResult>(text).implementations
    }

    /** Position (line:column) to list text, for each expression of [EXPRESSIONS]. */
    private fun listTextsOfExpressions(): Map<String, String> {
        val file = "Lambdas.java"
        val source = SOURCES.getValue(file)
        val psiFile = PsiManager.getInstance(project).findFile(sourceRoot.findFileByRelativePath("$PACKAGE/$file")!!)!!
        return EXPRESSIONS.associate { needle ->
            val offset = source.indexOf(needle)
            val expression = PsiTreeUtil.getParentOfType(psiFile.findElementAt(offset), PsiFunctionalExpression::class.java, false)!!
            val (line, column) = lineAndColumn(source, offset)
            "$line:$column" to GotoTargetHandler.computePresentation(expression, false).presentableText
        }
    }

    private fun row(location: ImplementationLocation): String =
        "${location.name} | ${location.kind} | ${location.qualifiedName} | ${location.line}:${location.column}"

    private fun <T> offEdt(call: suspend () -> T): T {
        val future = ApplicationManager.getApplication().executeOnPooledThread(Callable { runBlocking { call() } })
        return PlatformTestUtil.waitForFuture(future, CALL_TIMEOUT_MS)
    }

    private fun text(result: ToolCallResult): String {
        val text = (result.content.first() as ContentBlock.Text).text
        assertFalse("The call must succeed: $text", result.isError)
        return text
    }

    private fun lineAndColumn(source: String, offset: Int): Pair<Int, Int> =
        (source.substring(0, offset).count { it == '\n' } + 1) to (offset - source.lastIndexOf('\n', offset - 1))

    private fun positionOf(file: String, needle: String): JsonObject {
        val source = SOURCES.getValue(file)
        val (line, column) = lineAndColumn(source, source.indexOf(needle))
        return buildJsonObject {
            put("file", "$ROOT/$PACKAGE/$file")
            put("line", line)
            put("column", column)
        }
    }

    private companion object {
        const val ROOT = "functional-src"
        const val PACKAGE = "lambdas"
        const val CALL_TIMEOUT_MS = 60_000L

        /** The start of each functional expression of `Fn` in Lambdas.java. */
        val EXPRESSIONS = listOf("x -> x + 1", "y -> {", "s -> s.length()", "Integer::parseInt")

        val SOURCES = mapOf(
            "Fn.java" to """
                package lambdas;

                public interface Fn<T> {
                    int apply(T t);
                }
            """.trimIndent(),
            "Maker.java" to """
                package lambdas;

                public interface Maker {
                    Fn<String> make();
                }
            """.trimIndent(),
            "Lambdas.java" to """
                package lambdas;

                public class Lambdas {
                    static void register(Maker maker) {}

                    void plain() {
                        Fn<Integer> a = x -> x + 1;
                    }

                    void block() {
                        Fn<Integer> b = y -> {
                            return y * 2;
                        };
                    }

                    void nested() {
                        register(() -> s -> s.length());
                    }

                    void reference() {
                        Fn<String> d = Integer::parseInt;
                    }
                }
            """.trimIndent(),
        )
    }
}
