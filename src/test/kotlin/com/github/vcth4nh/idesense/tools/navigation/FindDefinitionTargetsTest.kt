package com.github.vcth4nh.idesense.tools.navigation

import com.github.vcth4nh.idesense.server.models.ContentBlock
import com.github.vcth4nh.idesense.server.models.ToolCallResult
import com.github.vcth4nh.idesense.testutil.JAVA_PROJECT_DESCRIPTOR
import com.github.vcth4nh.idesense.util.PsiUtils
import com.intellij.codeInsight.navigation.actions.GotoDeclarationHandler
import com.intellij.codeInsight.navigation.impl.NavigationActionResult
import com.intellij.codeInsight.navigation.impl.fromGTDProviders
import com.intellij.codeInsight.navigation.impl.gotoDeclaration
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.extensions.LoadingOrder
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.backend.navigation.impl.RawNavigationRequest
import com.intellij.platform.backend.navigation.impl.SourceNavigationRequest
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiMethod
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Callable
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
 * first handler with a result (fromGTDProviders). Else it takes the target element of the position
 * (TargetElementUtil.findTargetElement), or, when there is none, the candidates of the reference
 * (TargetElementUtil.getTargetCandidates). The tests compare the tool with the targets that the IDE
 * computes for Go to Declaration: one target, or the rows of its popup "Choose Declaration".
 */
class FindDefinitionTargetsTest : BasePlatformTestCase() {

    private lateinit var sourceRoot: VirtualFile

    override fun getProjectDescriptor(): LightProjectDescriptor = JAVA_PROJECT_DESCRIPTOR

    override fun setUp() {
        super.setUp()
        // The tool resolves a path through LocalFileSystem, so the files are on the disk.
        val root = Files.createDirectories(Path.of(project.basePath!!).resolve(ROOT))
        for ((path, text) in SOURCES) {
            Files.createDirectories(root.resolve(path).parent)
            Files.writeString(root.resolve(path), text)
        }
        sourceRoot = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(root)!!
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
        val result = definitionsAt(TARGETS, "one();")

        assertEquals(setOf("definitions"), result.keys)
        val entry = result.getValue("definitions").jsonArray.single().jsonObject
        assertEquals("$ROOT/$TARGETS", entry.getValue("file").jsonPrimitive.content)
        assertEquals("one | METHOD | probe.Targets#one | 6:10", row(entry))
    }

    // An ambiguous call: the reference resolves to no single method, and Go to Declaration lists the
    // candidates of the reference (TargetElementUtil.getTargetCandidates).
    fun testAReferenceWithSeveralCandidatesGivesEachCandidateInTheOrderOfTheIde() {
        val rows = rows(definitionsAt(TARGETS, "take(null);"))

        assertEquals(listOf("take | METHOD | probe.Targets#take(java.lang.String) | 4:10",
                            "take | METHOD | probe.Targets#take(java.lang.Integer) | 5:10"), rows)
        assertEquals(ideTargets(TARGETS, "take(null);"), toolTargets(TARGETS, "take(null);"))
    }

    // The first handler with a result gives two targets; the tool keeps both, in the order of the handler.
    fun testAHandlerWithSeveralTargetsGivesEachTargetInTheOrderOfTheHandler() {
        GotoDeclarationHandler.EP_NAME.point.registerExtension(TwoTargetsHandler(), LoadingOrder.FIRST, testRootDisposable)

        val rows = rows(definitionsAt(TARGETS, "viaHandler();"))

        assertEquals(listOf("second | METHOD | probe.Targets#second | 8:10",
                            "first | METHOD | probe.Targets#first | 7:10"), rows)
        assertEquals(ideTargets(TARGETS, "viaHandler();"), toolTargets(TARGETS, "viaHandler();"))
    }

    fun testJavaPositionsGiveTheTargetsOfTheIde() = assertSameAsIde(JAVA, JAVA_POSITIONS)

    fun testKotlinPositionsGiveTheTargetsOfTheIde() = assertSameAsIde(KOTLIN, KOTLIN_POSITIONS)

