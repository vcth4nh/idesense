package com.github.vcth4nh.idesense.tools.navigation

import com.github.vcth4nh.idesense.server.models.ContentBlock
import com.github.vcth4nh.idesense.server.models.ToolCallResult
import com.github.vcth4nh.idesense.tools.intelligence.ExplainSymbolTool
import com.github.vcth4nh.idesense.tools.models.DefinitionResult
import com.github.vcth4nh.idesense.tools.models.DefinitionsResult
import com.github.vcth4nh.idesense.tools.models.ExplainSymbolResult
import com.intellij.lang.java.JavaLanguage
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiAnnotation
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiField
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiTypes
import com.intellij.psi.augment.PsiAugmentProvider
import com.intellij.psi.impl.light.LightMethodBuilder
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
import kotlinx.serialization.json.put

/**
 * ide_find_definition and ide_explain_symbol on a use of an item that a Rust macro call makes
 * (#188). RustRover keeps the item in a file of its own. The navigation element of the item is
 * the token of its name in the macro call, or the path of the macro when the macro writes the
 * name itself (the enum `Rule` of the attribute `#[ruff_macros::map_codes]` in ruff). Neither
 * has a name. Go to Declaration goes to that navigation element. The result gives that position,
 * with the name, the kind and the qualified name of the item.
 *
 * The test platform has no Rust plugin. An augment provider gives the class `Feature` two light
 * methods, as Lombok does: `f1_sjis` goes to the name token of the field `f1_sjis`, and `rule`
 * goes to the path `MapCodes` of an annotation.
 */
class MacroItemDeclarationTest : BasePlatformTestCase() {

    private val json = Json { ignoreUnknownKeys = true }
    private lateinit var sourceRoot: VirtualFile

    override fun setUp() {
        super.setUp()
        PsiAugmentProvider.EP_NAME.point.registerExtension(MacroLikeAugments(), testRootDisposable)
        // The tools resolve a path through LocalFileSystem, so the file is on the disk.
        val root = Files.createDirectories(Path.of(project.basePath!!).resolve(ROOT))
        Files.createDirectories(root.resolve("probe"))
        Files.writeString(root.resolve("probe/Feature.java"), SOURCE)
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

    fun testDefinitionOfAnItemThatGoesToANameTokenHasTheNameAndKindOfTheItem() {
        val definition = definitionAt(line = 12)

        assertEquals("f1_sjis | METHOD | probe.Feature#f1_sjis | 6:12", row(definition))
    }

    fun testDefinitionOfAnItemThatGoesToAPathHasTheNameAndKindOfTheItem() {
        val definition = definitionAt(line = 13)

        assertEquals("rule | METHOD | probe.Feature#rule | 8:6", row(definition))
    }

    fun testExplainSymbolOfAnItemThatGoesToAPathHasTheNameAndKindOfTheItem() {
        val symbol = json.decodeFromString<ExplainSymbolResult>(text(runBlocking { ExplainSymbolTool().execute(project, positionAt(line = 13)) })).symbol

        assertEquals("rule | METHOD | probe.Feature#rule | 8:6", row(symbol!!))
    }

    private fun definitionAt(line: Int): DefinitionResult =
        json.decodeFromString<DefinitionsResult>(text(runBlocking { FindDefinitionTool().execute(project, positionAt(line)) }))
            .definitions.single()

    /** The position of the call in [line] of [SOURCE]: the first character after the indent. */
    private fun positionAt(line: Int): JsonObject = buildJsonObject {
        put("file", "$ROOT/probe/Feature.java")
        put("line", line)
        put("column", SOURCE.lines()[line - 1].indexOfFirst { !it.isWhitespace() } + 1)
    }

    private fun text(result: ToolCallResult): String {
        val text = (result.content.first() as ContentBlock.Text).text
        assertFalse("The call must succeed: $text", result.isError)
        return text
    }

    private fun row(d: DefinitionResult) = "${d.name} | ${d.kind} | ${d.qualifiedName} | ${d.line}:${d.column}"

    private class MacroLikeAugments : PsiAugmentProvider() {
        override fun <Psi : PsiElement> getAugments(element: PsiElement, type: Class<Psi>, nameHint: String?): List<Psi> {
            if (type != PsiMethod::class.java || element !is PsiClass || element.name != "Feature") return emptyList()
            // Not element.fields or element.methods: they ask the augment providers again.
            val nameToken = PsiTreeUtil.findChildOfType(element, PsiField::class.java)!!.nameIdentifier
            val path = PsiTreeUtil.findChildOfType(element, PsiAnnotation::class.java)!!.nameReferenceElement!!
            @Suppress("UNCHECKED_CAST")
            return listOf(lightMethod(element, "f1_sjis", nameToken), lightMethod(element, "rule", path)) as List<Psi>
        }

        private fun lightMethod(owner: PsiClass, name: String, navigation: PsiElement): PsiMethod =
            LightMethodBuilder(owner.manager, JavaLanguage.INSTANCE, name)
                .setContainingClass(owner)
                .setMethodReturnType(PsiTypes.voidType())
                .also { it.navigationElement = navigation }
    }

    private companion object {
        const val ROOT = "macroitem"

        // Line 6: the name token (12). Line 8: the path (6). Lines 12 and 13: the calls.
        val SOURCE = """
            package probe;

            @interface MapCodes {}

            class Feature {
                Object f1_sjis;

                @MapCodes
                void codeToRule() {}

                void use() {
                    f1_sjis();
                    rule();
                }
            }
        """.trimIndent() + "\n"
    }
}
