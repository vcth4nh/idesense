package com.github.vcth4nh.idesense.tools

import com.github.vcth4nh.idesense.handlers.DefinitionProvider
import com.github.vcth4nh.idesense.handlers.SearchItemProvider
import com.github.vcth4nh.idesense.server.models.ContentBlock
import com.github.vcth4nh.idesense.server.models.ToolCallResult
import com.github.vcth4nh.idesense.testutil.DiskSourceRoots
import com.github.vcth4nh.idesense.testutil.JAVA_PROJECT_DESCRIPTOR
import com.github.vcth4nh.idesense.tools.models.SymbolMatch
import com.github.vcth4nh.idesense.tools.navigation.CallHierarchyTool
import com.github.vcth4nh.idesense.tools.navigation.DataFlowTool
import com.github.vcth4nh.idesense.tools.navigation.FindImplementationsTool
import com.github.vcth4nh.idesense.tools.navigation.FindSuperMethodsTool
import com.github.vcth4nh.idesense.tools.navigation.TypeHierarchyTool
import com.github.vcth4nh.idesense.tools.refactoring.RenameSymbolTool
import com.intellij.ide.actions.QualifiedNameProvider
import com.intellij.lang.Language
import com.intellij.lang.java.JavaLanguage
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.impl.FakePsiElement
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * A tool with no backend adapter has no support for a language that a backend adapter serves
 * (C/C++ in CLion Nova). A fake adapter for Java makes Java such a language here. The sources are
 * on the disk, because a tool finds the file of a position only on the local file system.
 */
class BackendLanguageSupportTest : BasePlatformTestCase() {

    private val json = Json { ignoreUnknownKeys = true }
    private lateinit var roots: DiskSourceRoots

    override fun getProjectDescriptor(): LightProjectDescriptor = JAVA_PROJECT_DESCRIPTOR

    override fun setUp() {
        super.setUp()
        roots = DiskSourceRoots(module)
        roots.add(SRC)
        roots.write(FILE, SOURCE)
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

    fun testEachToolWithNoAdapterSaysSoAtAPosition() {
        DefinitionProvider.EP.addExplicitExtension(JavaLanguage.INSTANCE, DefinitionProvider { _, _, _ -> emptyList() }, testRootDisposable)
        val position = position("public double area()", "area")
        val calls = listOf(
            FindImplementationsTool() to position,
            FindSuperMethodsTool() to position,
            TypeHierarchyTool() to position,
            CallHierarchyTool() to position.with("direction", "callers"),
            DataFlowTool() to position.with("direction", "to_here"),
            // The present name gives an error before a change, also on the code before this check.
            RenameSymbolTool() to position.with("newName", "area"),
        )

        for ((tool, arguments) in calls) {
            assertEquals(tool.name, "${tool.name} has no Java support.", errorMessage(run(tool, arguments)))
        }
    }

    fun testEachToolWithNoAdapterSaysSoForASymbolAtItsSearchLocation() {
        val psiFile = myFixture.configureByText("Location.java", "class Location {}")
        val location = object : FakePsiElement() {
            override fun getContainingFile(): PsiFile = psiFile
            override fun getParent(): PsiElement = psiFile
            override fun getLanguage(): Language = Language.ANY
            override fun getName(): String = "Location"
        }
        val provider = object : QualifiedNameProvider {
            override fun qualifiedNameToElement(fqn: String, project: Project): PsiElement? =
                location.takeIf { fqn == SYMBOL }
            override fun getQualifiedName(element: PsiElement): String? = null
            override fun adjustElementToCopy(element: PsiElement): PsiElement? = null
        }
        ExtensionTestUtil.maskExtensions(QualifiedNameProvider.EP_NAME, listOf(provider), testRootDisposable)
        SearchItemProvider.EP.addExplicitExtension(JavaLanguage.INSTANCE, object : SearchItemProvider {
            override fun shortName(item: PsiElement) = location.name.takeIf { item === location }
            override fun match(item: PsiElement): SymbolMatch? = null
        }, testRootDisposable)
        val symbol = buildJsonObject { put("symbol", SYMBOL) }
        val calls = listOf(
            TypeHierarchyTool() to buildJsonObject { put("className", SYMBOL) },
            CallHierarchyTool() to symbol.with("direction", "callers"),
            DataFlowTool() to symbol.with("direction", "to_here"),
        )

        for ((tool, arguments) in calls) {
            assertEquals(tool.name, "${tool.name} has no Java support.", errorMessage(run(tool, arguments)))
        }
    }

    private fun run(tool: AbstractMcpTool, arguments: JsonObject): ToolCallResult = runBlocking { tool.execute(project, arguments) }

    private fun text(result: ToolCallResult): String = (result.content.single() as ContentBlock.Text).text

    /** The message of a `tool_error` result. */
    private fun errorMessage(result: ToolCallResult): String {
        assertTrue("The call must fail: ${text(result)}", result.isError)
        val body = json.parseToJsonElement(text(result)).jsonObject
        assertEquals(text(result), "tool_error", body["error"]?.jsonPrimitive?.content)
        return body["message"]!!.jsonPrimitive.content
    }

    private fun JsonObject.with(key: String, value: String) = buildJsonObject {
        this@with.forEach { (k, v) -> put(k, v) }
        put(key, value)
    }

    /** The position of [name] in the first occurrence of [context] in [SOURCE]. */
    private fun position(context: String, name: String): JsonObject {
        val start = SOURCE.indexOf(context)
        assertTrue(context, start >= 0)
        val offset = start + context.indexOf(name)
        return buildJsonObject {
            put("file", FILE)
            put("line", SOURCE.substring(0, offset).count { it == '\n' } + 1)
            put("column", offset - (SOURCE.lastIndexOf('\n', offset - 1) + 1) + 1)
        }
    }

    private companion object {
        const val SRC = "backend-language-src"
        const val FILE = "$SRC/demo/Shapes.java"
        const val SYMBOL = "demo.Location"

        val SOURCE = """
            package demo;

            interface Shape {
                double area();
            }

            class Circle implements Shape {
                public double area() {
                    return 1;
                }
            }
        """.trimIndent() + "\n"
    }
}
