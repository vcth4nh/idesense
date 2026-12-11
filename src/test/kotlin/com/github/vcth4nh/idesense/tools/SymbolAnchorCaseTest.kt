package com.github.vcth4nh.idesense.tools

import com.github.vcth4nh.idesense.handlers.SearchItemProvider
import com.github.vcth4nh.idesense.server.models.ContentBlock
import com.github.vcth4nh.idesense.tools.intelligence.ExplainSymbolTool
import com.github.vcth4nh.idesense.tools.models.ExplainSymbolResult
import com.github.vcth4nh.idesense.tools.models.SymbolMatch
import com.intellij.ide.actions.QualifiedNameProvider
import com.intellij.lang.Language
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.impl.FakePsiElement
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Platform tests for the case rule of the name anchors (#131). The classes are in a package,
 * so a plain name is no qualified name and the anchor uses the Go to Symbol search.
 */
class SymbolAnchorCaseTest : BasePlatformTestCase() {

    private val json = Json { ignoreUnknownKeys = true }

    override fun setUp() {
        super.setUp()
        myFixture.addFileToProject("demo/Handler.java", "package demo;\n\npublic class Handler {}\n")
        myFixture.addFileToProject("demo/Holder.java", "package demo;\n\npublic class Holder {\n    int handler;\n}\n")
        myFixture.addFileToProject("demo/Shape.java", "package demo;\n\npublic class Shape {}\n")
        IndexingTestUtil.waitUntilIndexesAreReady(project)
    }

    private fun explain(symbol: String): ExplainSymbolResult = runBlocking {
        val result = ExplainSymbolTool().execute(project, buildJsonObject { put("symbol", symbol) })
        val text = (result.content.first() as ContentBlock.Text).text
        assertFalse("The call must succeed: $text", result.isError)
        json.decodeFromString<ExplainSymbolResult>(text)
    }

    fun testASearchLocationCannotStandInForADeclaration() {
        val psiFile = myFixture.configureByText("Location.java", "class Location {}")
        val location = object : FakePsiElement() {
            override fun getContainingFile(): PsiFile = psiFile
            override fun getParent(): PsiElement = psiFile
            override fun getLanguage(): Language = Language.ANY
            override fun getName(): String = "Shape"
        }
        val provider = object : QualifiedNameProvider {
            override fun qualifiedNameToElement(fqn: String, project: Project): PsiElement? =
                location.takeIf { fqn == "demo.Shape" }
            override fun getQualifiedName(element: PsiElement): String? = null
            override fun adjustElementToCopy(element: PsiElement): PsiElement? = null
        }
        ExtensionTestUtil.maskExtensions(QualifiedNameProvider.EP_NAME, listOf(provider), testRootDisposable)
        var navigationRangeRequests = 0
        SearchItemProvider.EP.addExplicitExtension(psiFile.language, object : SearchItemProvider {
            override fun shortName(item: PsiElement) = location.name.takeIf { item === location }
            override fun match(item: PsiElement): SymbolMatch? {
                navigationRangeRequests++
                return null
            }
        }, testRootDisposable)

        val result = runBlocking {
            ExplainSymbolTool().execute(project, buildJsonObject { put("symbol", "demo.Shape") })
        }
        val text = (result.content.first() as ContentBlock.Text).text
        assertTrue("A search location cannot be analyzed as a declaration: $text", result.isError)
        assertTrue(text.contains("cannot analyze the Java declaration of 'demo.Shape'"))
        assertEquals("Resolve the search item’s source position before discarding it", 1, navigationRangeRequests)
    }

    fun testBackendPositionPreservesUtf16ColumnsAndRejectsOutOfRangePositions() {
        val file = myFixture.configureByText("positions.txt", "one\n😀symbol\n").virtualFile
        assertEquals(6, SemanticPosition.from(file, 2, 3)?.offset)
        assertNull(SemanticPosition.from(file, 2, 0))
        assertNull(SemanticPosition.from(file, 2, Int.MAX_VALUE))
        assertNull(SemanticPosition.from(file, Int.MAX_VALUE, 1))
    }

    // The field `handler` is not the class `Handler`.
    fun testADeclarationWithTheCaseOfTheNameWins() {
        val result = explain("Handler")

        assertNull("One declaration has this case: ${result.message}", result.candidates)
        assertEquals("demo.Handler", result.symbol?.qualifiedName)
    }

    // A name of a language that ignores case must stay usable: with no declaration in the case
    // of the query, the anchor takes the declaration with another case.
    fun testANameWithNoDeclarationOfItsCaseIsFoundWithoutCase() {
        val result = explain("shape")

        assertNull("One declaration has this name: ${result.message}", result.candidates)
        assertEquals("demo.Shape", result.symbol?.qualifiedName)
    }
}
