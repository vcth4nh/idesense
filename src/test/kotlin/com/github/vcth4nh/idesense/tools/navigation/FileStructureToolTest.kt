package com.github.vcth4nh.idesense.tools.navigation

import com.github.vcth4nh.idesense.server.models.ContentBlock
import com.intellij.ide.projectView.PresentationData
import com.intellij.ide.structureView.StructureViewModel
import com.intellij.ide.structureView.StructureViewTreeElement
import com.intellij.ide.structureView.TreeBasedStructureViewBuilder
import com.intellij.ide.util.treeView.smartTree.ActionPresentationData
import com.intellij.ide.util.treeView.smartTree.Filter
import com.intellij.ide.util.treeView.smartTree.TreeElement
import com.intellij.lang.Language
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiMethod
import com.intellij.psi.impl.FakePsiElement
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import io.mockk.every
import io.mockk.mockk
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The line of a node in the outline of ide_file_structure is the line of its navigation element:
 * the Structure window goes there (#197). An example is the node `default` of a JavaScript
 * `export default { ... }` object: its element is not physical, its text offset is 0, and its
 * navigation element is the first member of the object. [NavigatesTo] has the same form.
 */
class FileStructureToolTest : BasePlatformTestCase() {

    fun testLineIsTheLineOfTheNavigationElement() {
        val file = myFixture.configureByText("A.java", "class A {\n\n    void m() {}\n}\n")
        val m = PsiTreeUtil.findChildOfType(file, PsiMethod::class.java)!!

        assertEquals(3, FileStructureTool.lineOf(project, NavigatesTo(target = m, parent = m), file))
    }

    // For example a compiled class and its source: the line stays a line of the file of the outline.
    fun testLineStaysTheLineOfTheElementWhenTheNavigationElementIsInAnotherFile() {
        val other = myFixture.addFileToProject("B.java", "class B {\n\n\n\n    void n() {}\n}\n")
        val n = PsiTreeUtil.findChildOfType(other, PsiMethod::class.java)!!
        val file = myFixture.configureByText("A.java", "class A {\n    void m() {}\n}\n")
        val m = PsiTreeUtil.findChildOfType(file, PsiMethod::class.java)!!

        assertEquals(2, FileStructureTool.lineOf(project, NavigatesTo(target = n, parent = m, offset = m.textOffset), file))
    }

    // RustRover keeps the item that a macro call makes in a file of its own, and its navigation
    // element is the name in the macro call. The line is the line of the macro call (#188, #190).
    // B.java stands for the file of the expansion.
    fun testLineIsTheLineOfTheNavigationElementWhenTheElementIsInAnotherFile() {
        val expansion = myFixture.addFileToProject("B.java", "class B {\n    void n() {}\n}\n")
        val n = PsiTreeUtil.findChildOfType(expansion, PsiMethod::class.java)!!
        val file = myFixture.configureByText("A.java", "class A {\n\n\n\n    void m() {}\n}\n")
        val m = PsiTreeUtil.findChildOfType(file, PsiMethod::class.java)!!

        assertEquals(5, FileStructureTool.lineOf(project, NavigatesTo(target = m, parent = n, offset = n.textOffset), file))
    }

    // The Structure tool window of RustRover shows the items that macro calls make by default: its
    // filter of these items (`RsMacroExpandedFilter`) is reverted, and the IDE does not apply it
    // until the user turns it on (#190). The test platform has no Rust plugin, so the file, the
    // model and the filter are stand-ins with the name and the form of the Rust ones.
    fun testRustItemOfAMacroCallIsInTheDefaultResult() {
        assertEquals(listOf("main()", "f1_sjis()"), rustOutline(show = null))
    }

    fun testRustItemOfAMacroCallIsNotInTheResultWhenShowDoesNotNameMacroExpanded() {
        assertEquals(listOf("main()"), rustOutline(show = emptySet()))
    }

    private fun rustOutline(show: Set<String>?): List<String> {
        val ownItem = element("main()")
        val macroItem = element("f1_sjis()")
        val macroFilter = object : Filter {
            override fun getName() = "STRUCTURE_VIEW_MACRO_EXPANDED_FILTER"
            override fun isReverted() = true
            override fun isVisible(treeNode: TreeElement) = treeNode !== macroItem
            override fun getPresentation() = ActionPresentationData("Show Items from Macro Expansions", null, null)
        }
        val model = mockk<StructureViewModel>(relaxed = true) {
            every { root } returns element("feature.rs", ownItem, macroItem)
            every { filters } returns arrayOf(macroFilter)
            every { groupers } returns emptyArray()
            every { sorters } returns emptyArray()
        }
        val builder = mockk<TreeBasedStructureViewBuilder> { every { createStructureViewModel(null) } returns model }
        val psiFile = mockk<PsiFile> { every { language } returns mockk<Language> { every { id } returns "Rust" } }

        val outline = FileStructureTool().extractStructure(builder, psiFile, project, show, sortOrder = null) {
            FileStructureTool.walk(it, project, psiFile, maxNodes = 10)
        }
        return outline!!.nodes.map { it.name }
    }

    private fun element(text: String, vararg children: StructureViewTreeElement): StructureViewTreeElement =
        mockk(relaxed = true) {
            every { value } returns text
            every { presentation } returns PresentationData(text, null, null, null)
            every { getChildren() } returns arrayOf(*children)
        }

    // The Structure tool window hides the lambdas in its default state, so the default set of Java has
    // no `lambdas` (#341). The category stays: `show` can ask for it.
    fun testJavaLambdaIsNotInTheDefaultResult() {
        val text = structureOfLambdaClass(null)
        assertTrue("The method is missing in: $text", text.contains("run(): void"))
        assertFalse("A lambda node is in the default result: $text", text.contains("lambda$"))
    }

    fun testJavaLambdaIsInTheResultWhenShowNamesLambdas() {
        val text = structureOfLambdaClass(listOf("non_public", "fields", "lambdas"))
        assertTrue("No lambda node in: $text", text.contains("lambda$"))
    }

    private fun structureOfLambdaClass(show: List<String>?): String {
        // Not addFileToProject: the tool resolves the path through the local file system, on the disk.
        val path = Files.createDirectories(Path.of(project.basePath!!)).resolve("Lam.java")
        try {
            Files.writeString(path, "class Lam {\n    void run() {\n        Runnable r = () -> {};\n    }\n}\n")
            LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)!!
            // The IDE indexes the new file. The call must not meet that dumb mode.
            IndexingTestUtil.waitUntilIndexesAreReady(project)
            return runBlocking {
                val result = FileStructureTool().execute(project, buildJsonObject {
                    put("file", "Lam.java")
                    if (show != null) put("show", buildJsonArray { show.forEach { add(JsonPrimitive(it)) } })
                })
                val text = (result.content.first() as ContentBlock.Text).text
                assertFalse("The call must succeed: $text", result.isError)
                text
            }
        } finally {
            Files.deleteIfExists(path)
        }
    }

    private class NavigatesTo(
        private val target: PsiElement,
        private val parent: PsiElement,
        private val offset: Int = 0,
    ) : FakePsiElement() {
        override fun getParent(): PsiElement = parent
        override fun getNavigationElement(): PsiElement = target
        override fun getTextOffset(): Int = offset
    }
}
