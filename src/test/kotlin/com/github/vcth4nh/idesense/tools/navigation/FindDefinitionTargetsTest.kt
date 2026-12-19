package com.github.vcth4nh.idesense.tools.navigation

import com.github.vcth4nh.idesense.server.models.ContentBlock
import com.github.vcth4nh.idesense.server.models.ToolCallResult
import com.github.vcth4nh.idesense.util.PsiUtils
import com.intellij.codeInsight.navigation.actions.GotoDeclarationHandler
import com.intellij.codeInsight.navigation.impl.NavigationActionResult
import com.intellij.codeInsight.navigation.impl.fromGTDProviders
import com.intellij.codeInsight.navigation.impl.gotoDeclaration
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.extensions.LoadingOrder
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiMethod
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * ide_find_definition gives each target of Go to Declaration at a position, in the order of the IDE
 * (#478, #178). The IDE asks the GotoDeclarationHandler extensions first and takes all targets of the
 * first handler with a result (fromGTDProviders). Else it takes the target of the reference at the
 * position, or, when the reference resolves to no single element, its candidates
 * (TargetElementUtil.getTargetCandidates). The tests compare the tool with the list that the IDE
 * computes for its popup "Choose Declaration".
 */
class FindDefinitionTargetsTest : BasePlatformTestCase() {

    private lateinit var sourceRoot: VirtualFile

    override fun setUp() {
        super.setUp()
        // The tool resolves a path through LocalFileSystem, so the file is on the disk.
        val root = Files.createDirectories(Path.of(project.basePath!!).resolve(ROOT).resolve("probe"))
        Files.writeString(root.resolve("Targets.java"), SOURCE)
        sourceRoot = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(root.parent)!!
        PsiTestUtil.addSourceRoot(module, sourceRoot)
        IndexingTestUtil.waitUntilIndexesAreReady(project)
    }

    override fun tearDown() {
        try {
            PsiTestUtil.removeSourceRoot(module, sourceRoot)
            val dir = Path.of(project.basePath!!).resolve(ROOT)
            if (Files.exists(dir)) Files.walk(dir).use { it.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    fun testOneTargetGivesAListWithOneEntry() {
        val result = definitionsAt("one();")

        assertEquals(setOf("definitions"), result.keys)
        val entry = result.getValue("definitions").jsonArray.single().jsonObject
        assertEquals("$ROOT/probe/Targets.java", entry.getValue("file").jsonPrimitive.content)
        assertEquals("one | METHOD | probe.Targets#one | 6:10", row(entry))
    }

    // An ambiguous call: the reference resolves to no single method, and Go to Declaration lists the
    // candidates of the reference (TargetElementUtil.getTargetCandidates).
    fun testAReferenceWithSeveralCandidatesGivesEachCandidateInTheOrderOfTheIde() {
        val rows = rows(definitionsAt("take(null);"))

        assertEquals(listOf("take | METHOD | probe.Targets#take(String) | 4:10",
                            "take | METHOD | probe.Targets#take(Integer) | 5:10"), rows)
        assertEquals(ideTargets("take(null);"), rows.map { it.substringAfterLast(" | ") })
    }

    // The first handler with a result gives two targets; the tool keeps both, in the order of the handler.
    fun testAHandlerWithSeveralTargetsGivesEachTargetInTheOrderOfTheHandler() {
        GotoDeclarationHandler.EP_NAME.point.registerExtension(TwoTargetsHandler(), LoadingOrder.FIRST, testRootDisposable)

        val rows = rows(definitionsAt("viaHandler();"))

        assertEquals(listOf("second | METHOD | probe.Targets#second | 8:10",
                            "first | METHOD | probe.Targets#first | 7:10"), rows)
        assertEquals(ideTargets("viaHandler();"), rows.map { it.substringAfterLast(" | ") })
    }

    fun testAPositionWithNoTargetGivesTheErrorOfBefore() {
        val result = runBlocking { FindDefinitionTool().execute(project, positionOf("// a comment", offsetInNeedle = 3)) }

        assertTrue(result.isError)
        assertEquals("Could not resolve symbol definition", result.structuredContent?.get("message")?.jsonPrimitive?.content)
    }

    // The other tools that call resolveTargetElement keep its one target.
    fun testResolveTargetElementKeepsOneTarget() {
        GotoDeclarationHandler.EP_NAME.point.registerExtension(TwoTargetsHandler(), LoadingOrder.FIRST, testRootDisposable)

        assertEquals("second", (PsiUtils.resolveTargetElement(leafAt("viaHandler();")) as PsiMethod).name)
        assertNull(PsiUtils.resolveTargetElement(leafAt("take(null);")))
    }

    private fun definitionsAt(needle: String): JsonObject {
        val result = runBlocking { FindDefinitionTool().execute(project, positionOf(needle)) }
        val text = text(result)
        assertFalse("The call must succeed: $text", result.isError)
        return Json.parseToJsonElement(text).jsonObject
    }

    private fun rows(result: JsonObject): List<String> {
        val list = result["definitions"]
        assertNotNull("The result must have the list 'definitions': $result", list)
        return list!!.jsonArray.map { row(it.jsonObject) }
    }

    private fun row(entry: JsonObject): String =
        "${entry.getValue("name").jsonPrimitive.content} | ${entry.getValue("kind").jsonPrimitive.content} | " +
            "${entry["qualifiedName"]?.jsonPrimitive?.content} | " +
            "${entry.getValue("line").jsonPrimitive.int}:${entry.getValue("column").jsonPrimitive.int}"

    /**
     * The targets of Go to Declaration at [needle] as `line:column`, as the IDE computes them for its popup
     * (GotoDeclarationOnlyHandler2: fromGTDProviders, else gotoDeclaration, then the targets of its result).
     */
    private fun ideTargets(needle: String): List<String> {
        val file = psiFile()
        myFixture.openFileInEditor(file.virtualFile)
        val offset = SOURCE.indexOf(needle)
        val data = fromGTDProviders(project, myFixture.editor, offset) ?: gotoDeclaration(file, offset)
        val targets = (data?.result() as NavigationActionResult.MultipleTargets).targets
        val document = PsiDocumentManager.getInstance(project).getDocument(file)!!
        return targets.map { target ->
            // The popup row shows the presentable text of the method, for example `take(String)`.
            val method = PsiTreeUtil.findChildrenOfType(file, PsiMethod::class.java)
                .single { it.presentation?.presentableText == target.presentation.presentableText }
            val offset = method.nameIdentifier!!.textOffset
            val line = document.getLineNumber(offset)
            "${line + 1}:${offset - document.getLineStartOffset(line) + 1}"
        }
    }

    private fun psiFile(): PsiFile =
        PsiManager.getInstance(project).findFile(sourceRoot.findFileByRelativePath("probe/Targets.java")!!)!!

    private fun leafAt(needle: String): PsiElement = psiFile().findElementAt(SOURCE.indexOf(needle))!!

    private fun positionOf(needle: String, offsetInNeedle: Int = 0): JsonObject {
        val lines = SOURCE.lines()
        val index = lines.indexOfFirst { it.contains(needle) }
        return buildJsonObject {
            put("file", "$ROOT/probe/Targets.java")
            put("line", index + 1)
            put("column", lines[index].indexOf(needle) + offsetInNeedle + 1)
        }
    }

    private fun text(result: ToolCallResult): String = (result.content.first() as ContentBlock.Text).text

    /** Gives the methods `second` and `first`, in this order, for the call of `viaHandler`. */
    private class TwoTargetsHandler : GotoDeclarationHandler {
        override fun getGotoDeclarationTargets(sourceElement: PsiElement?, offset: Int, editor: Editor?): Array<PsiElement>? {
            if (sourceElement?.text != "viaHandler") return null
            val owner = PsiTreeUtil.getParentOfType(sourceElement, PsiClass::class.java) ?: return null
            return arrayOf(owner.findMethodsByName("second", false).single(), owner.findMethodsByName("first", false).single())
        }
    }

    companion object {
        private const val ROOT = "deftargets"

        private val SOURCE = """
            package probe;

            class Targets {
                void take(String s) {}
                void take(Integer i) {}
                void one() {}
                void first() {}
                void second() {}
                void viaHandler() {}

                void calls() {
                    take(null);
                    one();
                    viaHandler();
                    // a comment
                }
            }
        """.trimIndent() + "\n"
    }
}
