package com.github.vcth4nh.idesense.tools.navigation

import com.github.vcth4nh.idesense.server.models.ContentBlock
import com.github.vcth4nh.idesense.server.models.ToolCallResult
import com.github.vcth4nh.idesense.tools.intelligence.ExplainSymbolTool
import com.github.vcth4nh.idesense.tools.models.ExplainSymbolResult
import com.github.vcth4nh.idesense.tools.models.ImplementationLocation
import com.github.vcth4nh.idesense.tools.models.ImplementationResult
import com.github.vcth4nh.idesense.util.PsiUtils
import com.intellij.codeInsight.navigation.GotoTargetHandler
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.searches.DefinitionsScopedSearch
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Callable
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Platform tests for #277: an implementation that has no name (a Java anonymous class, a Kotlin
 * object expression) is a row of ide_find_implementations and of the `implementations` list of
 * ide_explain_symbol. Its name is the text of the Go to Implementation list of the IDE, and it has
 * no qualified name.
 *
 * The calls run on a pooled thread: the Kotlin search refuses the EDT ("Analysis is not allowed:
 * Called in the EDT thread").
 */
class FindImplementationsNoNameTest : BasePlatformTestCase() {

    private val json = Json { ignoreUnknownKeys = true }
    private lateinit var sourceRoot: VirtualFile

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

    fun testJavaAnonymousClassesAreRows() {
        val text = text(offEdt { FindImplementationsTool().execute(project, positionOf("Api.java", "Api")) })
        val result = json.decodeFromString<ImplementationResult>(text)

        assertEquals(
            setOf(
                "NamedApi | CLASS | $PACKAGE.NamedApi | 3:14",
                "Anonymous in make() in JHolder | CLASS | null | 9:20",
                "Anonymous in field in JHolder | CLASS | null | 4:21",
            ),
            result.implementations.map(::row).toSet()
        )
        assertEquals(3, result.totalCollected)
    }

    fun testRowWithNoNameHasANullQualifiedNameInTheJson() {
        val text = text(offEdt { FindImplementationsTool().execute(project, positionOf("Api.java", "Api")) })
        val rows = Json.parseToJsonElement(text).jsonObject.getValue("implementations").jsonArray.map { it.jsonObject }
        val anonymous = rows.single { it.getValue("name").jsonPrimitive.content == "Anonymous in field in JHolder" }

        assertTrue("The row must hold the key qualifiedName: $anonymous", anonymous.containsKey("qualifiedName"))
        assertEquals(JsonNull, anonymous.getValue("qualifiedName"))
    }

    fun testKotlinObjectExpressionIsARow() {
        val text = text(offEdt { FindImplementationsTool().execute(project, positionOf("KApi.kt", "KApi")) })

        assertEquals(
            setOf(
                "KNamed | CLASS | $PACKAGE.KNamed | 3:7",
                "KHolder.kt | OBJECT | null | 4:16",
            ),
            json.decodeFromString<ImplementationResult>(text).implementations.map(::row).toSet()
        )
    }

    fun testKotlinObjectExpressionForAJavaInterfaceIsARow() {
        val text = text(offEdt { FindImplementationsTool().execute(project, positionOf("Listener.java", "Listener")) })

        assertEquals(
            setOf("Anonymous in getProp() in KForJava | CLASS | null | 4:16"),
            json.decodeFromString<ImplementationResult>(text).implementations.map(::row).toSet()
        )
    }

    /** Pins the name of a row with no name to the function of the IDE, not to a copied text. */
    fun testRowNameIsTheTextOfTheGoToImplementationList() {
        var checked = 0
        for ((file, needle) in listOf("Api.java" to "Api", "KApi.kt" to "KApi", "Listener.java" to "Listener")) {
            val expected = offEdt { ReadAction.compute<Map<String, String>, RuntimeException> { listTextsOfHitsWithNoName(file, needle) } }
            val text = text(offEdt { FindImplementationsTool().execute(project, positionOf(file, needle)) })
            val names = json.decodeFromString<ImplementationResult>(text).implementations
                .associate { "${it.line}:${it.column}" to it.name }
            for ((position, listText) in expected) {
                assertEquals("The row at $file $position", listText, names[position])
                checked++
            }
        }
        assertEquals("The sources have four implementations with no name", 4, checked)
    }

    fun testExplainSymbolListsTheImplementationsWithNoName() {
        val text = text(offEdt { ExplainSymbolTool().execute(project, positionOf("Api.java", "Api")) })

        assertEquals(
            setOf(
                "NamedApi | CLASS | $PACKAGE.NamedApi | 3:14",
                "Anonymous in make() in JHolder | CLASS | null | 9:20",
                "Anonymous in field in JHolder | CLASS | null | 4:21",
            ),
            json.decodeFromString<ExplainSymbolResult>(text).implementations.orEmpty().map(::row).toSet()
        )
    }

    /** Position (line:column) to list text, for each hit of the search that has no name. */
    private fun listTextsOfHitsWithNoName(file: String, needle: String): Map<String, String> {
        val source = SOURCES.getValue(file)
        val psiFile = PsiManager.getInstance(project).findFile(sourceRoot.findFileByRelativePath("$PACKAGE/$file")!!)!!
        val target = PsiUtils.resolveTargetElement(psiFile.findElementAt(source.indexOf(needle))!!)!!
        val scope = GlobalSearchScope.projectScope(project)
        val texts = mutableMapOf<String, String>()
        DefinitionsScopedSearch.search(target, scope, true).forEach { hit ->
            if ((hit as? PsiNamedElement)?.name.isNullOrBlank()) {
                val document = PsiDocumentManager.getInstance(project).getDocument(hit.containingFile)!!
                val line = document.getLineNumber(hit.textOffset)
                val column = hit.textOffset - document.getLineStartOffset(line) + 1
                texts["${line + 1}:$column"] = GotoTargetHandler.computePresentation(hit, false).presentableText
            }
            true
        }
        return texts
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

    private fun positionOf(file: String, needle: String): JsonObject {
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

    private companion object {
        const val ROOT = "noname-src"
        const val PACKAGE = "noname"
        const val CALL_TIMEOUT_MS = 60_000L

        val SOURCES = mapOf(
            "Api.java" to """
                package noname;

                public interface Api {
                    void run();
                }
            """.trimIndent(),
            "NamedApi.java" to """
                package noname;

                public class NamedApi implements Api {
                    public void run() {}
                }
            """.trimIndent(),
            "JHolder.java" to """
                package noname;

                public class JHolder {
                    Api field = new Api() {
                        public void run() {}
                    };

                    Api make() {
                        return new Api() {
                            public void run() {}
                        };
                    }
                }
            """.trimIndent(),
            "KApi.kt" to """
                package noname

                interface KApi {
                    fun run()
                }
            """.trimIndent(),
            "KNamed.kt" to """
                package noname

                class KNamed : KApi {
                    override fun run() {}
                }
            """.trimIndent(),
            "KHolder.kt" to """
                package noname

                class KHolder {
                    val prop = object : KApi {
                        override fun run() {}
                    }
                }
            """.trimIndent(),
            "Listener.java" to """
                package noname;

                public interface Listener {
                    void run();
                }
            """.trimIndent(),
            "KForJava.kt" to """
                package noname

                class KForJava {
                    val prop = object : Listener {
                        override fun run() {}
                    }
                }
            """.trimIndent(),
        )
    }
}