    // At the name of a class in a constructor call, the IDE goes to the constructor: the flags of Go to
    // Declaration hold NEW_AS_CONSTRUCTOR (JavaTargetElementEvaluator.getAllAdditionalFlags). The tool
    // takes the target of the reference, the class, because the step of the reference comes before the
    // step of TargetElementUtil.findTargetElement.
    fun testAJavaConstructorCallGivesTheClassAndTheIdeGivesTheConstructor() {
        assertEquals(listOf("More.java 9:5"), ideTargets(JAVA, "new More(2);", 4))
        assertEquals(listOf("More.java 5:7"), toolTargets(JAVA, "new More(2);", 4))
    }

    fun testAPositionWithNoTargetGivesTheErrorOfBefore() {
        val result = runBlocking { FindDefinitionTool().execute(project, positionOf(TARGETS, "// a comment", offsetInNeedle = 3)) }

        assertTrue(result.isError)
        assertEquals("Could not resolve symbol definition", result.structuredContent?.get("message")?.jsonPrimitive?.content)
    }

    // The other tools that call resolveTargetElement keep its one target.
    fun testResolveTargetElementKeepsOneTarget() {
        GotoDeclarationHandler.EP_NAME.point.registerExtension(TwoTargetsHandler(), LoadingOrder.FIRST, testRootDisposable)

        assertEquals("second", (PsiUtils.resolveTargetElement(leafAt(TARGETS, "viaHandler();")) as PsiMethod).name)
        assertNull(PsiUtils.resolveTargetElement(leafAt(TARGETS, "take(null);")))
    }

    /**
     * The tool gives the targets of the IDE at each position (a needle of [path] and the shift of the
     * position in the needle). Only the unresolved name has no target.
     */
    private fun assertSameAsIde(path: String, positions: List<Pair<String, Int>>) {
        val ide = positions.map { (needle, shift) -> "$needle @$shift -> ${ideTargets(path, needle, shift)}" }
        val tool = positions.map { (needle, shift) -> "$needle @$shift -> ${toolTargets(path, needle, shift)}" }

        assertEquals(ide.joinToString("\n"), tool.joinToString("\n"))
        assertEquals(listOf("missing()"), positions.filter { (needle, shift) -> ideTargets(path, needle, shift).isEmpty() }.map { it.first })
    }

    private fun definitionsAt(path: String, needle: String): JsonObject {
        val result = runBlocking { FindDefinitionTool().execute(project, positionOf(path, needle)) }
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

    /** The targets of the tool at a position as `file line:column`; none for the error of no target. */
    private fun toolTargets(path: String, needle: String, offsetInNeedle: Int = 0): List<String> {
        val result = runBlocking { FindDefinitionTool().execute(project, positionOf(path, needle, offsetInNeedle)) }
        val json = Json.parseToJsonElement(text(result)).jsonObject
        if (result.isError) {
            assertEquals("$needle: $json", "Could not resolve symbol definition", json["message"]?.jsonPrimitive?.content)
            return emptyList()
        }
        return json.getValue("definitions").jsonArray.map {
            val entry = it.jsonObject
            "${entry.getValue("file").jsonPrimitive.content.substringAfterLast('/')} " +
                "${entry.getValue("line").jsonPrimitive.int}:${entry.getValue("column").jsonPrimitive.int}"
        }
    }

    /**
     * The targets of Go to Declaration at a position as `file line:column`, as the IDE computes them
     * (GotoDeclarationOnlyHandler2: fromGTDProviders, else gotoDeclaration, then the place where each
     * target of the result navigates).
     */
    private fun ideTargets(path: String, needle: String, offsetInNeedle: Int = 0): List<String> {
        val file = psiFile(path)
        myFixture.openFileInEditor(file.virtualFile)
        val offset = SOURCES.getValue(path).indexOf(needle) + offsetInNeedle
        val editor = myFixture.editor
        // The IDE computes the result and its navigation requests on a background thread.
        return ApplicationManager.getApplication().executeOnPooledThread(Callable {
            ReadAction.compute<List<String>, Throwable> {
                val data = fromGTDProviders(project, editor, offset) ?: gotoDeclaration(file, offset)
                val requestors = when (val result = data?.result()) {
                    null -> emptyList()
                    is NavigationActionResult.SingleTarget -> listOf(result.requestor)
                    is NavigationActionResult.MultipleTargets -> result.targets.map { it.requestor }
                }
                requestors.map { requestor ->
                    val (file, target) = when (val request = requestor.navigationRequest()) {
                        is SourceNavigationRequest -> request.file to request.offsetMarker!!.startOffset
                        // A Navigatable that navigates by itself, for example a Java class.
                        is RawNavigationRequest -> (request.navigatable as PsiElement).let { it.containingFile.virtualFile to it.textOffset }
                        else -> error("$needle: a navigation request of the class ${request?.javaClass}")
                    }
                    val document = FileDocumentManager.getInstance().getDocument(file)!!
                    val line = document.getLineNumber(target)
                    "${file.name} ${line + 1}:${target - document.getLineStartOffset(line) + 1}"
                }
            }
        }).get()
    }

    private fun psiFile(path: String): PsiFile =
        PsiManager.getInstance(project).findFile(sourceRoot.findFileByRelativePath(path)!!)!!

    private fun leafAt(path: String, needle: String): PsiElement = psiFile(path).findElementAt(SOURCES.getValue(path).indexOf(needle))!!

    private fun positionOf(path: String, needle: String, offsetInNeedle: Int = 0): JsonObject {
        val lines = SOURCES.getValue(path).lines()
        val index = lines.indexOfFirst { it.contains(needle) }
        return buildJsonObject {
            put("file", "$ROOT/$path")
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
        private const val TARGETS = "probe/Targets.java"
        private const val JAVA = "probe/More.java"
        private const val KOTLIN = "probe/KBox.kt"

        private val SOURCES = mapOf(
            TARGETS to """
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
            """.trimIndent() + "\n",
            "probe/other/Helper.java" to """
                package probe.other;

                public class Helper {
                    public static void help() {}
                }
            """.trimIndent() + "\n",
            JAVA to """
                package probe;

                import probe.other.Helper;

                class More {
                    int count;
                    interface Job { void run(); }
                    More() {}
                    More(int n) {}
                    void take(String s) {}
                    void take(Integer i) {}
                    void one() {}

                    void calls() {
                        int local = 1;
                        Helper helper = null;
                        var box = new More();
                        Job job = () -> {};
                        new More(2);
                        one();
                        take("s");
                        take(null);
                        count = local;
                        missing();
                    }
                }
            """.trimIndent() + "\n",
            KOTLIN to """
                package probe

                import probe.other.Helper

                class KBox(val size: Int) {
                    constructor() : this(0)
                    var count = 0
                    fun one(n: Int = 0) {}
                    fun take(s: String?) {}
                    fun take(i: Int?) {}

                    fun calls(helper: Helper?) {
                        val local = 1
                        KBox(2)
                        one()
                        take("s")
                        take(null)
                        count = local
                        missing()
                    }
                }
            """.trimIndent() + "\n",
        )

        // A call with one declaration, an overloaded call that resolves, an ambiguous call, a field, a
        // local variable, an import, a class name as a type, an unresolved name. Then two positions with
        // no reference where the IDE has one target (TargetElementUtil.findTargetElement): the keyword
        // `var` and the arrow of a lambda. The constructor call has its own test.
        private val JAVA_POSITIONS = listOf(
            "one();" to 0, "take(\"s\");" to 0, "take(null);" to 0, "count = local;" to 0,
            "count = local;" to 8, "import probe.other.Helper;" to 19, "Helper helper" to 0, "missing()" to 0,
            "var box" to 0, "() -> {}" to 3,
        )
        // A constructor call, a call with one declaration, an overloaded call that resolves, an
        // ambiguous call, a property, a local variable, an import, a class name as a type, an unresolved name.
        private val KOTLIN_POSITIONS = listOf(
            "KBox(2)" to 0, "one()" to 0, "take(\"s\")" to 0, "take(null)" to 0, "count = local" to 0,
            "count = local" to 8, "import probe.other.Helper" to 19, "Helper?)" to 0, "missing()" to 0,
        )
    }
}
